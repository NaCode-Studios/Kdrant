package dev.kdrant.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * How points are assigned to shards.
 *
 * It can only be chosen when the collection is created, and [CUSTOM] is what makes
 * [createShardKey][dev.kdrant.QdrantClient.createShardKey] usable at all: a collection created with
 * [AUTO] refuses every shard key.
 */
@Serializable(with = ShardingMethodSerializer::class)
public enum class ShardingMethod {
    /** Qdrant spreads points over all the shards. The server's default. */
    AUTO,

    /** The application names a shard key per write, and a read can be limited to it. */
    CUSTOM,

    /** A method this client version does not recognise. Only ever read, never sent. */
    UNKNOWN,
}

internal object ShardingMethodSerializer : OpenEnumSerializer<ShardingMethod>(
    name = "ShardingMethod",
    unknown = ShardingMethod.UNKNOWN,
    wire = mapOf(
        ShardingMethod.AUTO to "auto",
        ShardingMethod.CUSTOM to "custom",
    ),
)

/**
 * How a search over a quantized collection splits the work of rescoring with the original vectors.
 *
 * Qdrant 1.21 and later. It changes how the next search runs and rebuilds nothing.
 */
@Serializable(with = RescoringStrategySerializer::class)
public enum class RescoringStrategy {
    /** Whatever this version of Qdrant recommends. */
    AUTO,

    /** Each segment rescores its own candidates, which is what Qdrant did before 1.21. */
    BY_SEGMENT,

    /** The shard rescores the best candidates of all its segments together. Fewer reads of the originals. */
    BY_SHARD,

    /** A strategy this client version does not recognise. Only ever read, never sent. */
    UNKNOWN,
}

internal object RescoringStrategySerializer : OpenEnumSerializer<RescoringStrategy>(
    name = "RescoringStrategy",
    unknown = RescoringStrategy.UNKNOWN,
    wire = mapOf(
        RescoringStrategy.AUTO to "auto",
        RescoringStrategy.BY_SEGMENT to "by_segment",
        RescoringStrategy.BY_SHARD to "by_shard",
    ),
)

/** Write-ahead log settings. Can only be chosen when the collection is created. */
@Serializable
public data class WalConfig(
    /** Size of one WAL segment, in megabytes. */
    @SerialName("wal_capacity_mb")
    @Serializable(with = SaturatingIntSerializer::class)
    public val capacityMb: Int? = null,

    /** How many segments to create ahead of the one in use. */
    @SerialName("wal_segments_ahead")
    @Serializable(with = SaturatingIntSerializer::class)
    public val segmentsAhead: Int? = null,

    /** How many closed segments to keep. A replica that was away for a while can catch up from them. */
    @SerialName("wal_retain_closed")
    @Serializable(with = SaturatingIntSerializer::class)
    public val retainClosed: Int? = null,
) {
    init {
        capacityMb?.let { require(it > 0) { "capacityMb must be > 0, was $it" } }
        segmentsAhead?.let { require(it >= 0) { "segmentsAhead must be >= 0, was $it" } }
        retainClosed?.let { require(it >= 0) { "retainClosed must be >= 0, was $it" } }
    }
}

/** Configuration of the tracker that maps point ids to their place in a segment. Qdrant 1.19.2 and later. */
@Serializable
public data class IdTrackerParams(
    /** Memory placement of the id mapping. */
    @SerialName("memory")
    public val memory: Memory? = null,
)
