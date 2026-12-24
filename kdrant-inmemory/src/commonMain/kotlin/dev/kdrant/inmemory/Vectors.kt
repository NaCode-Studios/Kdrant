package dev.kdrant.inmemory

import dev.kdrant.KdrantException
import dev.kdrant.model.Distance
import dev.kdrant.model.VectorData
import kotlin.math.abs
import kotlin.math.sqrt

/** A vector as it is kept: normalized for a cosine collection, and sorted by index when it is sparse. */
internal sealed interface StoredVector {
    /** One row for an ordinary vector, several for a multi-vector. */
    class Dense(val rows: List<FloatArray>, val multi: Boolean) : StoredVector

    class Sparse(val weights: Map<Int, Float>) : StoredVector

    fun toData(): VectorData = when (this) {
        is Dense ->
            if (multi) VectorData.MultiDense(rows.map { it.asList() }) else VectorData.Dense(rows.single().asList())
        is Sparse -> VectorData.Sparse(weights.keys.toList(), weights.values.toList())
    }
}

/** What a collection keeps under one vector name. */
internal sealed interface VectorKind {
    class Dense(val size: Int, val distance: Distance, val multi: Boolean) : VectorKind
    class Sparse(val idf: Boolean) : VectorKind
}

internal fun VectorKind.dense(rows: List<List<Float>>): StoredVector {
    if (this !is VectorKind.Dense || rows.size != 1 && !multi) throw wrongKind()
    demand(rows.isNotEmpty()) { "a multi-vector needs at least one row" }
    rows.forEach { demand(it.size == size) { "Vector dimension error: expected dim: $size, got ${it.size}" } }
    return StoredVector.Dense(
        rows.map { row -> row.toFloatArray().let { if (distance == Distance.COSINE) it.normalized() else it } },
        multi,
    )
}

internal fun VectorKind.sparse(indices: List<Int>, values: List<Float>): StoredVector {
    if (this !is VectorKind.Sparse) throw wrongKind()
    demand(indices.size == values.size) { "a sparse vector needs as many values as indices" }
    demand(indices.toSet().size == indices.size) { "the indices of a sparse vector must be unique" }
    return StoredVector.Sparse(indices.zip(values).sortedBy { it.first }.toMap())
}

/** Refuses a request the way Qdrant does, with a 400 or a 422 that says why. */
internal inline fun demand(holds: Boolean, message: () -> String) {
    if (!holds) throw KdrantException.InvalidRequest(message())
}

internal fun wrongKind(): KdrantException =
    KdrantException.InvalidRequest("the vector is not of the kind the collection keeps under that name")

private fun FloatArray.normalized(): FloatArray {
    val length = sqrt(sumOf { it.toDouble() * it })
    return if (length < 1e-12) this else FloatArray(size) { (this[it] / length).toFloat() }
}

/** Whether a smaller score is a better one. */
internal val VectorKind.scoresDistance: Boolean
    get() = this is VectorKind.Dense && (distance == Distance.EUCLID || distance == Distance.MANHATTAN)

/** The score Qdrant reports: a similarity for dot and cosine, a distance for the other two. */
internal fun VectorKind.Dense.score(query: StoredVector.Dense, stored: StoredVector.Dense): Float {
    // Late interaction: each row of the query is worth its best match, and the matches add up. For Euclid the
    // squares are what adds up, and the root is taken once at the end.
    val total = query.rows.sumOf { wanted -> stored.rows.maxOf { similarity(wanted, it) } }
    return when (distance) {
        Distance.EUCLID -> sqrt(abs(total))
        Distance.MANHATTAN -> abs(total)
        else -> total
    }.toFloat()
}

private fun VectorKind.Dense.similarity(a: FloatArray, b: FloatArray): Double {
    var total = 0.0
    for (i in a.indices) {
        total += when (distance) {
            Distance.EUCLID -> -(a[i].toDouble() - b[i]).let { it * it }
            Distance.MANHATTAN -> -abs(a[i].toDouble() - b[i])
            else -> a[i].toDouble() * b[i]
        }
    }
    return total
}

/** Null when the two share no index: such a point is not a hit with a score of zero, it is not a hit. */
internal fun score(query: Map<Int, Double>, stored: StoredVector.Sparse): Float? {
    val shared = query.keys.filter { it in stored.weights }
    return if (shared.isEmpty()) null else shared.sumOf { query.getValue(it) * stored.weights.getValue(it) }.toFloat()
}
