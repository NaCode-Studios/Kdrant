package dev.kdrant.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive

/** A search hit: a point with its similarity [score]. */
@Serializable
public data class ScoredPoint(
    @SerialName("id")
    public val id: PointId,

    @SerialName("score")
    public val score: Float,

    @SerialName("version")
    public val version: Long? = null,

    @SerialName("payload")
    public val payload: Payload? = null,

    @SerialName("vector")
    public val vector: VectorData? = null,

    /** The shard key the point is stored under, on a collection with custom sharding. */
    @SerialName("shard_key")
    public val shardKey: ShardKey? = null,

    /** The value the point was ordered by, for an order-by query. */
    @SerialName("order_value")
    public val orderValue: JsonPrimitive? = null,

    /**
     * The score each prefetch gave this point, in the order the prefetches were added, when
     * `withPrefetchScores` asked for them. An entry is `null` when that prefetch did not find the point.
     */
    @SerialName("prefetch")
    public val prefetch: List<PrefetchScore?>? = null,
)

/** How one prefetch scored a point, before the outer query combined or rescored it. */
@Serializable
public data class PrefetchScore(
    /** `null` when the prefetch produces no score, such as one that only orders by a field. */
    @SerialName("score")
    public val score: Float? = null,

    /** The same, for the prefetches nested in this one. */
    @SerialName("prefetch")
    public val prefetch: List<PrefetchScore?>? = null,
)
