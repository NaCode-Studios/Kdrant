package dev.kdrant

import dev.kdrant.dsl.SearchBuilder
import dev.kdrant.model.PointId
import dev.kdrant.model.QueryInterface
import dev.kdrant.model.WithPayload
import kotlin.time.Duration
import kotlin.time.measureTimedValue

/**
 * How many of the true nearest neighbours a collection's index finds.
 *
 * It is a statistic over a sample, so [recall] means nothing without [k] and [queries]. Quote the three
 * together.
 */
public data class RecallReport(
    /** The share of the true top [k] that the index returned, averaged over the queries. 1.0 is all of them. */
    public val recall: Double,

    /** The share for the query that did worst, which an average hides. */
    public val worst: Double,

    /** How many neighbours were compared for each query. */
    public val k: Int,

    /** How many queries had neighbours to compare. */
    public val queries: Int,

    /** Time the searches through the index took, requests included. */
    public val indexedTime: Duration,

    /** Time the exact searches took. This is what measuring costs, and it grows with the collection. */
    public val exactTime: Duration,
)

/**
 * Measures recall@[k]: runs every query twice, once the way an application does and once with `exact`, which
 * reads every vector instead of the index, and compares the points that come back.
 *
 * Recall moves when somebody edits `m`, `ef` or the quantization, and it also moves as data is added, when
 * nobody is looking. Call it from a test or a scheduled job with queries the application really gets. With
 * none at hand, [sampleQueries] takes them from the collection.
 *
 * **The exact half is a full scan per query.** Over a large collection, keep [queries] to a few hundred and
 * run it away from traffic.
 *
 * Points are compared by id. Where several tie for the last place among the [k], the two searches may keep
 * different ones and the report counts that as a miss, so duplicates in a collection lower its recall.
 *
 * @param batchSize queries per request.
 * @param configure the search as the application sends it: `using`, a filter, `params { hnswEf = 128 }`. The
 *   filter holds for both halves, and so does everything else except how the vectors are read.
 */
public suspend fun QdrantClient.measureRecall(
    collection: String,
    queries: List<QueryInterface>,
    k: Int = 10,
    batchSize: Int = 16,
    configure: SearchBuilder.() -> Unit = {},
): RecallReport {
    require(queries.isNotEmpty()) { "recall is measured over queries, and there are none" }
    require(k > 0) { "k must be > 0, was $k" }
    require(batchSize > 0) { "batchSize must be > 0, was $batchSize" }

    val indexed = measureTimedValue { neighbours(collection, queries, batchSize, k, configure) }
    val exact = measureTimedValue {
        neighbours(collection, queries, batchSize, k) {
            configure()
            readExactly()
        }
    }

    val shares = exact.value.zip(indexed.value).mapNotNull { (truth, found) ->
        if (truth.isEmpty()) null else truth.count { it in found }.toDouble() / truth.size
    }
    check(shares.isNotEmpty()) { "no query found anything in '$collection', so there is nothing to compare" }
    return RecallReport(
        recall = shares.average(),
        worst = shares.min(),
        k = k,
        queries = shares.size,
        indexedTime = indexed.duration,
        exactTime = exact.duration,
    )
}

/**
 * Up to [size] points of [collection] picked at random, as queries for [measureRecall]. Each one searches by
 * the point's own vector, and the point itself is left out of what it finds.
 *
 * Stored points are easier to find than real questions are when the two come from different places, as with
 * short questions over long documents. Prefer real queries when there are some.
 */
public suspend fun QdrantClient.sampleQueries(collection: String, size: Int = 100): List<QueryInterface> {
    require(size > 0) { "size must be > 0, was $size" }
    return search(collection) {
        sample()
        limit = size
        withPayload = WithPayload.None
    }.map { QueryInterface.ById(it.id) }
}

private suspend fun QdrantClient.neighbours(
    collection: String,
    queries: List<QueryInterface>,
    batchSize: Int,
    k: Int,
    configure: SearchBuilder.() -> Unit,
): List<Set<PointId>> = queries.chunked(batchSize).flatMap { chunk ->
    searchBatch(collection) {
        chunk.forEach { one ->
            search {
                withPayload = WithPayload.None
                configure()
                query(one)
                limit = k
            }
        }
    }.map { hits -> hits.mapTo(LinkedHashSet()) { it.id } }
}
