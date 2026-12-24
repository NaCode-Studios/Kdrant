package dev.kdrant.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Per-collection limits Qdrant enforces on the requests it accepts.
 *
 * The point of strict mode is that the refusal happens on the server. A limit a client checks is a
 * limit the next client does not check, and a shared cluster has more than one client. These are the
 * knobs an operator sets so a query that would take the node down is refused rather than served.
 *
 * ```kotlin
 * qdrant.updateCollection("docs") {
 *     strictMode { enabled = true; maxQueryLimit = 1000; unindexedFilteringRetrieve = false }
 * }
 * ```
 *
 * Two of these describe the cluster's health rather than a policy, and are the reason this type is
 * here rather than only in a future release. [maxDiskUsagePercent] and [maxResidentMemoryPercent] make
 * a node refuse writes while still serving reads once it crosses them, which is the degraded state an
 * operator most needs the client to be predictable in: Kdrant raises
 * [dev.kdrant.KdrantException.ReadOnly] for it, which is retryable, rather than the credential failure
 * a bare 403 would otherwise look like.
 *
 * Which server versions enforce those two is worth knowing before relying on them. Qdrant 1.18 refuses
 * writes over either ceiling. Qdrant 1.19 replaced the family with a cluster-wide quota API: it removed
 * [maxDiskUsagePercent] outright, so a collection configured with it on 1.19 accepts the setting and
 * keeps accepting writes, and it deprecated [maxResidentMemoryPercent], which 1.21 still accepts. Both
 * are deprecated here, and
 * [quotas][dev.kdrant.QdrantClient.quotas] is what replaces them. The rate limits below are unaffected
 * and are enforced by every version.
 */
@Suppress("DEPRECATION") // This class validates its own deprecated properties; the warning is for callers.
@Serializable
public data class StrictModeConfig(
    /** Whether the limits below are enforced at all. */
    @SerialName("enabled")
    public val enabled: Boolean? = null,

    /** Largest `limit` an API without its own cap will accept. */
    @SerialName("max_query_limit")
    @Serializable(with = SaturatingIntSerializer::class)
    public val maxQueryLimit: Int? = null,

    /** Largest `timeout`, in seconds, a request may ask for. */
    @SerialName("max_timeout")
    @Serializable(with = SaturatingIntSerializer::class)
    public val maxTimeout: Int? = null,

    /** Allow filtering a search on a payload field with no index. `false` turns a full scan into an error. */
    @SerialName("unindexed_filtering_retrieve")
    public val unindexedFilteringRetrieve: Boolean? = null,

    /** Allow filtering an update on a payload field with no index. */
    @SerialName("unindexed_filtering_update")
    public val unindexedFilteringUpdate: Boolean? = null,

    /** Largest `hnswEf` a search may ask for. */
    @SerialName("search_max_hnsw_ef")
    @Serializable(with = SaturatingIntSerializer::class)
    public val searchMaxHnswEf: Int? = null,

    /** Whether an exact (brute-force) search is allowed. */
    @SerialName("search_allow_exact")
    public val searchAllowExact: Boolean? = null,

    /** Most points one upsert may carry. */
    @SerialName("upsert_max_batchsize")
    @Serializable(with = SaturatingIntSerializer::class)
    public val upsertMaxBatchSize: Int? = null,

    /** Most searches one batch may carry. */
    @SerialName("search_max_batchsize")
    @Serializable(with = SaturatingIntSerializer::class)
    public val searchMaxBatchSize: Int? = null,

    /** Reads per minute per replica; over it, Qdrant answers 429. */
    @SerialName("read_rate_limit")
    @Serializable(with = SaturatingIntSerializer::class)
    public val readRateLimit: Int? = null,

    /** Writes per minute per replica; over it, Qdrant answers 429. */
    @SerialName("write_rate_limit")
    @Serializable(with = SaturatingIntSerializer::class)
    public val writeRateLimit: Int? = null,

    /** Most points the collection may hold. */
    @SerialName("max_points_count")
    public val maxPointsCount: Long? = null,

    /** Conditions one filter may combine. */
    @SerialName("filter_max_conditions")
    @Serializable(with = SaturatingIntSerializer::class)
    public val filterMaxConditions: Int? = null,

    /**
     * Disk usage, as a percentage, past which the node refuses writes and keeps serving reads. This is
     * the read-only state [dev.kdrant.KdrantException.ReadOnly] names.
     *
     * Qdrant 1.19 removed this from strict mode and reserved its gRPC field, so a 1.19 server neither
     * enforces it nor reports it back. It is kept because a 1.18 server does, and because removing it
     * would break callers to no purpose; it will go in `3.0`.
     */
    @Deprecated(
        "Qdrant 1.19 replaced the per-collection disk ceiling with the cluster-wide quota API. " +
            "Set QuotaConfig.maxDiskUsagePercent through updateQuotas instead.",
        ReplaceWith("QuotaConfig(maxDiskUsagePercent = ...)", "dev.kdrant.model.QuotaConfig"),
    )
    @SerialName("max_disk_usage_percent")
    public val maxDiskUsagePercent: Int? = null,

    /**
     * Resident memory, as a percentage, past which memory-consuming writes are refused.
     *
     * Deprecated by Qdrant 1.19 in favour of the quota API. The server announced its removal for 1.21
     * and 1.21 still accepts it.
     */
    @Deprecated(
        "Qdrant 1.19 replaced this with the cluster-wide quota API and has announced its removal. " +
            "Set QuotaConfig.maxResidentMemoryPercent through updateQuotas instead.",
        ReplaceWith("QuotaConfig(maxResidentMemoryPercent = ...)", "dev.kdrant.model.QuotaConfig"),
    )
    @SerialName("max_resident_memory_percent")
    public val maxResidentMemoryPercent: Int? = null,

    /**
     * Refuse a read whose filter does not name a tenant. Qdrant 1.20.1 and later.
     *
     * It applies to a collection with a payload index created with `isTenant = true`: the filter's
     * top-level `must` then has to match one of those fields. It is the server-side answer to the query
     * that forgot its tenant and returned everybody's points. Reads by id are not affected.
     */
    @SerialName("require_tenant_filter")
    public val requireTenantFilter: Boolean? = null,

    /** Largest quantization `oversampling` a search may ask for. */
    @SerialName("search_max_oversampling")
    public val searchMaxOversampling: Double? = null,

    /** Most bytes of vectors the collection may hold, counting one replica. */
    @SerialName("max_collection_vector_size_bytes")
    public val maxCollectionVectorSizeBytes: Long? = null,

    /** Most bytes of payload the collection may hold, counting one replica. */
    @SerialName("max_collection_payload_size_bytes")
    public val maxCollectionPayloadSizeBytes: Long? = null,

    /** Most items one condition may list, in a `matchAny` for instance. */
    @SerialName("condition_max_size")
    @Serializable(with = SaturatingIntSerializer::class)
    public val conditionMaxSize: Int? = null,

    /** Limits on multivectors, by vector name. */
    @SerialName("multivector_config")
    public val multivectorConfig: Map<String, StrictModeMultivector>? = null,

    /** Limits on sparse vectors, by vector name. */
    @SerialName("sparse_config")
    public val sparseConfig: Map<String, StrictModeSparse>? = null,

    /** Most payload indexes the collection may have. */
    @SerialName("max_payload_index_count")
    @Serializable(with = SaturatingIntSerializer::class)
    public val maxPayloadIndexCount: Int? = null,
) {
    init {
        // Qdrant validates both as 1..100 and rejects 0, which reads as "no disk allowed" rather than
        // as the disabled state a caller writing zero has in mind. Catching it here says so where the
        // caller can still fix it, instead of as a validation error from the server.
        maxDiskUsagePercent?.let {
            require(it in 1..100) { "maxDiskUsagePercent must be in 1..100, was $it. Use null to leave it unset." }
        }
        maxResidentMemoryPercent?.let {
            require(it in 1..100) {
                "maxResidentMemoryPercent must be in 1..100, was $it. Use null to leave it unset."
            }
        }
        readRateLimit?.let { require(it > 0) { "readRateLimit must be > 0, was $it" } }
        writeRateLimit?.let { require(it > 0) { "writeRateLimit must be > 0, was $it" } }
    }
}

/** Strict-mode limit on one multivector. */
@Serializable
public data class StrictModeMultivector(
    /** Most vectors one point may hold in it. */
    @SerialName("max_vectors")
    @Serializable(with = SaturatingIntSerializer::class)
    public val maxVectors: Int? = null,
)

/** Strict-mode limit on one sparse vector. */
@Serializable
public data class StrictModeSparse(
    /** Most non-zero entries one point may hold in it. */
    @SerialName("max_length")
    @Serializable(with = SaturatingIntSerializer::class)
    public val maxLength: Int? = null,
)
