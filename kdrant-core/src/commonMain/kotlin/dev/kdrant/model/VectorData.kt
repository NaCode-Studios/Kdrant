package dev.kdrant.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.FloatArraySerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject

/**
 * The vector(s) attached to a point, in any shape Qdrant accepts or returns:
 *
 * - [Dense] — one anonymous dense vector: `[0.1, 0.2, ...]`.
 * - [Sparse] — a sparse vector (always used under a name): `{"indices":[...],"values":[...]}`.
 * - [MultiDense] — a multi-vector / late-interaction (ColBERT) vector: `[[...],[...]]`.
 * - [Named] — a map of vector-name to any of the above; dense, sparse and multi-vectors may be mixed.
 * - [Inference] — what the server should embed, rather than a vector: see [InferenceInput].
 * - [Raw] — a shape this version does not model, kept verbatim so decoding a response never fails.
 */
@Serializable(with = VectorDataSerializer::class)
public sealed interface VectorData {

    /** One anonymous dense vector. */
    public data class Dense(public val values: List<Float>) : VectorData

    /**
     * One anonymous dense vector backed by a [FloatArray] — a zero-boxing fast path for the hot path
     * (values are never wrapped in `Float` objects, and serialization writes the array directly).
     * Prefer this over [Dense] for large vectors. Equality is by content.
     */
    public class DenseArray(public val values: FloatArray) : VectorData {
        override fun equals(other: Any?): Boolean =
            this === other || (other is DenseArray && values.contentEquals(other.values))

        override fun hashCode(): Int = values.contentHashCode()

        override fun toString(): String = "DenseArray(values=${values.contentToString()})"
    }

    /** A sparse vector; [indices] must be unique and the same length as [values]. Used under a name. */
    public data class Sparse(
        public val indices: List<Int>,
        public val values: List<Float>,
    ) : VectorData

    /** A multi-vector / late-interaction (ColBERT) vector: several equal-length dense vectors. */
    public data class MultiDense(public val vectors: List<List<Float>>) : VectorData

    /** Named vectors; each entry may be [Dense], [Sparse] or [MultiDense]. */
    public data class Named(public val vectors: Map<String, VectorData>) : VectorData

    /**
     * Text, an image or a custom object for the **server** to embed, instead of a vector the caller
     * computed. Needs a Qdrant with an inference provider configured. See [InferenceInput].
     */
    public data class Inference(public val input: InferenceInput) : VectorData

    /** A vector shape this version does not model, kept verbatim so response decoding degrades gracefully. */
    public data class Raw(public val json: JsonElement) : VectorData
}

/**
 * The serializers that write numbers as they are.
 *
 * Going through a [JsonArray] gives the same text and takes more than three times as long: an object for each
 * number, whose digits are read back and printed again when the array is written. An upsert is mostly numbers.
 */
internal object VectorNumbers {
    val list: KSerializer<List<Float>> = ListSerializer(Float.serializer())
    val lists: KSerializer<List<List<Float>>> = ListSerializer(list)
    val array: KSerializer<FloatArray> = FloatArraySerializer()

    @Serializable
    class Sparse(val indices: List<Int>, val values: List<Float>)
}

internal object VectorDataSerializer : KSerializer<VectorData> {
    override val descriptor: SerialDescriptor =
        buildClassSerialDescriptor("dev.kdrant.model.VectorData")

    private val named by lazy { MapSerializer(String.serializer(), this) }

    override fun serialize(encoder: Encoder, value: VectorData) {
        val json = encoder as? JsonEncoder
            ?: throw SerializationException("VectorData can only be serialized to JSON")
        when (value) {
            is VectorData.Dense -> json.encodeSerializableValue(VectorNumbers.list, value.values)
            is VectorData.DenseArray -> json.encodeSerializableValue(VectorNumbers.array, value.values)
            is VectorData.Sparse -> json.encodeSerializableValue(
                VectorNumbers.Sparse.serializer(),
                VectorNumbers.Sparse(value.indices, value.values),
            )
            is VectorData.MultiDense -> json.encodeSerializableValue(VectorNumbers.lists, value.vectors)
            is VectorData.Named -> json.encodeSerializableValue(named, value.vectors)
            is VectorData.Inference -> json.encodeSerializableValue(InferenceInputSerializer, value.input)
            is VectorData.Raw -> json.encodeJsonElement(value.json)
        }
    }

    override fun deserialize(decoder: Decoder): VectorData {
        val json = decoder as? JsonDecoder
            ?: throw SerializationException("VectorData can only be deserialized from JSON")
        return fromJson(json.json, json.decodeJsonElement())
    }

    private fun fromJson(json: Json, element: JsonElement): VectorData = try {
        when {
            element is JsonArray && element.isNotEmpty() && element.all { it is JsonArray } ->
                VectorData.MultiDense(element.map { json.decodeFromJsonElement(VectorNumbers.list, it) })

            element is JsonArray ->
                VectorData.Dense(json.decodeFromJsonElement(VectorNumbers.list, element))

            element is JsonObject && element.size == 2 && "indices" in element && "values" in element ->
                json.decodeFromJsonElement(VectorNumbers.Sparse.serializer(), element)
                    .let { VectorData.Sparse(it.indices, it.values) }

            element is JsonObject ->
                VectorData.Named(element.mapValues { (_, v) -> fromJson(json, v) })

            else -> VectorData.Raw(element)
        }
    } catch (e: Exception) {
        // Never fail response decoding on an unexpected vector shape — keep it verbatim.
        VectorData.Raw(element)
    }
}
