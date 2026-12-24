package dev.kdrant.model

import dev.kdrant.kdrantJson
import kotlinx.serialization.SerializationException
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The text a vector becomes. It is written number by number, with no tree of JSON elements in between. */
class VectorWireTest {

    private fun written(vector: VectorData): String = kdrantJson.encodeToString(VectorData.serializer(), vector)

    private fun written(query: QueryInterface): String = kdrantJson.encodeToString(QueryInterface.serializer(), query)

    private val dense = VectorData.Dense(listOf(0.5f, -1f, 0.1f))
    private val sparse = VectorData.Sparse(listOf(3, 70_000), listOf(0.25f, 2f))
    private val multi = VectorData.MultiDense(listOf(listOf(1f, 0f), listOf(0f, 1f)))

    @Test
    fun everyShapeOfAVectorIsTheOneQdrantReads() {
        assertEquals("[0.5,-1.0,0.1]", written(dense))
        assertEquals("[0.5,-1.0,0.1]", written(VectorData.DenseArray(floatArrayOf(0.5f, -1f, 0.1f))))
        assertEquals("""{"indices":[3,70000],"values":[0.25,2.0]}""", written(sparse))
        assertEquals("[[1.0,0.0],[0.0,1.0]]", written(multi))
        assertEquals(
            """{"d":[0.5,-1.0,0.1],"s":{"indices":[3,70000],"values":[0.25,2.0]},"m":[[1.0,0.0],[0.0,1.0]]}""",
            written(VectorData.Named(mapOf("d" to dense, "s" to sparse, "m" to multi))),
        )
        assertEquals("""{"a":1}""", written(VectorData.Raw(kdrantJson.parseToJsonElement("""{"a":1}"""))))
    }

    @Test
    fun everyShapeOfAQueryVectorIsTheOneQdrantReads() {
        assertEquals("[0.5,-1.0]", written(QueryInterface.Vector(listOf(0.5f, -1f))))
        assertEquals("[0.5,-1.0]", written(QueryInterface.VectorArray(floatArrayOf(0.5f, -1f))))
        assertEquals("""{"indices":[1],"values":[0.5]}""", written(QueryInterface.Sparse(listOf(1), listOf(0.5f))))
        assertEquals("[[1.0,0.0]]", written(QueryInterface.MultiVector(listOf(listOf(1f, 0f)))))
    }

    @Test
    fun aPointWritesTheSameThingAsTextAndAsATree() {
        val point = PointStruct(PointId.num(1), VectorData.Named(mapOf("d" to dense, "s" to sparse, "m" to multi)))

        assertEquals(
            kdrantJson.parseToJsonElement(kdrantJson.encodeToString(PointStruct.serializer(), point)).toString(),
            kdrantJson.encodeToJsonElement(PointStruct.serializer(), point).toString(),
        )
    }

    @Test
    fun noNumberLosesADigitOnTheWay() {
        val random = Random(7)
        val numbers = generateSequence { Float.fromBits(random.nextInt()) }.filter { it.isFinite() }.take(2_000).toList()

        val read = kdrantJson.decodeFromString(VectorData.serializer(), written(VectorData.Dense(numbers)))

        assertEquals(VectorData.Dense(numbers), read)
    }

    @Test
    fun aNumberJsonCannotHoldIsRefused() {
        assertFailsWith<SerializationException> { written(VectorData.Dense(listOf(1f, Float.NaN))) }
        assertFailsWith<SerializationException> { written(VectorData.Sparse(listOf(1), listOf(Float.POSITIVE_INFINITY))) }
    }
}
