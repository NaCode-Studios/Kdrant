package dev.kdrant.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonPrimitive

/** A group of hits sharing the same `group_by` value, returned by `searchGroups`. */
@Serializable
public data class PointGroup(
    /** The shared value of the group-by field (a string or number). */
    @SerialName("id")
    public val id: JsonPrimitive,

    /** The scored points in this group. */
    @SerialName("hits")
    public val hits: List<ScoredPoint>,

    /** A point looked up by the group id, when a with-lookup option is used. */
    @SerialName("lookup")
    public val lookup: Record? = null,
)

/** Request body for `POST /collections/{name}/points/query/groups`. */
@Serializable
public data class SearchGroupsRequest(
    @SerialName("group_by")
    public val groupBy: String,

    @SerialName("group_size")
    public val groupSize: Int? = null,

    @SerialName("limit")
    public val limit: Int? = null,

    @SerialName("prefetch")
    public val prefetch: List<Prefetch>? = null,

    @SerialName("query")
    public val query: QueryInterface? = null,

    @SerialName("using")
    public val using: String? = null,

    @SerialName("filter")
    public val filter: Filter? = null,

    @SerialName("params")
    public val params: SearchParams? = null,

    @SerialName("score_threshold")
    public val scoreThreshold: Double? = null,

    @SerialName("with_payload")
    public val withPayload: WithPayload? = null,

    @SerialName("with_vector")
    public val withVector: Boolean? = null,

    @SerialName("lookup_from")
    public val lookupFrom: LookupLocation? = null,

    /**
     * Stable token sent as the `X-Qdrant-Route-Affinity` header rather than in the body, which is why it
     * is [Transient]. See [dev.kdrant.dsl.SearchBuilder.routeAffinity].
     */
    @Transient
    public val routeAffinity: String? = null,

    /** Restrict the search to the shards holding this key. `null` searches every shard. */
    @SerialName("shard_key")
    public val shardKey: ShardKey? = null,

    /** Fetch, for each group, the point of another collection whose id is the group's value. */
    @SerialName("with_lookup")
    public val withLookup: WithLookup? = null,

    /**
     * Which vectors to return, by name if need be. Overrides [withVector] when both are set.
     *
     * It is [Transient] because the two share one wire field, which the engine writes.
     */
    @Transient
    public val withVectors: WithVector? = null,
)

/**
 * Where to fetch the point a group stands for.
 *
 * It fits a collection of chunks grouped by document: the group's value is the document's id, and the
 * lookup brings back the document's own payload in the same request, instead of storing it on every chunk.
 */
@Serializable
public data class WithLookup(
    @SerialName("collection")
    public val collection: String,

    @SerialName("with_payload")
    public val withPayload: WithPayload? = null,

    @SerialName("with_vectors")
    public val withVectors: WithVector? = null,
)
