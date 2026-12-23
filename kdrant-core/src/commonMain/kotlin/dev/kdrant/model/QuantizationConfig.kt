package dev.kdrant.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * Vector quantization, to shrink a collection's memory footprint.
 *
 * The four families trade recall against size differently, and the choice is not a dial:
 *
 * - [Scalar] stores one byte per dimension. The safe default, and the one to start from.
 * - [Product] stores a codebook index per sub-vector and is the answer where scalar loses too much
 *   recall, at the cost of a slower comparison.
 * - [Binary] stores one bit per dimension. The smallest, and it needs rescoring to be usable on most
 *   embeddings.
 * - [Turbo] is Qdrant's TurboQuant at one of five bit sizes, and it is what Qdrant's own benchmarks and
 *   release notes are written about. At four bits it can also be the collection's primary storage rather
 *   than a layer over it, which is [VectorDatatype.TURBO4] instead of this.
 *
 * Quantizing without asking for rescoring on the read side is the mistake worth naming here: see
 * [QuantizationSearchParams].
 */
@Serializable(with = QuantizationConfigSerializer::class)
public sealed interface QuantizationConfig {

    /** Scalar (int8) quantization. */
    @Serializable
    public data class Scalar(
        /** Quantile in `[0.5, 1.0]` used to clip outliers; `null` uses the full value range. */
        @SerialName("quantile")
        public val quantile: Float? = null,
        /** Keep quantized vectors in RAM regardless of the main storage config. */
        @SerialName("always_ram")
        public val alwaysRam: Boolean? = null,
        /** Memory placement of the quantized vectors. Overrides [alwaysRam] when both are set. */
        @SerialName("memory")
        public val memory: Memory? = null,
    ) : QuantizationConfig

    /** Binary quantization (1 bit per dimension unless [encoding] says more) — the smallest footprint. */
    @Serializable
    public data class Binary(
        @SerialName("always_ram")
        public val alwaysRam: Boolean? = null,
        /** Memory placement of the quantized vectors. Overrides [alwaysRam] when both are set. */
        @SerialName("memory")
        public val memory: Memory? = null,
        /** Bits kept per dimension. `null` leaves the server's default, which is one. */
        @SerialName("encoding")
        public val encoding: BinaryQuantizationEncoding? = null,
        /**
         * How the query is quantized, which can be finer than how the stored vectors are. A finer query
         * costs some speed, takes no storage, and recovers part of the accuracy one bit gives up.
         */
        @SerialName("query_encoding")
        public val queryEncoding: BinaryQuantizationQueryEncoding? = null,
    ) : QuantizationConfig

    /**
     * Product quantization at a fixed compression ratio.
     *
     * It keeps more recall than scalar quantization at the same size and costs more per comparison,
     * because scoring a product-quantized vector is a table lookup per sub-vector rather than arithmetic.
     * Reach for it when scalar has lost too much and binary is out of the question.
     */
    @Serializable
    public data class Product(
        @SerialName("compression")
        public val compression: CompressionRatio,
        @SerialName("always_ram")
        public val alwaysRam: Boolean? = null,
        /** Memory placement of the quantized vectors. Overrides [alwaysRam] when both are set. */
        @SerialName("memory")
        public val memory: Memory? = null,
    ) : QuantizationConfig

    /**
     * TurboQuant, at one of five bit sizes.
     *
     * `null` bits leaves the server's default. This is quantization *over* full-precision storage; to
     * store nothing but 4-bit vectors and keep no originals, set [VectorDatatype.TURBO4] on the vector
     * instead, which is a different decision about what the collection holds.
     */
    @Serializable
    public data class Turbo(
        @SerialName("bits")
        public val bits: TurboQuantBitSize? = null,
        @SerialName("always_ram")
        public val alwaysRam: Boolean? = null,
        /** Memory placement of the quantized vectors. Overrides [alwaysRam] when both are set. */
        @SerialName("memory")
        public val memory: Memory? = null,
    ) : QuantizationConfig

    /**
     * No quantization, said explicitly, which removes it from a collection that has it.
     *
     * For an update only. A collection being created has none until it is given one, so leaving the
     * setting out is how to say this there, and Qdrant rejects the word.
     */
    public data object Disabled : QuantizationConfig
}

/** Bits per dimension [QuantizationConfig.Binary] keeps. */
@Serializable(with = BinaryQuantizationEncodingSerializer::class)
public enum class BinaryQuantizationEncoding {
    ONE_BIT,

    TWO_BITS,

    ONE_AND_HALF_BITS,

    /** An encoding this client version does not recognise. Only ever read, never sent. */
    UNKNOWN,
}

internal object BinaryQuantizationEncodingSerializer : OpenEnumSerializer<BinaryQuantizationEncoding>(
    name = "BinaryQuantizationEncoding",
    unknown = BinaryQuantizationEncoding.UNKNOWN,
    wire = mapOf(
        BinaryQuantizationEncoding.ONE_BIT to "one_bit",
        BinaryQuantizationEncoding.TWO_BITS to "two_bits",
        BinaryQuantizationEncoding.ONE_AND_HALF_BITS to "one_and_half_bits",
    ),
)

/** How a query is quantized against vectors stored with [QuantizationConfig.Binary]. */
@Serializable(with = BinaryQuantizationQueryEncodingSerializer::class)
public enum class BinaryQuantizationQueryEncoding {
    /** Whatever this version of Qdrant recommends for the storage encoding. */
    DEFAULT,

    /** The same encoding the stored vectors use. */
    BINARY,

    SCALAR_4_BITS,

    SCALAR_8_BITS,

    /** An encoding this client version does not recognise. Only ever read, never sent. */
    UNKNOWN,
}

internal object BinaryQuantizationQueryEncodingSerializer : OpenEnumSerializer<BinaryQuantizationQueryEncoding>(
    name = "BinaryQuantizationQueryEncoding",
    unknown = BinaryQuantizationQueryEncoding.UNKNOWN,
    wire = mapOf(
        BinaryQuantizationQueryEncoding.DEFAULT to "default",
        BinaryQuantizationQueryEncoding.BINARY to "binary",
        BinaryQuantizationQueryEncoding.SCALAR_4_BITS to "scalar4bits",
        BinaryQuantizationQueryEncoding.SCALAR_8_BITS to "scalar8bits",
    ),
)

/** How much smaller product quantization makes a vector. */
@Serializable(with = CompressionRatioSerializer::class)
public enum class CompressionRatio {
    X4,

    X8,

    X16,

    X32,

    X64,

    /** A ratio this client version does not recognise. Only ever read, never sent. */
    UNKNOWN,
}

internal object CompressionRatioSerializer : OpenEnumSerializer<CompressionRatio>(
    name = "CompressionRatio",
    unknown = CompressionRatio.UNKNOWN,
    wire = mapOf(
        CompressionRatio.X4 to "x4",
        CompressionRatio.X8 to "x8",
        CompressionRatio.X16 to "x16",
        CompressionRatio.X32 to "x32",
        CompressionRatio.X64 to "x64",
    ),
)

/** Bits per dimension TurboQuant keeps. Fewer is smaller and less accurate. */
@Serializable(with = TurboQuantBitSizeSerializer::class)
public enum class TurboQuantBitSize {
    BITS_1,

    BITS_1_5,

    BITS_2,

    BITS_4,

    /** Qdrant 1.20 and later. */
    BITS_8,

    /** A bit size this client version does not recognise. Only ever read, never sent. */
    UNKNOWN,
}

internal object TurboQuantBitSizeSerializer : OpenEnumSerializer<TurboQuantBitSize>(
    name = "TurboQuantBitSize",
    unknown = TurboQuantBitSize.UNKNOWN,
    wire = mapOf(
        TurboQuantBitSize.BITS_1 to "bits1",
        TurboQuantBitSize.BITS_1_5 to "bits1_5",
        TurboQuantBitSize.BITS_2 to "bits2",
        TurboQuantBitSize.BITS_4 to "bits4",
        TurboQuantBitSize.BITS_8 to "bits8",
    ),
)

/** One key naming the family, holding its parameters: `{"scalar":{…}}`, or the bare word that disables it. */
internal object QuantizationConfigSerializer : KSerializer<QuantizationConfig> {
    override val descriptor: SerialDescriptor =
        buildClassSerialDescriptor("dev.kdrant.model.QuantizationConfig")

    override fun serialize(encoder: Encoder, value: QuantizationConfig) {
        val json = encoder as? JsonEncoder
            ?: throw SerializationException("QuantizationConfig can only be serialized to JSON")
        fun <T> encode(serializer: KSerializer<T>, config: T) =
            json.json.encodeToJsonElement(serializer, config).jsonObject
        val element: JsonElement = when (value) {
            is QuantizationConfig.Scalar -> JsonObject(
                mapOf(SCALAR to JsonObject(INT8 + encode(QuantizationConfig.Scalar.serializer(), value))),
            )
            is QuantizationConfig.Binary ->
                JsonObject(mapOf(BINARY to encode(QuantizationConfig.Binary.serializer(), value)))
            is QuantizationConfig.Product ->
                JsonObject(mapOf(PRODUCT to encode(QuantizationConfig.Product.serializer(), value)))
            is QuantizationConfig.Turbo ->
                JsonObject(mapOf(TURBO to encode(QuantizationConfig.Turbo.serializer(), value)))
            QuantizationConfig.Disabled -> JsonPrimitive(DISABLED)
        }
        json.encodeJsonElement(element)
    }

    override fun deserialize(decoder: Decoder): QuantizationConfig {
        val json = decoder as? JsonDecoder
            ?: throw SerializationException("QuantizationConfig can only be deserialized from JSON")
        val element = json.decodeJsonElement()
        if (element is JsonPrimitive && element.content == DISABLED) return QuantizationConfig.Disabled
        val (family, params) = (element as? JsonObject)?.entries?.singleOrNull()
            ?: throw SerializationException("expected one quantization family, got $element")
        return when (family) {
            SCALAR -> json.json.decodeFromJsonElement(QuantizationConfig.Scalar.serializer(), params)
            BINARY -> json.json.decodeFromJsonElement(QuantizationConfig.Binary.serializer(), params)
            PRODUCT -> json.json.decodeFromJsonElement(QuantizationConfig.Product.serializer(), params)
            TURBO -> json.json.decodeFromJsonElement(QuantizationConfig.Turbo.serializer(), params)
            else -> throw SerializationException("unknown quantization family: $family")
        }
    }

    private const val SCALAR = "scalar"
    private const val BINARY = "binary"
    private const val PRODUCT = "product"
    private const val TURBO = "turbo"
    private const val DISABLED = "Disabled"

    /** The one scalar type Qdrant has, which it still requires to be named. */
    private val INT8 = mapOf("type" to JsonPrimitive("int8"))
}
