package dev.kdrant.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** Request body for `PATCH /collections/{name}` — tune an existing collection's config. */
@Serializable
public data class UpdateCollectionRequest(
    @SerialName("optimizers_config")
    public val optimizersConfig: OptimizersConfig? = null,

    @SerialName("hnsw_config")
    public val hnswConfig: HnswConfig? = null,

    @SerialName("quantization_config")
    public val quantizationConfig: QuantizationConfig? = null,

    /** Server-enforced limits on the requests this collection accepts. */
    @SerialName("strict_mode_config")
    public val strictModeConfig: StrictModeConfig? = null,

    /** Replication, read fan-out and payload placement. See [CollectionParamsDiff]. */
    @SerialName("params")
    public val params: CollectionParamsDiff? = null,

    /** Per-vector settings to change, by vector name. The empty string names the unnamed vector. */
    @SerialName("vectors")
    public val vectors: Map<String, VectorParamsDiff>? = null,

    /** Sparse vector settings to change, by vector name. */
    @SerialName("sparse_vectors")
    public val sparseVectors: Map<String, SparseVectorParams>? = null,

    /** Notes to merge into the ones already there. A key set to JSON `null` is removed. */
    @SerialName("metadata")
    public val metadata: JsonObject? = null,

    /** Takes effect on the next search and rebuilds nothing. Qdrant 1.21 and later. */
    @SerialName("rescoring_strategy")
    public val rescoringStrategy: RescoringStrategy? = null,
)

/**
 * The parts of one vector's configuration that can be changed after it exists. A field left null is left
 * unchanged. The size, the distance and the datatype decide what is stored, so they are not here:
 * changing one of them means writing the vectors again.
 */
@Serializable
public data class VectorParamsDiff(
    @SerialName("hnsw_config")
    public val hnswConfig: HnswConfig? = null,

    /** [QuantizationConfig.Disabled] removes it. */
    @SerialName("quantization_config")
    public val quantizationConfig: QuantizationConfig? = null,

    /** Serve vectors from disk. [memory] says the same with three cases instead of two. */
    @SerialName("on_disk")
    public val onDisk: Boolean? = null,

    /** Memory placement of the original vectors. Overrides [onDisk] when both are set. */
    @SerialName("memory")
    public val memory: Memory? = null,
)

/**
 * The parts of a collection's configuration that can be changed after it exists.
 *
 * Several of these could only be chosen at creation before, which mattered most for the newest one:
 * memory tiers arrived in Qdrant 1.19 and `payloadMemory` set a collection's payload placement at
 * creation, so moving an existing collection from `cold` to `cached`, which is the whole point of a tier,
 * meant recreating the collection. The replication factor is the same story for a cluster that grew.
 *
 * A field left null is left unchanged, which is the opposite of how [QuotaConfig] behaves and is worth
 * knowing before using either.
 *
 * Settings of a single vector are in [VectorParamsDiff].
 */
@Suppress("DEPRECATION") // Carries the deprecated flag for a caller on an older server.
@Serializable
public data class CollectionParamsDiff(
    /** Replicas the cluster tries to maintain for each shard. */
    @SerialName("replication_factor")
    public val replicationFactor: Int? = null,

    /** Replicas that have to acknowledge a write for it to count. */
    @SerialName("write_consistency_factor")
    public val writeConsistencyFactor: Int? = null,

    /**
     * Extra remote nodes every read is also sent to, answering with the first response back.
     *
     * It buys tail latency with load: the same read runs on more peers. `0`, the server's default, sends
     * it to one.
     */
    @SerialName("read_fan_out_factor")
    public val readFanOutFactor: Int? = null,

    /** How long to wait before trying another replica, in milliseconds. */
    @SerialName("read_fan_out_delay_ms")
    public val readFanOutDelayMs: Long? = null,

    /** Payload placement. Overrides [onDiskPayload] when both are set. */
    @SerialName("payload")
    public val payload: PayloadStorageParams? = null,

    /** Deprecated by Qdrant 1.19 in favour of [payload]. */
    @Deprecated(
        "Qdrant 1.19 replaced this with payload.memory, which distinguishes three cases where a boolean " +
            "has two.",
        ReplaceWith("payload = PayloadStorageParams(Memory.COLD)", "dev.kdrant.model.PayloadStorageParams"),
    )
    @SerialName("on_disk_payload")
    public val onDiskPayload: Boolean? = null,

    /** Placement of the id tracker. Qdrant 1.19.2 and later. */
    @SerialName("id_tracker")
    public val idTracker: IdTrackerParams? = null,
) {
    init {
        replicationFactor?.let { require(it >= 1) { "replicationFactor must be >= 1, was $it" } }
        writeConsistencyFactor?.let { require(it >= 1) { "writeConsistencyFactor must be >= 1, was $it" } }
        readFanOutFactor?.let { require(it >= 0) { "readFanOutFactor must be >= 0, was $it" } }
        readFanOutDelayMs?.let { require(it >= 0) { "readFanOutDelayMs must be >= 0, was $it" } }
    }
}
