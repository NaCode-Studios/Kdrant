package dev.kdrant.inmemory

import dev.kdrant.KdrantException
import dev.kdrant.model.Condition
import dev.kdrant.model.Direction
import dev.kdrant.model.FacetHit
import dev.kdrant.model.FacetValue
import dev.kdrant.model.Filter
import dev.kdrant.model.FusionAlgorithm
import dev.kdrant.model.PointId
import dev.kdrant.model.Prefetch
import dev.kdrant.model.PrefetchScore
import dev.kdrant.model.QueryInterface
import dev.kdrant.model.SearchParams
import dev.kdrant.model.VectorInput
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

internal class Hit(
    val point: StoredPoint,
    val score: Float,
    /** The value an ordered search went by. */
    val order: JsonPrimitive? = null,
    /** What each prefetch of the search made of the point, and null where it did not find it. */
    val prefetch: List<PrefetchScore?>? = null,
)

/** The part of a search that a prefetch has too. */
internal class Query(
    val prefetch: List<Prefetch>?,
    val query: QueryInterface?,
    val using: String?,
    val filter: Filter?,
    val limit: Int,
    val threshold: Double?,
    val params: SearchParams?,
)

internal const val DEFAULT_LIMIT = 10

/**
 * Reads every point and scores each. Qdrant does the same when a search is exact, and approaches it when it is
 * not, so this is the answer the index is an estimate of.
 */
internal fun StoredCollection.search(query: Query): List<Hit> {
    query.params?.refuseWhatChangesAnswers()
    val sources = query.prefetch.orEmpty().map { inner ->
        if (inner.lookupFrom != null) throw NotInMemoryException("a lookup in another collection")
        val both = listOfNotNull(query.filter, inner.filter)
        search(
            Query(
                prefetch = inner.prefetch,
                query = inner.query,
                using = inner.using,
                filter = if (both.size == 2) both.first().and(both.last()) else both.singleOrNull(),
                limit = inner.limit ?: DEFAULT_LIMIT,
                threshold = inner.scoreThreshold,
                params = inner.params,
            ),
        )
    }
    val candidates = if (sources.isEmpty()) {
        matching(query.filter)
    } else {
        sources.flatten().map { it.point }.distinctBy { it.id }
    }
    val hits = rank(query, sources, candidates).take(query.limit)
    if (sources.isEmpty()) return hits
    val scores = sources.map { source -> source.associateBy { it.point.id } }
    return hits.map { hit ->
        val found = scores.map { it[hit.point.id]?.let { inner -> PrefetchScore(inner.score, inner.prefetch) } }
        Hit(hit.point, hit.score, hit.order, found)
    }
}

private fun Filter.and(other: Filter): Filter =
    Filter(must = listOf(Condition.Sub(this), Condition.Sub(other)))

private fun StoredCollection.rank(query: Query, sources: List<List<Hit>>, candidates: List<StoredPoint>): List<Hit> =
    when (val by = query.query) {
        null -> {
            if (sources.isNotEmpty()) throw KdrantException.InvalidRequest("a query is needed to merge the prefetches")
            candidates.map { Hit(it, score = 1f) }
        }
        is QueryInterface.Fusion -> fuse(by, sources).filter {
            it.score >= (query.threshold ?: Double.NEGATIVE_INFINITY)
        }
        is QueryInterface.OrderBy -> ordered(candidates, by.key, by.direction, startFrom = null)
        is VectorInput -> nearest(query, by, candidates)
        is QueryInterface.Nearest -> {
            if (by.mmr != null) throw NotInMemoryException("maximal marginal relevance")
            nearest(query, by.input, candidates)
        }
        else -> throw NotInMemoryException("a ${by::class.simpleName} query")
    }

private fun StoredCollection.nearest(query: Query, input: VectorInput, candidates: List<StoredPoint>): List<Hit> {
    val name = query.using.orEmpty()
    val kind = kind(name)
    val itself = (input as? QueryInterface.ById)?.let { this[it.id] ?: throw NoSuchPoint(it.id) }
    val wanted = if (itself == null) input.read(kind) else itself.vectors[name] ?: throw noSuchVector(name)
    val better = query.threshold
    return score(name, kind, wanted, candidates.filter { it !== itself }, query.params?.maxSparseDims)
        .filter { better == null || if (kind.scoresDistance) it.score < better else it.score > better }
}

private fun VectorInput.read(kind: VectorKind): StoredVector = when (this) {
    is QueryInterface.Vector -> kind.dense(listOf(values))
    is QueryInterface.VectorArray -> kind.dense(listOf(values.asList()))
    is QueryInterface.MultiVector -> kind.dense(vectors)
    is QueryInterface.Sparse -> kind.sparse(indices, values)
    is QueryInterface.Inference -> throw NotInMemoryException("inference")
    is QueryInterface.ById -> error("read from the point it names")
}

/** Best first, and by id among equals. */
internal fun StoredCollection.score(
    name: String,
    kind: VectorKind,
    wanted: StoredVector,
    candidates: List<StoredPoint>,
    maxSparseDims: Int? = null,
): List<Hit> {
    val weights = (wanted as? StoredVector.Sparse)?.let { weighted(name, kind, it, maxSparseDims) }
    val hits = candidates.mapNotNull { point ->
        val score = when (val stored = point.vectors[name]) {
            is StoredVector.Dense -> (kind as VectorKind.Dense).score(wanted as StoredVector.Dense, stored)
            is StoredVector.Sparse -> score(weights.orEmpty(), stored)
            null -> null
        }
        score?.let { Hit(point, it) }
    }
    return if (kind.scoresDistance) hits.sortedBy { it.score } else hits.sortedByDescending { it.score }
}

/**
 * The query of a sparse search, each index multiplied by how rare it is when the collection asks for that, and
 * then cut to the heaviest.
 */
private fun StoredCollection.weighted(
    name: String,
    kind: VectorKind,
    query: StoredVector.Sparse,
    maxDims: Int?,
): Map<Int, Double> {
    var weights = query.weights.mapValues { it.value.toDouble() }
    if ((kind as VectorKind.Sparse).idf) {
        val all = matching(null).mapNotNull { it.vectors[name] as? StoredVector.Sparse }
        weights = weights.mapValues { (index, weight) ->
            val holding = all.count { index in it.weights }
            weight * ln(1 + (all.size - holding + 0.5) / (holding + 0.5))
        }
    }
    if (maxDims == null) return weights
    return weights.entries.sortedByDescending { abs(it.value) }.take(maxDims).associate { it.key to it.value }
}

private fun SearchParams.refuseWhatChangesAnswers() {
    if (indexedOnly == true) throw NotInMemoryException("a search of the indexed points only")
    if (idf != null) throw NotInMemoryException("rarity counted over a corpus of its own")
}

// --- Fusion --------------------------------------------------------------------------------------

private fun fuse(fusion: QueryInterface.Fusion, sources: List<List<Hit>>): List<Hit> {
    if (sources.isEmpty()) throw KdrantException.InvalidRequest("cannot apply Fusion without prefetches")
    val weights = if (fusion.algorithm == FusionAlgorithm.RRF) fusion.rrfWeights else fusion.dbsfWeights
    if (weights != null && weights.size != sources.size) {
        throw KdrantException.InvalidRequest("${weights.size} weights were given for ${sources.size} prefetches")
    }
    val totals = linkedMapOf<PointId, Pair<StoredPoint, Double>>()
    sources.forEachIndexed { i, hits ->
        val weight = weights?.get(i)?.toDouble() ?: 1.0
        val shares = when (fusion.algorithm) {
            FusionAlgorithm.RRF -> {
                val k = fusion.rrfK ?: DEFAULT_RRF_K
                hits.indices.map { place -> 1 / ((place + 1) / weight + k - 1) }
            }
            FusionAlgorithm.DBSF -> hits.map { it.score.toDouble() }.normalized().map { it * weight }
        }
        hits.zip(shares) { hit, share ->
            totals[hit.point.id] = hit.point to (totals[hit.point.id]?.second ?: 0.0) + share
        }
    }
    return totals.values.map { (point, total) -> Hit(point, total.toFloat()) }
        .sortedWith(compareByDescending<Hit> { it.score }.thenBy(ID_ORDER) { it.point.id })
}

private const val DEFAULT_RRF_K = 2

/** Where each score falls between three standard deviations below the mean and three above it. */
private fun List<Double>.normalized(): List<Double> {
    val mean = average()
    val deviation = if (size < 2) 0.0 else sqrt(sumOf { (it - mean) * (it - mean) } / (size - 1))
    return map { if (deviation == 0.0) 0.5 else (it - mean + 3 * deviation) / (6 * deviation) }
}

// --- By a payload field ---------------------------------------------------------------------------

/** One hit for every value a point holds under [key], so a point with a list there comes back several times. */
internal fun StoredCollection.ordered(
    candidates: List<StoredPoint>,
    key: String,
    direction: Direction?,
    startFrom: JsonPrimitive?,
): List<Hit> {
    val type = indexFor(key, IndexUse.ORDER)
        ?: throw KdrantException.InvalidRequest("No range index for `order_by` key: `$key`")
    val path = parsePath(key)
    val ascending = direction != Direction.DESC
    val start = startFrom?.let { it.orderedAs(type) ?: it.number() }
    val rows = candidates.flatMap { point ->
        point.payload.valuesAt(path).mapNotNull { (it as? JsonPrimitive)?.orderedAs(type) }.map { it to point }
    }.filter { (value, _) -> start == null || if (ascending) value >= start else value <= start }
    val sorted = if (ascending) rows.sortedBy { it.first } else rows.sortedByDescending { it.first }
    return sorted.map { (value, point) ->
        Hit(point, score = 1f, order = if (type == "float") JsonPrimitive(value) else JsonPrimitive(value.toLong()))
    }
}

private fun JsonPrimitive.orderedAs(type: String): Double? = when {
    type == "datetime" -> if (isString) micros(content)?.toDouble() else null
    type == "integer" -> (scalar() as? Long)?.toDouble()
    else -> number()
}

internal fun StoredCollection.facet(key: String, filter: Filter?, limit: Int): List<FacetHit> {
    val type = indexFor(key, IndexUse.FACET)
        ?: throw KdrantException.InvalidRequest("No appropriate index for faceting: `$key`")
    val path = parsePath(key)
    return matching(filter)
        .flatMap { point -> point.payload.valuesAt(path).mapNotNull { it.scalar()?.facetedAs(type) }.distinct() }
        .groupingBy { it }.eachCount().entries
        .sortedWith(compareByDescending<Map.Entry<FacetValue, Int>> { it.value }.thenBy(VALUE_ORDER) { it.key })
        .take(limit)
        .map { (value, count) -> FacetHit(value, count.toLong()) }
}

private fun Any.facetedAs(type: String): FacetValue? = when {
    type == "integer" && this is Long -> FacetValue.IntValue(this)
    type == "bool" && this is Boolean -> FacetValue.BoolValue(this)
    (type == "keyword" || type == "uuid") && this is String -> FacetValue.StringValue(this)
    else -> null
}

private val VALUE_ORDER: Comparator<FacetValue> = Comparator { a, b ->
    when {
        a is FacetValue.IntValue && b is FacetValue.IntValue -> a.value.compareTo(b.value)
        a is FacetValue.BoolValue && b is FacetValue.BoolValue -> a.value.compareTo(b.value)
        a is FacetValue.StringValue && b is FacetValue.StringValue -> a.value.compareTo(b.value)
        else -> 0
    }
}
