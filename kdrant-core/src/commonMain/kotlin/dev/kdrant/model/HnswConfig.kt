package dev.kdrant.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * HNSW index tuning. All fields are optional; omitted ones fall back to Qdrant's defaults.
 * Can be set collection-wide or overridden per named vector.
 */
@Serializable
public data class HnswConfig(
    @SerialName("m")
    @Serializable(with = SaturatingIntSerializer::class)
    public val m: Int? = null,

    @SerialName("ef_construct")
    @Serializable(with = SaturatingIntSerializer::class)
    public val efConstruct: Int? = null,

    @SerialName("full_scan_threshold")
    @Serializable(with = SaturatingIntSerializer::class)
    public val fullScanThreshold: Int? = null,

    @SerialName("max_indexing_threads")
    @Serializable(with = SaturatingIntSerializer::class)
    public val maxIndexingThreads: Int? = null,

    /** Store the HNSW graph on disk (distinct from vector/payload on-disk settings). */
    @SerialName("on_disk")
    public val onDisk: Boolean? = null,

    /** Dedicated `m` for payload-based indexes (multitenancy). */
    @SerialName("payload_m")
    @Serializable(with = SaturatingIntSerializer::class)
    public val payloadM: Int? = null,

    /** Memory placement of the HNSW graph. Overrides [onDisk] when both are set. */
    @SerialName("memory")
    public val memory: Memory? = null,

    /**
     * Keep copies of the original and quantized vectors inside the graph file.
     *
     * It trades disk space for fewer random reads, which is worth it when the graph is searched from
     * disk and close to pointless when it is held in memory.
     */
    @SerialName("inline_storage")
    public val inlineStorage: Boolean? = null,

    /** Which algorithm builds the graph. Searches work the same way on either. Qdrant 1.20.3 and later. */
    @SerialName("indexing_algorithm")
    public val indexingAlgorithm: IndexingAlgorithm? = null,

    /**
     * How much work a graph build may spend on quality. Qdrant 1.20.3 and later.
     *
     * It also decides [efConstruct] when that is not set, so set one of the two rather than both.
     */
    @SerialName("indexing_effort")
    public val indexingEffort: IndexingEffort? = null,
)

/** Algorithm that builds the HNSW graph. */
@Serializable(with = IndexingAlgorithmSerializer::class)
public enum class IndexingAlgorithm {
    /** Qdrant picks per segment, and may build large segments with a faster algorithm than HNSW's own. */
    AUTO,

    /** Always build by inserting points one at a time, as versions before 1.20.3 did. */
    HNSW,

    /** An algorithm this client version does not recognise. Only ever read, never sent. */
    UNKNOWN,
}

internal object IndexingAlgorithmSerializer : OpenEnumSerializer<IndexingAlgorithm>(
    name = "IndexingAlgorithm",
    unknown = IndexingAlgorithm.UNKNOWN,
    wire = mapOf(
        IndexingAlgorithm.AUTO to "auto",
        IndexingAlgorithm.HNSW to "hnsw",
    ),
)

/** How much work a graph build may spend on quality. More effort builds slower and searches better. */
@Serializable(with = IndexingEffortSerializer::class)
public enum class IndexingEffort {
    LOW,

    /** The server's default. */
    MEDIUM,

    HIGH,

    XHIGH,

    /** An effort this client version does not recognise. Only ever read, never sent. */
    UNKNOWN,
}

internal object IndexingEffortSerializer : OpenEnumSerializer<IndexingEffort>(
    name = "IndexingEffort",
    unknown = IndexingEffort.UNKNOWN,
    wire = mapOf(
        IndexingEffort.LOW to "low",
        IndexingEffort.MEDIUM to "medium",
        IndexingEffort.HIGH to "high",
        IndexingEffort.XHIGH to "xhigh",
    ),
)
