package dev.kdrant

import dev.kdrant.model.CollectionInfo
import dev.kdrant.model.Distance
import dev.kdrant.model.Memory
import dev.kdrant.model.Modifier
import dev.kdrant.model.MultiVectorComparator
import dev.kdrant.model.VectorDatatype
import dev.kdrant.model.VectorParams
import dev.kdrant.model.VectorsConfig
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** A collection somebody created with a newer client has to stay readable from this one. */
class NewerServerReadBackTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun valuesThisClientDoesNotKnowDoNotCostTheRestOfTheResponse() {
        val info = json.decodeFromString<CollectionInfo>(
            """
            {"status":"green","points_count":7,"config":{"params":{
              "vectors":{"size":4,"distance":"Hamming","datatype":"turbo99","memory":"frozen",
                         "multivector_config":{"comparator":"avg_sim"}},
              "sparse_vectors":{"terms":{"modifier":"bm42"}}}}}
            """.trimIndent(),
        )

        assertEquals(7L, info.pointsCount)
        val params = assertIs<VectorsConfig.Single>(info.config?.params?.vectors).params
        assertEquals(4L, params.size)
        assertEquals(Distance.UNKNOWN, params.distance)
        assertEquals(VectorDatatype.UNKNOWN, params.datatype)
        assertEquals(Memory.UNKNOWN, params.memory)
        assertEquals(MultiVectorComparator.UNKNOWN, params.multivectorConfig?.comparator)
        assertEquals(Modifier.UNKNOWN, info.config?.params?.sparseVectors?.get("terms")?.modifier)
    }

    @Test
    fun anUnknownValueIsRefusedByNameWhenItIsSentBack() {
        val failure = assertFailsWith<SerializationException> {
            json.encodeToString(VectorParams.serializer(), VectorParams(size = 4, distance = Distance.UNKNOWN))
        }

        assertTrue(failure.message.orEmpty().contains("Distance.UNKNOWN"), failure.message)
    }

    @Test
    fun knownValuesKeepTheirWireNames() {
        val params = VectorParams(
            size = 4,
            distance = Distance.COSINE,
            datatype = VectorDatatype.TURBO4,
            memory = Memory.CACHED,
        )

        val text = json.encodeToString(VectorParams.serializer(), params)

        assertEquals("""{"size":4,"distance":"Cosine","datatype":"turbo4","memory":"cached"}""", text)
        assertEquals(params, json.decodeFromString(VectorParams.serializer(), text))
    }
}
