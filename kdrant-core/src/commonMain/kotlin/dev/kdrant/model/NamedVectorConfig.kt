package dev.kdrant.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject

/**
 * A vector to add to a collection that already exists.
 *
 * It holds only what can never change afterwards. Index, quantization and memory placement start from the
 * collection's own settings, and `updateCollection` changes them later.
 */
@Serializable(with = NamedVectorConfigSerializer::class)
public sealed interface NamedVectorConfig {

    /** A dense vector, or with [multivectorConfig] a list of them per point. */
    @Serializable
    public data class Dense(
        @SerialName("size")
        public val size: Long,

        @SerialName("distance")
        public val distance: Distance,

        @SerialName("multivector_config")
        public val multivectorConfig: MultiVectorConfig? = null,

        @SerialName("datatype")
        public val datatype: VectorDatatype? = null,
    ) : NamedVectorConfig {
        init {
            require(size > 0) { "size must be > 0, was $size" }
        }
    }

    /** A sparse vector. */
    @Serializable
    public data class Sparse(
        @SerialName("modifier")
        public val modifier: Modifier? = null,

        @SerialName("datatype")
        public val datatype: VectorDatatype? = null,
    ) : NamedVectorConfig
}

/** `{"dense": {...}}` or `{"sparse": {...}}`. */
internal object NamedVectorConfigSerializer : KSerializer<NamedVectorConfig> {

    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("dev.kdrant.model.NamedVectorConfig")

    override fun serialize(encoder: Encoder, value: NamedVectorConfig) {
        val json = encoder as? JsonEncoder ?: throw SerializationException("NamedVectorConfig requires JSON")
        json.encodeJsonElement(
            when (value) {
                is NamedVectorConfig.Dense -> JsonObject(
                    mapOf("dense" to json.json.encodeToJsonElement(NamedVectorConfig.Dense.serializer(), value)),
                )
                is NamedVectorConfig.Sparse -> JsonObject(
                    mapOf("sparse" to json.json.encodeToJsonElement(NamedVectorConfig.Sparse.serializer(), value)),
                )
            },
        )
    }

    override fun deserialize(decoder: Decoder): NamedVectorConfig =
        throw SerializationException("a named vector config is request-only; Qdrant never returns one")
}
