package dev.kdrant

import dev.kdrant.dsl.BatchSearchBuilder
import dev.kdrant.dsl.BatchUpdateBuilder
import dev.kdrant.dsl.CreateCollectionBuilder
import dev.kdrant.dsl.FilterBuilder
import dev.kdrant.dsl.PayloadIndexBuilder
import dev.kdrant.dsl.ScrollBuilder
import dev.kdrant.dsl.SearchBuilder
import dev.kdrant.dsl.SearchMatrixBuilder
import dev.kdrant.dsl.UpdateAliasesBuilder
import dev.kdrant.dsl.UpdateCollectionBuilder
import dev.kdrant.dsl.UpsertBuilder
import dev.kdrant.internal.DefaultQdrantClient
import dev.kdrant.model.AliasDescription
import dev.kdrant.model.ClusterOperation
import dev.kdrant.model.ClusterStatus
import dev.kdrant.model.CollectionClusterInfo
import dev.kdrant.model.CollectionDescription
import dev.kdrant.model.CollectionInfo
import dev.kdrant.model.CollectionOptimizations
import dev.kdrant.model.CreateCollectionRequest
import dev.kdrant.model.DeleteSelector
import dev.kdrant.model.FacetHit
import dev.kdrant.model.NamedVectorConfig
import dev.kdrant.model.OptimizationDetail
import dev.kdrant.model.Payload
import dev.kdrant.model.PayloadIndexParams
import dev.kdrant.model.PayloadSchemaType
import dev.kdrant.model.PointGroup
import dev.kdrant.model.PointId
import dev.kdrant.model.PointStruct
import dev.kdrant.model.PointVectors
import dev.kdrant.model.QuotaConfig
import dev.kdrant.model.QuotaStatus
import dev.kdrant.model.Record
import dev.kdrant.model.ReplicaState
import dev.kdrant.model.RequestOptions
import dev.kdrant.model.ScoredPoint
import dev.kdrant.model.SearchMatrixOffsets
import dev.kdrant.model.SearchMatrixPairs
import dev.kdrant.model.SearchOutcome
import dev.kdrant.model.ServerVersion
import dev.kdrant.model.ShardKey
import dev.kdrant.model.SharedIndexing
import dev.kdrant.model.SnapshotDescription
import dev.kdrant.model.SnapshotPriority
import dev.kdrant.model.UpdateCollectionRequest
import dev.kdrant.model.UpsertCondition
import dev.kdrant.model.WithLookup
import dev.kdrant.model.WithPayload
import dev.kdrant.model.WithVector
import dev.kdrant.transport.QdrantTransport
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * The user-facing Kdrant API. Coroutine-first: every operation is a `suspend` function.
 *
 * Obtain an instance from a transport factory, e.g. `Kdrant(host, port) { }` in
 * `kdrant-transport-rest`. Implements [AutoCloseable] — use it with `use { }`.
 *
 * Every operation performs network I/O and may throw a [KdrantException].
 */
public interface QdrantClient : AutoCloseable {

    /**
     * A view of this client that applies [options] to every request it makes: a timeout, a read
     * consistency, a write ordering, a shard key.
     *
     * ```kotlin
     * val strict = qdrant.withOptions(RequestOptions(consistency = ReadConsistency.Majority, timeout = 2.seconds))
     * strict.retrieve("orders", listOf(PointId.num(7)))
     * ```
     *
     * The view uses this client's connections, so making one costs nothing and it can be made per call.
     * Options add up: a view of a view keeps what the first one set, except where the second sets it too.
     * Closing a view does nothing, and closing this client closes its views with it.
     */
    public fun withOptions(options: RequestOptions): QdrantClient

    /**
     * Create a collection.
     *
     * ```kotlin
     * qdrant.createCollection("docs") {
     *     vector { size = 768; distance = Distance.COSINE }
     *     onDiskPayload = true
     * }
     * ```
     *
     * Creating a collection that already exists is rejected by the server, not treated as a no-op.
     *
     * @param name the collection name.
     * @param configure builds the collection settings (vectors, HNSW, on-disk payload, ...).
     * @throws KdrantException.InvalidRequest if the collection already exists or the settings are invalid.
     * @throws KdrantException.Unauthorized if the API key is missing or wrong.
     * @throws KdrantException.Timeout if the request exceeds the configured timeout.
     * @throws KdrantException.Transport on a connection failure or server error.
     */
    public suspend fun createCollection(name: String, configure: CreateCollectionBuilder.() -> Unit)

    /** Create a collection from a [request] built elsewhere, such as one read from a file. */
    public suspend fun createCollection(name: String, request: CreateCollectionRequest)

    /**
     * Create the collection if it is missing, and otherwise check that the one already there is the one
     * asked for — the primitive a rerunnable bootstrap script needs.
     *
     * ```kotlin
     * qdrant.ensureCollection("docs") { vector { size = 768; distance = Distance.COSINE } }
     * ```
     *
     * The check compares only what [configure] actually asked for: the dense vector names with their
     * size and distance, and the sparse vector names. Everything the server fills in by default (HNSW,
     * optimizers, quantization) is left alone, so a collection tuned after creation still passes. Read
     * [getCollection] for the full stored config.
     *
     * A mismatch fails loudly rather than being ignored, because the alternative is an application that
     * starts up and only discovers the wrong vector size on its first upsert.
     *
     * @return `true` if this call created the collection, `false` if it was already there.
     * @throws IllegalStateException if the existing collection's vectors differ from the requested ones,
     *   or the server returned no config to check against.
     */
    public suspend fun ensureCollection(name: String, configure: CreateCollectionBuilder.() -> Unit): Boolean

    /**
     * Update an existing collection's config (optimizers, HNSW, quantization).
     *
     * ```kotlin
     * qdrant.updateCollection("docs") {
     *     optimizers = OptimizersConfig(indexingThreshold = 20_000)
     *     quantization = QuantizationConfig.Scalar(quantile = 0.99f)
     * }
     * ```
     */
    public suspend fun updateCollection(name: String, configure: UpdateCollectionBuilder.() -> Unit)

    /** Update a collection from a [request] built elsewhere. A setting it leaves null is left unchanged. */
    public suspend fun updateCollection(name: String, request: UpdateCollectionRequest)

    /**
     * Delete a collection. Deleting a collection that does not exist is a no-op on the server.
     *
     * @param name the collection name.
     * @throws KdrantException.Unauthorized if the API key is missing or wrong.
     * @throws KdrantException.Timeout if the request exceeds the configured timeout.
     * @throws KdrantException.Transport on a connection failure or server error.
     */
    public suspend fun deleteCollection(name: String)

    /**
     * Upsert points into a collection.
     *
     * ```kotlin
     * qdrant.upsert("docs", wait = true) {
     *     point(id = 1) {
     *         vector(0.05f, 0.61f, 0.76f)
     *         payload("title" to "Intro", "lang" to "it")
     *     }
     * }
     * ```
     *
     * The transport may split a large batch into several sequential requests, which is **not
     * atomic**: if a later request fails, earlier points are already applied. Upsert is idempotent
     * per point id, so retrying the whole call is safe.
     *
     * @param name the collection name.
     * @param wait if true, return only once the change is applied; if false (default) it is queued.
     * @param configure builds the points to upsert.
     * @throws KdrantException.CollectionNotFound if the collection does not exist.
     * @throws KdrantException.InvalidRequest if a point is malformed (e.g. wrong vector size).
     * @throws KdrantException.Unauthorized if the API key is missing or wrong.
     * @throws KdrantException.Timeout if a request exceeds the configured timeout.
     * @throws KdrantException.Transport on a connection failure or server error.
     */
    public suspend fun upsert(name: String, wait: Boolean = false, configure: UpsertBuilder.() -> Unit)

    /**
     * Upsert points streamed from a [Flow] — ingest a large or unbounded source without materializing
     * it all in memory. The engine chunks the flow to stay under the request-size cap; as with the DSL
     * `upsert`, the chunks are applied sequentially and are **not** atomic across chunk boundaries.
     *
     * ```kotlin
     * qdrant.upsert("docs", embeddings.map { (id, v) -> PointStruct(PointId.num(id), VectorData.Dense(v)) })
     * ```
     */
    public suspend fun upsert(name: String, points: Flow<PointStruct>, wait: Boolean = false)

    /**
     * Upsert points streamed from a [Flow], touching only the ones [condition] allows. With the DSL
     * `upsert` the same is said with `mode` and `updateFilter { }`.
     *
     * ```kotlin
     * // Fill in what is missing, and leave alone what is already there.
     * qdrant.upsert("docs", backfill, UpsertCondition(mode = UpdateMode.INSERT_ONLY))
     * ```
     */
    public suspend fun upsert(
        name: String,
        points: Flow<PointStruct>,
        condition: UpsertCondition,
        wait: Boolean = false,
    )

    /** Upsert points from a lazy [Sequence], chunked by the engine (see the [Flow] overload). */
    public suspend fun upsert(name: String, points: Sequence<PointStruct>, wait: Boolean = false)

    /**
     * Nearest-vector search.
     *
     * ```kotlin
     * val hits = qdrant.search("docs") {
     *     query(queryVector)
     *     limit = 5
     *     filter { must { "lang" eq "en" } }
     * }
     * ```
     *
     * @throws KdrantException.CollectionNotFound if the collection does not exist.
     * @throws KdrantException.InvalidRequest if the query is malformed (e.g. wrong vector size).
     */
    public suspend fun search(name: String, configure: SearchBuilder.() -> Unit): List<ScoredPoint>

    /**
     * Run several searches in a single request; returns the hits for each, in the order added.
     *
     * ```kotlin
     * val (a, b) = qdrant.searchBatch("docs") { search { query(v1) }; search { query(v2) } }
     * ```
     */
    public suspend fun searchBatch(
        name: String,
        configure: BatchSearchBuilder.() -> Unit,
    ): List<List<ScoredPoint>>

    /**
     * As [searchBatch], with a search that cannot run reported in its own place.
     *
     * [searchBatch] fails as a whole when one of its searches does, so a single point that was deleted
     * loses every other answer in the batch. Here each search has an outcome of its own:
     *
     * ```kotlin
     * qdrant.searchBatchOutcomes("docs") { ids.forEach { search { query(it) } } }.forEach { outcome ->
     *     when (outcome) {
     *         is SearchOutcome.Hits -> show(outcome.points)
     *         is SearchOutcome.Failed -> log(outcome.error.message)
     *     }
     * }
     * ```
     *
     * Qdrant 1.20.3 and later. An older server does not know the setting and fails the whole batch. So does
     * a failure that is not about one search, such as a collection that does not exist.
     */
    public suspend fun searchBatchOutcomes(
        name: String,
        configure: BatchSearchBuilder.() -> Unit,
    ): List<SearchOutcome>

    /**
     * Grouped search: return hits grouped by the [groupBy] payload field.
     *
     * @param groupSize max hits per group. @param limit max number of groups.
     * @param withLookup fetch, for each group, the point of another collection whose id is the group's
     *   value, such as the document a group of chunks belongs to. It comes back in [PointGroup.lookup].
     */
    public suspend fun searchGroups(
        name: String,
        groupBy: String,
        groupSize: Int? = null,
        limit: Int? = null,
        withLookup: WithLookup? = null,
        configure: SearchBuilder.() -> Unit,
    ): List<PointGroup>

    /**
     * Stream all points (optionally filtered) as a cold [Flow], transparently following the
     * server's pagination cursor. Cancellation and backpressure are cooperative.
     *
     * ```kotlin
     * qdrant.scroll("docs", pageSize = 256) { filter { must { "lang" eq "en" } } }
     *     .collect { record -> /* ... */ }
     * ```
     *
     * Points arrive ordered by id unless the builder sets an
     * [orderBy][dev.kdrant.dsl.ScrollBuilder.orderBy]. Qdrant returns no page cursor for an ordered
     * scroll, so this follows the order value instead and drops the points a page repeats at the
     * boundary; a point is therefore emitted exactly once either way.
     *
     * @param pageSize how many points to fetch per request.
     * @throws IllegalStateException if an ordered scroll cannot advance because more than [pageSize]
     *   points share one order value, or the server returned a page without order values.
     */
    public fun scroll(name: String, pageSize: Int = 64, configure: ScrollBuilder.() -> Unit = {}): Flow<Record>

    /**
     * Delete points by id.
     *
     * @param wait if true, return only once the change is applied.
     * @throws KdrantException.CollectionNotFound if the collection does not exist.
     */
    public suspend fun delete(name: String, ids: List<PointId>, wait: Boolean = false)

    /**
     * Delete every point matching the given filter.
     *
     * ```kotlin
     * qdrant.delete("docs") { must { "lang" eq "en" } }
     * ```
     */
    public suspend fun delete(name: String, wait: Boolean = false, filter: FilterBuilder.() -> Unit)

    /**
     * Delete the points chosen by an already-built [DeleteSelector] — the form the framework adapters use,
     * where the filter comes from a translator rather than the DSL.
     *
     * @throws IllegalArgumentException if the selector carries no ids, or a filter with no conditions
     *   (which would match every point).
     */
    public suspend fun delete(name: String, selector: DeleteSelector, wait: Boolean = false)

    /**
     * Whether a collection exists. Returns `false` (not an error) for a missing collection.
     *
     * @throws KdrantException.Unauthorized if the API key is missing or wrong.
     * @throws KdrantException.Timeout if the request exceeds the configured timeout.
     * @throws KdrantException.Transport on a connection failure or server error.
     */
    public suspend fun collectionExists(name: String): Boolean

    /**
     * Fetch a collection's status and point counts.
     *
     * @throws KdrantException.CollectionNotFound if the collection does not exist.
     * @throws KdrantException.Unauthorized if the API key is missing or wrong.
     * @throws KdrantException.Timeout if the request exceeds the configured timeout.
     * @throws KdrantException.Transport on a connection failure or server error.
     */
    public suspend fun getCollection(name: String): CollectionInfo

    /**
     * Count the points in a collection.
     *
     * @param exact an exact count (default) vs a faster approximate one.
     * @param routeAffinity a stable token pinning this read to one replica; see
     *   [dev.kdrant.dsl.SearchBuilder.routeAffinity].
     * @throws KdrantException.CollectionNotFound if the collection does not exist.
     * @throws KdrantException.Unauthorized if the API key is missing or wrong.
     * @throws KdrantException.Timeout if the request exceeds the configured timeout.
     * @throws KdrantException.Transport on a connection failure or server error.
     */
    public suspend fun count(name: String, exact: Boolean = true, routeAffinity: String? = null): Long

    /**
     * Count the points in a collection that match a filter.
     *
     * ```kotlin
     * val n = qdrant.count("docs") { must { "lang" eq "en" } }
     * ```
     *
     * @param routeAffinity a stable token pinning this read to one replica; see
     *   [dev.kdrant.dsl.SearchBuilder.routeAffinity].
     * @throws KdrantException.CollectionNotFound if the collection does not exist.
     */
    public suspend fun count(
        name: String,
        exact: Boolean = true,
        routeAffinity: String? = null,
        filter: FilterBuilder.() -> Unit,
    ): Long

    /**
     * Retrieve points by id.
     *
     * @throws IllegalArgumentException if [ids] is empty.
     * @throws KdrantException.CollectionNotFound if the collection does not exist.
     * @throws KdrantException.Unauthorized if the API key is missing or wrong.
     * @throws KdrantException.Timeout if the request exceeds the configured timeout.
     * @throws KdrantException.Transport on a connection failure or server error.
     */
    public suspend fun retrieve(
        name: String,
        ids: List<PointId>,
        withPayload: WithPayload? = null,
        withVector: Boolean? = null,
        routeAffinity: String? = null,
    ): List<Record>

    /** Retrieve points by id with only the vectors [withVectors] names, e.g. `WithVector.include("title")`. */
    public suspend fun retrieve(
        name: String,
        ids: List<PointId>,
        withVectors: WithVector,
        withPayload: WithPayload? = null,
        routeAffinity: String? = null,
    ): List<Record>

    /**
     * Create a payload field index so filtering on [field] scales. Without an index, filters do a
     * full scan.
     *
     * ```kotlin
     * qdrant.createPayloadIndex("docs", "lang", PayloadSchemaType.KEYWORD)
     * ```
     */
    public suspend fun createPayloadIndex(
        name: String,
        field: String,
        schema: PayloadSchemaType,
        wait: Boolean = false,
    )

    /**
     * Create a payload field index, choosing the parameters that index type accepts.
     *
     * ```kotlin
     * qdrant.createPayloadIndex("docs", "body") {
     *     text { tokenizer = Tokenizer.WORD; phraseMatching = true }
     * }
     * ```
     *
     * Two of those parameters decide whether a query works rather than how fast it is. A `matchPhrase`
     * filter matches nothing unless the text index was built with `phraseMatching = true`, and a
     * multi-tenant collection is only laid out per tenant if its tenant field's index says
     * `isTenant = true`. The rest are cost, `onDisk` above all.
     *
     * @throws IllegalArgumentException if [configure] names no index type, or more than one.
     */
    public suspend fun createPayloadIndex(
        name: String,
        field: String,
        wait: Boolean = false,
        configure: PayloadIndexBuilder.() -> Unit,
    )

    /**
     * Create a payload field index that is already described, as [IndexGap.needs] gives them and as a
     * collection reports its own.
     */
    public suspend fun createPayloadIndex(
        name: String,
        field: String,
        index: PayloadIndexParams,
        wait: Boolean = false,
    )

    /** Delete a payload field index. */
    public suspend fun deletePayloadIndex(name: String, field: String, wait: Boolean = false)

    /**
     * Merge [payload] into the selected points' payload (existing keys are kept). Select the points
     * with `DeleteSelector.Ids(...)` or `DeleteSelector.ByFilter(filter { ... })`.
     *
     * @param key an optional payload path to assign under (nested set).
     */
    public suspend fun setPayload(
        name: String,
        payload: Payload,
        selector: DeleteSelector,
        key: String? = null,
        wait: Boolean = false,
    )

    /**
     * Replace the selected points' whole payload with [payload].
     *
     * To replace one top-level key and keep the others, send that key to [setPayload]: a merge replaces
     * the value of each key it is given. Qdrant's own API has a `key` parameter here that looks like a
     * way to do it. The server ignores it and drops the rest of the payload, so it is not offered.
     */
    public suspend fun overwritePayload(
        name: String,
        payload: Payload,
        selector: DeleteSelector,
        wait: Boolean = false,
    )

    /** Delete [keys] from the selected points' payload. */
    public suspend fun deletePayload(
        name: String,
        keys: List<String>,
        selector: DeleteSelector,
        wait: Boolean = false,
    )

    /** Clear all payload from the selected points. */
    public suspend fun clearPayload(name: String, selector: DeleteSelector, wait: Boolean = false)

    /**
     * Apply a mixed sequence of point, vector and payload changes in one request, in the order given.
     *
     * ```kotlin
     * qdrant.batchUpdate("docs", wait = true) {
     *     upsert { point(1) { vector(0.1f, 0.2f) } }
     *     setPayload(payloadOf("reviewed" to true), byId(1))
     *     delete(byFilter { must { "stale" eq true } })
     * }
     * ```
     *
     * Ordered, **not transactional**: a later operation sees the effect of an earlier one, but there is
     * no rollback across the batch — if the third operation fails, the first two stay applied.
     *
     * @throws IllegalArgumentException if no operation is added.
     * @throws KdrantException.CollectionNotFound if the collection does not exist.
     */
    public suspend fun batchUpdate(name: String, wait: Boolean = false, configure: BatchUpdateBuilder.() -> Unit)

    /**
     * Update the vectors of existing points, keeping their payload.
     *
     * ```kotlin
     * qdrant.updateVectors("docs", listOf(PointVectors(PointId.num(1), VectorData.Dense(newEmbedding))))
     * ```
     */
    public suspend fun updateVectors(name: String, points: List<PointVectors>, wait: Boolean = false)

    /** Update the vectors of the points that match [onlyIf], and leave the others as they are. */
    public suspend fun updateVectors(
        name: String,
        points: List<PointVectors>,
        wait: Boolean = false,
        onlyIf: FilterBuilder.() -> Unit,
    )

    /**
     * Add a vector to a collection that already exists, so a new embedding model does not take a new
     * collection. Points have no value for it until [updateVectors] gives them one.
     *
     * ```kotlin
     * qdrant.createNamedVector("docs", "title_v2", NamedVectorConfig.Dense(1024, Distance.COSINE), wait = true)
     * ```
     */
    public suspend fun createNamedVector(
        name: String,
        vector: String,
        config: NamedVectorConfig,
        wait: Boolean = false,
    )

    /** Remove a named vector from a collection, with every point's value for it. There is no undo. */
    public suspend fun deleteNamedVector(name: String, vector: String, wait: Boolean = false)

    /** Delete the named [vectors] from the selected points. */
    public suspend fun deleteVectors(
        name: String,
        vectors: List<String>,
        selector: DeleteSelector,
        wait: Boolean = false,
    )

    /**
     * Apply alias changes as one atomic batch — the primitive behind zero-downtime reindexing.
     *
     * ```kotlin
     * qdrant.updateAliases {
     *     deleteAlias("docs")
     *     createAlias(collection = "docs-v2", alias = "docs")
     * }
     * ```
     *
     * @param timeout optional server-side commit timeout, in seconds.
     * @throws IllegalArgumentException if no action is added.
     */
    public suspend fun updateAliases(timeout: Int? = null, configure: UpdateAliasesBuilder.() -> Unit)

    /**
     * How the collection's shards are spread across the cluster, as the answering peer sees it.
     *
     * ```kotlin
     * val info = qdrant.collectionClusterInfo("docs")
     * val moving = info.shardTransfers.isNotEmpty()
     * ```
     *
     * @throws KdrantException.CollectionNotFound if the collection does not exist.
     */
    public suspend fun collectionClusterInfo(name: String): CollectionClusterInfo

    /**
     * Move, replicate or drop a shard.
     *
     * ```kotlin
     * qdrant.updateCollectionCluster("docs", ClusterOperation.ReplicateShard(shardId = 0, fromPeerId = 1, toPeerId = 2))
     * ```
     *
     * These move data between peers, so the call returns once the transfer is **accepted**, not once it
     * has finished. Watch [collectionClusterInfo]'s `shardTransfers` to see it complete.
     *
     * @param timeout optional server-side commit timeout, in seconds.
     */
    public suspend fun updateCollectionCluster(
        name: String,
        operation: ClusterOperation,
        timeout: Int? = null,
    )

    /**
     * Create a custom sharding key, so a query that names it touches only its shards.
     *
     * ```kotlin
     * qdrant.createShardKey("docs", ShardKey.of("eu-west"), shardsNumber = 2)
     * ```
     *
     * The collection must have been created with custom sharding for this to be accepted.
     *
     * @param shardsNumber shards to create for this key; the server's default when null.
     * @param replicationFactor replicas per shard; the server's default when null.
     * @param placement peer ids allowed to hold these shards; anywhere when null.
     * @param timeout optional server-side commit timeout, in seconds.
     * @param initialState see [dev.kdrant.model.CreateShardKeyRequest.initialState]. Leave it null unless the
     *   shards are to be filled by [ClusterOperation.ReplicatePoints].
     */
    public suspend fun createShardKey(
        name: String,
        shardKey: ShardKey,
        shardsNumber: Int? = null,
        replicationFactor: Int? = null,
        placement: List<Long>? = null,
        timeout: Int? = null,
        initialState: ReplicaState? = null,
    )

    /** The shard keys of a collection. Empty when it does not use custom sharding. */
    public suspend fun listShardKeys(name: String): List<ShardKey>

    /**
     * Drop a custom sharding key **and the points in its shards**. There is no undo.
     *
     * @param timeout optional server-side commit timeout, in seconds.
     */
    public suspend fun deleteShardKey(name: String, shardKey: ShardKey, timeout: Int? = null)

    /**
     * The cluster as the peer that answers sees it: its members, who leads, and what could not be delivered.
     *
     * On a node that runs alone the status says so and the rest is empty. REST only.
     */
    public suspend fun clusterStatus(): ClusterStatus

    /**
     * Telemetry of the whole cluster in one answer: peers, collections, transfers and resharding.
     * [telemetry] covers only the node that answers. REST only.
     *
     * @param timeout how long to wait for the other peers, in seconds.
     */
    public suspend fun clusterTelemetry(detailsLevel: Int? = null, timeout: Int? = null): JsonObject

    /**
     * Take a peer out of the cluster. REST only.
     *
     * Refused while the peer still holds shards, so move them first. [force] removes it anyway, and data
     * whose only replica was there is gone.
     */
    public suspend fun removePeer(peerId: Long, force: Boolean = false, timeout: Int? = null)

    /** Have the peer that answers fetch the consensus state again, when it has fallen behind. REST only. */
    public suspend fun recoverRaftState()

    /** Whether new index builds go to a shared indexing service. Qdrant 1.21 and later, REST only. */
    public suspend fun sharedIndexing(): SharedIndexing

    /**
     * Send new index builds to the shared indexing service, or keep them on each node. It holds for the
     * whole cluster and survives restarts. The service itself is set up in the server's configuration, and
     * without one this is refused. Qdrant 1.21 and later, REST only.
     *
     * @param wait return only once the node that answers has the new setting.
     */
    public suspend fun setSharedIndexing(enabled: Boolean, wait: Boolean = false)

    /** List every alias across all collections. */
    public suspend fun listAliases(): List<AliasDescription>

    /** List the aliases pointing at [name]. */
    public suspend fun listCollectionAliases(name: String): List<AliasDescription>

    /**
     * Kubernetes-style health probe: `true` when the node is healthy. Returns `false` (rather than
     * throwing) when the server responds not-healthy; still throws [KdrantException.Transport] if the
     * server can't be reached at all.
     */
    public suspend fun healthz(): Boolean

    /** Readiness probe: `true` when the node is ready to serve. See [healthz] for the error contract. */
    public suspend fun readyz(): Boolean

    /** Liveness probe: `true` when the node is alive. See [healthz] for the error contract. */
    public suspend fun livez(): Boolean

    /** List all collection names on the server. */
    public suspend fun listCollections(): List<CollectionDescription>

    /**
     * The cluster-wide resource quota and how close this node is to it.
     *
     * A quota is worth reading rather than discovering. Once it is enforced, an update that would take
     * a node past a limit is refused, and a client that only finds out by being refused is a client
     * that retries into the same wall: [KdrantException.RateLimited] says waiting is worth it and
     * cannot say how much room is left. This says.
     *
     * The configuration is cluster-wide; the utilization is not. [QuotaStatus.usage] is the node that
     * answered and [QuotaStatus.peers] is what the others report about themselves, because memory and
     * disk are node-local.
     *
     * Qdrant 1.19 and later, over the REST engine. The gRPC engine throws, naming REST.
     */
    public suspend fun quotas(): QuotaStatus

    /**
     * Replace the cluster-wide resource quota, returning the status that is now in force.
     *
     * Replaces rather than merges: a field left null in [config] unsets that limit rather than keeping
     * the one already there. Read [quotas] first and copy if that is not what you want.
     *
     * @param wait return only once the peer that answers has the new configuration, rather than as soon as
     *   the change is proposed to the cluster.
     */
    public suspend fun updateQuotas(config: QuotaConfig, wait: Boolean = false): QuotaStatus

    /**
     * What the server is and which version it runs, for an application that has to choose by it.
     *
     * It answers without a key even on a server that requires one.
     */
    public suspend fun serverVersion(): ServerVersion

    /**
     * What the collection's optimizers are doing, and how much is left. REST only.
     *
     * ```kotlin
     * val left = qdrant.optimizations("docs").summary.queuedPoints
     * ```
     *
     * @param include the lists to add to the summary and the running optimizations.
     * @param completedLimit how many finished optimizations to list, the latest first. 16 by default.
     */
    public suspend fun optimizations(
        name: String,
        include: Set<OptimizationDetail> = emptySet(),
        completedLimit: Int? = null,
    ): CollectionOptimizations

    /**
     * The server's telemetry as a raw JSON object (shape is server-version-specific).
     *
     * @param detailsLevel how much to include, from 0 up.
     * @param perCollection whether to split request statistics by collection.
     * @param anonymize whether to leave out what identifies the deployment, such as collection names.
     */
    public suspend fun telemetry(
        detailsLevel: Int? = null,
        perCollection: Boolean? = null,
        anonymize: Boolean? = null,
    ): JsonObject

    /**
     * The server's Prometheus metrics as a text-exposition-format string.
     *
     * @param perCollection whether to label request metrics by collection instead of adding them up.
     * @param anonymize whether to leave out what identifies the deployment.
     */
    public suspend fun metrics(perCollection: Boolean? = null, anonymize: Boolean? = null): String

    /** Detected performance issues as raw JSON (shape is server-version-specific). */
    public suspend fun listIssues(): JsonElement

    /** Clear the server's collected performance issues. */
    public suspend fun clearIssues()

    /**
     * Count the distinct values of a payload [key] among matching points (a payload histogram).
     *
     * ```kotlin
     * val langs = qdrant.facet("docs", key = "lang", limit = 20) { must { "year" gte 2020 } }
     * ```
     *
     * @param limit max number of distinct values to return.
     * @param exact an exact count (slower) vs the default approximate one.
     * @throws KdrantException.CollectionNotFound if the collection does not exist.
     */
    public suspend fun facet(
        name: String,
        key: String,
        limit: Int? = null,
        exact: Boolean = false,
        filter: FilterBuilder.() -> Unit = {},
    ): List<FacetHit>

    /**
     * Sample points and return the pairwise distance matrix in pairs form (an explicit edge list).
     *
     * ```kotlin
     * val matrix = qdrant.searchMatrixPairs("docs") { sample = 100; limit = 5 }
     * ```
     *
     * @throws KdrantException.CollectionNotFound if the collection does not exist.
     */
    public suspend fun searchMatrixPairs(
        name: String,
        configure: SearchMatrixBuilder.() -> Unit = {},
    ): SearchMatrixPairs

    /** As [searchMatrixPairs] but in sparse-coordinate (offsets) form, compact for clustering input. */
    public suspend fun searchMatrixOffsets(
        name: String,
        configure: SearchMatrixBuilder.() -> Unit = {},
    ): SearchMatrixOffsets

    /**
     * Create a snapshot of the collection [name]; the returned [SnapshotDescription.name] identifies it
     * for later download or recover.
     *
     * @param wait if `true` (the default) return only once the snapshot exists; if `false` it is built in
     *   the background, and what comes back is [SnapshotDescription.PENDING]. Note snapshot `wait` defaults to `true` — the opposite of the mutation `wait` flags.
     * @throws KdrantException.CollectionNotFound if the collection does not exist.
     */
    public suspend fun createSnapshot(name: String, wait: Boolean = true): SnapshotDescription

    /** List the collection [name]'s snapshots. */
    public suspend fun listSnapshots(name: String): List<SnapshotDescription>

    /** Delete the snapshot [snapshotName] of collection [name]. */
    public suspend fun deleteSnapshot(name: String, snapshotName: String, wait: Boolean = true)

    /**
     * Recover collection [name] from a snapshot at [location] — an `http(s)://` URL (e.g. another node's
     * snapshot) or a `file:///` path the server can read.
     *
     * @param priority which data wins if the collection has replicas (see [SnapshotPriority]).
     * @param checksum optional SHA-256 checksum verified before recovery.
     * @param apiKey the key the server presents when it fetches [location], if that takes one. It travels in
     *   the request body, so a client that logs bodies logs it too.
     * @throws KdrantException.CollectionNotFound if the collection does not exist.
     */
    public suspend fun recoverSnapshot(
        name: String,
        location: String,
        priority: SnapshotPriority? = null,
        checksum: String? = null,
        wait: Boolean = true,
        apiKey: String? = null,
    )

    /**
     * Stream a collection snapshot's bytes as a cold [Flow], to save a backup without buffering the
     * whole (potentially multi-GB) file in memory.
     *
     * ```kotlin
     * val snap = qdrant.createSnapshot("docs")
     * File("docs.snapshot").outputStream().use { out ->
     *     qdrant.downloadSnapshot("docs", snap.name).collect { out.write(it) }
     * }
     * ```
     */
    public fun downloadSnapshot(name: String, snapshotName: String): Flow<ByteArray>

    /**
     * Upload a snapshot file (streamed from [data]) and recover collection [name] from it.
     *
     * @param priority which data wins if the collection has replicas (see [SnapshotPriority]).
     * @param checksum optional SHA-256 checksum verified before recovery.
     */
    public suspend fun uploadSnapshot(
        name: String,
        data: Flow<ByteArray>,
        priority: SnapshotPriority? = null,
        checksum: String? = null,
        wait: Boolean = true,
    )

    /**
     * Create a snapshot of a single shard rather than the whole collection.
     *
     * ```kotlin
     * val info = qdrant.collectionClusterInfo("docs")
     * val snap = qdrant.createShardSnapshot("docs", info.localShards.first().shardId)
     * ```
     *
     * On a sharded collection a whole-collection snapshot is every shard at once, which on a large
     * collection is the difference between a backup that fits in a window and one that does not. Shard
     * ids come from [collectionClusterInfo].
     *
     * @param wait if `true` (the default) return only once the snapshot exists. See [createSnapshot].
     * @throws KdrantException.CollectionNotFound if the collection does not exist.
     * @throws KdrantException.InvalidRequest if the shard is not on the node that answered.
     */
    public suspend fun createShardSnapshot(name: String, shardId: Int, wait: Boolean = true): SnapshotDescription

    /** List the snapshots of one shard. */
    public suspend fun listShardSnapshots(name: String, shardId: Int): List<SnapshotDescription>

    /** Delete a shard snapshot. */
    public suspend fun deleteShardSnapshot(
        name: String,
        shardId: Int,
        snapshotName: String,
        wait: Boolean = true,
    )

    /**
     * Recover one shard from a snapshot at [location], leaving the collection's other shards alone.
     *
     * @param priority which data wins if the shard has replicas (see [SnapshotPriority]).
     * @param checksum optional SHA-256 checksum verified before recovery.
     * @param apiKey the key the server presents when it fetches [location], if that takes one.
     */
    public suspend fun recoverShardSnapshot(
        name: String,
        shardId: Int,
        location: String,
        priority: SnapshotPriority? = null,
        checksum: String? = null,
        wait: Boolean = true,
        apiKey: String? = null,
    )

    /** Stream a shard snapshot's bytes as a cold [Flow]. See [downloadSnapshot]. */
    public fun downloadShardSnapshot(name: String, shardId: Int, snapshotName: String): Flow<ByteArray>

    /**
     * Stream the shard as it is now, as a snapshot file the server does not keep. It is
     * [createShardSnapshot], [downloadShardSnapshot] and [deleteShardSnapshot] in one request.
     */
    public fun downloadShardSnapshot(name: String, shardId: Int): Flow<ByteArray>

    /** Upload a shard snapshot file (streamed from [data]) and recover that shard from it. */
    public suspend fun uploadShardSnapshot(
        name: String,
        shardId: Int,
        data: Flow<ByteArray>,
        priority: SnapshotPriority? = null,
        checksum: String? = null,
        wait: Boolean = true,
    )

    /** Create a snapshot of the whole storage (all collections). See [createSnapshot] for the `wait` note. */
    public suspend fun createStorageSnapshot(wait: Boolean = true): SnapshotDescription

    /** List whole-storage snapshots. */
    public suspend fun listStorageSnapshots(): List<SnapshotDescription>

    /** Delete the whole-storage snapshot [snapshotName]. */
    public suspend fun deleteStorageSnapshot(snapshotName: String, wait: Boolean = true)

    /** Stream a whole-storage snapshot's bytes as a cold [Flow]. See [downloadSnapshot]. */
    public fun downloadStorageSnapshot(snapshotName: String): Flow<ByteArray>
}

/** Wraps a [QdrantTransport] into a [QdrantClient]. Used by transport factories. */
public fun QdrantClient(transport: QdrantTransport): QdrantClient = DefaultQdrantClient(transport, RequestOptions())
