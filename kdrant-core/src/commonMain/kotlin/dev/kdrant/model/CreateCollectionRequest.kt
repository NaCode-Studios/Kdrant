package dev.kdrant.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * Request body for `PUT /collections/{name}`.
 *
 * Every setting Qdrant takes when a collection is created, each `null` until chosen, which leaves it to
 * the server. [vectors], [shardingMethod], [shardNumber] and [walConfig] cannot be changed afterwards;
 * [UpdateCollectionRequest] covers the ones that can.
 */
@Serializable
public data class CreateCollectionRequest(
    /** Dense / named-dense vectors; may be `null` for a sparse-only collection. */
    @SerialName("vectors")
    public val vectors: VectorsConfig? = null,

    /** Named sparse vectors, keyed by name. */
    @SerialName("sparse_vectors")
    public val sparseVectors: Map<String, SparseVectorParams>? = null,

    @SerialName("hnsw_config")
    public val hnswConfig: HnswConfig? = null,

    /** Store payloads on disk instead of RAM (distinct from vector/HNSW on-disk settings). */
    @SerialName("on_disk_payload")
    public val onDiskPayload: Boolean? = null,

    @SerialName("shard_number")
    public val shardNumber: Int? = null,

    @SerialName("replication_factor")
    public val replicationFactor: Int? = null,

    @SerialName("optimizers_config")
    public val optimizersConfig: OptimizersConfig? = null,

    @SerialName("quantization_config")
    public val quantizationConfig: QuantizationConfig? = null,

    /** Server-enforced limits on the requests this collection accepts. */
    @SerialName("strict_mode_config")
    public val strictModeConfig: StrictModeConfig? = null,

    /**
     * Memory placement of payload storage. Overrides [onDiskPayload] when both are set.
     *
     * Appended rather than placed beside the flag it replaces, which would read better and would have
     * shifted every `componentN` after it: a destructuring or a positional `copy()` compiled against
     * `2.2.0` would then resolve to the wrong field. A field added to the end of a public data class
     * costs a recompile; one added to the middle costs more than that.
     */
    @SerialName("payload")
    public val payload: PayloadStorageParams? = null,

    /** How points are assigned to shards. A collection needs [ShardingMethod.CUSTOM] to accept shard keys. */
    @SerialName("sharding_method")
    public val shardingMethod: ShardingMethod? = null,

    /** Replicas that have to acknowledge a write for it to count. */
    @SerialName("write_consistency_factor")
    public val writeConsistencyFactor: Int? = null,

    @SerialName("wal_config")
    public val walConfig: WalConfig? = null,

    /** The application's own notes about the collection. Qdrant stores them and reads nothing into them. */
    @SerialName("metadata")
    public val metadata: JsonObject? = null,

    /** Placement of the id tracker. Qdrant 1.19.2 and later. */
    @SerialName("id_tracker")
    public val idTracker: IdTrackerParams? = null,

    /** How a quantized search splits its rescoring. Qdrant 1.21 and later. */
    @SerialName("rescoring_strategy")
    public val rescoringStrategy: RescoringStrategy? = null,
) {
    init {
        require(quantizationConfig != QuantizationConfig.Disabled) {
            "a new collection has no quantization until it is given one; leave the setting out instead of " +
                "disabling it"
        }
        writeConsistencyFactor?.let { require(it >= 1) { "writeConsistencyFactor must be >= 1, was $it" } }
    }
}
