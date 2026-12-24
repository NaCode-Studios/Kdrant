package dev.kdrant.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Configuration for a single (dense) vector: dimensionality, metric, and storage options. */
@Serializable
public data class VectorParams(
    @SerialName("size")
    public val size: Long,

    @SerialName("distance")
    public val distance: Distance,

    /** Keep vectors memory-mapped on disk instead of in RAM. */
    @SerialName("on_disk")
    public val onDisk: Boolean? = null,

    @SerialName("datatype")
    public val datatype: VectorDatatype? = null,

    @SerialName("hnsw_config")
    public val hnswConfig: HnswConfig? = null,

    /** Enable multi-vector (late-interaction / ColBERT) storage. */
    @SerialName("multivector_config")
    public val multivectorConfig: MultiVectorConfig? = null,

    /** Memory placement of original vector storage. Overrides [onDisk] when both are set. */
    @SerialName("memory")
    public val memory: Memory? = null,

    /**
     * Quantization of this vector, overriding the collection's.
     *
     * Read back as `null` both when the vector has none of its own and when it is of a kind this client
     * version does not know.
     */
    @SerialName("quantization_config")
    @Serializable(with = LenientQuantizationConfigSerializer::class)
    public val quantizationConfig: QuantizationConfig? = null,
)
