package dev.kdrant.transport

import dev.kdrant.model.AliasDescription
import dev.kdrant.model.AliasOperation
import dev.kdrant.model.ClusterOperation
import dev.kdrant.model.ClusterStatus
import dev.kdrant.model.CollectionClusterInfo
import dev.kdrant.model.CollectionDescription
import dev.kdrant.model.CollectionInfo
import dev.kdrant.model.CollectionOptimizations
import dev.kdrant.model.CreateCollectionRequest
import dev.kdrant.model.CreateShardKeyRequest
import dev.kdrant.model.DeleteSelector
import dev.kdrant.model.FacetHit
import dev.kdrant.model.Filter
import dev.kdrant.model.NamedVectorConfig
import dev.kdrant.model.OptimizationDetail
import dev.kdrant.model.Payload
import dev.kdrant.model.PayloadIndexParams
import dev.kdrant.model.PayloadSchemaType
import dev.kdrant.model.PointGroup
import dev.kdrant.model.PointId
import dev.kdrant.model.PointStruct
import dev.kdrant.model.PointVectors
import dev.kdrant.model.PointsUpdateOperation
import dev.kdrant.model.QuotaConfig
import dev.kdrant.model.QuotaStatus
import dev.kdrant.model.Record
import dev.kdrant.model.RequestOptions
import dev.kdrant.model.ScoredPoint
import dev.kdrant.model.ScrollPage
import dev.kdrant.model.ScrollRequest
import dev.kdrant.model.SearchGroupsRequest
import dev.kdrant.model.SearchMatrixOffsets
import dev.kdrant.model.SearchMatrixPairs
import dev.kdrant.model.SearchMatrixRequest
import dev.kdrant.model.SearchOutcome
import dev.kdrant.model.SearchRequest
import dev.kdrant.model.ServerVersion
import dev.kdrant.model.ShardKey
import dev.kdrant.model.SharedIndexing
import dev.kdrant.model.SnapshotDescription
import dev.kdrant.model.SnapshotPriority
import dev.kdrant.model.UpdateCollectionRequest
import dev.kdrant.model.UpsertCondition
import dev.kdrant.model.WithPayload
import dev.kdrant.model.WithVector
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Wire-protocol seam. Concrete engines (the REST/Ktor engine lives in `kdrant-transport-rest`;
 * a gRPC engine can be added later) implement this interface so the public models and DSL in
 * `kdrant-core` stay independent of the wire protocol.
 *
 * Implementations receive already-built request models (the DSL lives above this seam) and must
 * translate transport failures into a [dev.kdrant.KdrantException], always re-throwing
 * [kotlinx.coroutines.CancellationException].
 */
public interface QdrantTransport : AutoCloseable {

    /**
     * A view of this transport that applies [options] to every request, over the same connections.
     *
     * [options] replace the ones this transport has rather than adding to them. Closing the view does
     * nothing: the connections belong to the transport it came from.
     */
    public fun withOptions(options: RequestOptions): QdrantTransport

    /** Create a collection (`PUT /collections/{name}`). */
    public suspend fun createCollection(name: String, request: CreateCollectionRequest)

    /** Update an existing collection's config (`PATCH /collections/{name}`). */
    public suspend fun updateCollection(name: String, request: UpdateCollectionRequest)

    /** Delete a collection (`DELETE /collections/{name}`). */
    public suspend fun deleteCollection(name: String)

    /**
     * Upsert points (`PUT /collections/{name}/points`). Implementations are responsible for
     * any transport-specific batching (e.g. the REST engine splits [points] to stay under the
     * 32 MiB payload cap). [wait] maps to `?wait=`.
     */
    public suspend fun upsert(name: String, points: List<PointStruct>, wait: Boolean)

    /** Upsert points streamed from a [Flow], chunked by the engine's batch size (`PUT /collections/{name}/points`). */
    public suspend fun upsert(name: String, points: Flow<PointStruct>, wait: Boolean)

    /** As the streaming [upsert], touching only the points [condition] allows. */
    public suspend fun upsert(name: String, points: Flow<PointStruct>, wait: Boolean, condition: UpsertCondition)

    /** Nearest-vector search (`POST /collections/{name}/points/query`). */
    public suspend fun query(name: String, request: SearchRequest): List<ScoredPoint>

    /** Batch nearest-vector search (`POST /collections/{name}/points/query/batch`). */
    public suspend fun queryBatch(name: String, requests: List<SearchRequest>): List<List<ScoredPoint>>

    /**
     * As [queryBatch], with a search that cannot run reported in its own place instead of failing them all
     * (`on_error: fail_query`). Qdrant 1.20.3 and later.
     */
    public suspend fun queryBatchOutcomes(name: String, requests: List<SearchRequest>): List<SearchOutcome>

    /** Grouped nearest-vector search (`POST /collections/{name}/points/query/groups`). */
    public suspend fun queryGroups(name: String, request: SearchGroupsRequest): List<PointGroup>

    /** Create a payload field index (`PUT /collections/{name}/index`). */
    public suspend fun createPayloadIndex(name: String, field: String, schema: PayloadSchemaType, wait: Boolean)

    /**
     * Create a payload field index with the parameters that index type accepts
     * (`PUT /collections/{name}/index`). The type is carried by [params].
     */
    public suspend fun createPayloadIndex(name: String, field: String, params: PayloadIndexParams, wait: Boolean)

    /** Delete a payload field index (`DELETE /collections/{name}/index/{field}`). */
    public suspend fun deletePayloadIndex(name: String, field: String, wait: Boolean)

    /** Merge [payload] into the selected points (`POST /collections/{name}/points/payload`). */
    public suspend fun setPayload(name: String, payload: Payload, selector: DeleteSelector, key: String?, wait: Boolean)

    /** Replace the payload of the selected points (`PUT /collections/{name}/points/payload`). */
    public suspend fun overwritePayload(name: String, payload: Payload, selector: DeleteSelector, wait: Boolean)

    /** Delete [keys] from the selected points' payload (`POST /collections/{name}/points/payload/delete`). */
    public suspend fun deletePayload(name: String, keys: List<String>, selector: DeleteSelector, wait: Boolean)

    /** Clear all payload from the selected points (`POST /collections/{name}/points/payload/clear`). */
    public suspend fun clearPayload(name: String, selector: DeleteSelector, wait: Boolean)

    /** Update the vectors of existing points (`PUT /collections/{name}/points/vectors`). */
    public suspend fun updateVectors(name: String, points: List<PointVectors>, wait: Boolean)

    /** As [updateVectors], leaving out the points that do not match [onlyIf]. */
    public suspend fun updateVectors(name: String, points: List<PointVectors>, wait: Boolean, onlyIf: Filter)

    /**
     * Apply an ordered sequence of point/vector/payload operations in one request
     * (`POST /collections/{name}/points/batch`). Ordered but not transactional.
     */
    public suspend fun batchUpdate(name: String, operations: List<PointsUpdateOperation>, wait: Boolean)

    /** Add a vector to an existing collection (`PUT /collections/{name}/vectors/{vector}`). */
    public suspend fun createNamedVector(name: String, vector: String, config: NamedVectorConfig, wait: Boolean)

    /** Remove a named vector from a collection (`DELETE /collections/{name}/vectors/{vector}`). */
    public suspend fun deleteNamedVector(name: String, vector: String, wait: Boolean)

    /** Delete named vectors from the selected points (`POST /collections/{name}/points/vectors/delete`). */
    public suspend fun deleteVectors(name: String, vectors: List<String>, selector: DeleteSelector, wait: Boolean)

    /** Fetch a single page of points (`POST /collections/{name}/points/scroll`). */
    public suspend fun scroll(name: String, request: ScrollRequest): ScrollPage

    /** Delete points by id or by filter (`POST /collections/{name}/points/delete`). */
    public suspend fun delete(name: String, selector: DeleteSelector, wait: Boolean)

    /** Whether a collection exists (`GET /collections/{name}/exists`). */
    public suspend fun collectionExists(name: String): Boolean

    /** Collection status and counts (`GET /collections/{name}`). */
    public suspend fun getCollection(name: String): CollectionInfo

    /**
     * Count points, optionally filtered (`POST /collections/{name}/points/count`).
     *
     * [routeAffinity] is Qdrant's `X-Qdrant-Route-Affinity` read hint, sent as a header rather than in
     * the body. The request models carry their own; count and retrieve have none, so it is a parameter.
     */
    public suspend fun count(name: String, filter: Filter?, exact: Boolean, routeAffinity: String? = null): Long

    /** Retrieve points by id (`POST /collections/{name}/points`). See [count] for [routeAffinity]. */
    public suspend fun retrieve(
        name: String,
        ids: List<PointId>,
        withPayload: WithPayload?,
        withVector: Boolean?,
        routeAffinity: String? = null,
    ): List<Record>

    /** As [retrieve], returning the vectors [withVectors] names. */
    public suspend fun retrieve(
        name: String,
        ids: List<PointId>,
        withPayload: WithPayload?,
        withVectors: WithVector,
        routeAffinity: String? = null,
    ): List<Record>

    // --- Aliases (M19) ---

    /** Apply alias changes atomically (`POST /collections/aliases`); [timeout] is in seconds. */
    public suspend fun updateAliases(operations: List<AliasOperation>, timeout: Int?)

    /** List every alias across all collections (`GET /aliases`). */
    public suspend fun listAliases(): List<AliasDescription>

    /** List the aliases pointing at one collection (`GET /collections/{name}/aliases`). */
    public suspend fun listCollectionAliases(name: String): List<AliasDescription>

    // --- Service & health (M19) ---

    /** Whether the node is healthy (`GET /healthz`); `false` on a non-2xx probe response. */
    public suspend fun healthz(): Boolean

    /** Whether the node is ready to serve (`GET /readyz`); `false` on a non-2xx probe response. */
    public suspend fun readyz(): Boolean

    /** Whether the node is alive (`GET /livez`); `false` on a non-2xx probe response. */
    public suspend fun livez(): Boolean

    /** List all collection names (`GET /collections`). */
    public suspend fun listCollections(): List<CollectionDescription>

    /**
     * The cluster-wide resource quota and the utilization it is measured against (`GET /quotas`).
     *
     * Qdrant 1.19 and later; REST only. The configuration is the same on every peer, and the
     * utilization is the answering node's, so a caller reading one node has read one node.
     */
    public suspend fun quotas(): QuotaStatus

    /** Replace the cluster-wide resource quota (`PUT /quotas`). Qdrant 1.19 and later; REST only. */
    public suspend fun updateQuotas(config: QuotaConfig, wait: Boolean = false): QuotaStatus

    /** Telemetry data as a raw JSON object (`GET /telemetry`). */
    public suspend fun telemetry(
        detailsLevel: Int? = null,
        perCollection: Boolean? = null,
        anonymize: Boolean? = null,
    ): JsonObject

    /** Prometheus metrics in text exposition format (`GET /metrics`). */
    public suspend fun metrics(perCollection: Boolean? = null, anonymize: Boolean? = null): String

    /** Title, version and commit of the server (`GET /`). */
    public suspend fun serverVersion(): ServerVersion

    /** Progress of a collection's optimizers (`GET /collections/{name}/optimizations`). */
    public suspend fun optimizations(
        name: String,
        include: Set<OptimizationDetail>,
        completedLimit: Int?,
    ): CollectionOptimizations

    /** Detected performance issues as raw JSON (`GET /issues`). */
    public suspend fun listIssues(): JsonElement

    /** Clear the collected issues (`DELETE /issues`). */
    public suspend fun clearIssues()

    // --- Analytics (M19) ---

    /** Facet a payload [key], counting distinct values (`POST /collections/{name}/facet`). */
    public suspend fun facet(name: String, key: String, filter: Filter?, limit: Int?, exact: Boolean): List<FacetHit>

    /** Distance matrix in pairs form (`POST /collections/{name}/points/search/matrix/pairs`). */
    public suspend fun searchMatrixPairs(name: String, request: SearchMatrixRequest): SearchMatrixPairs

    /** Distance matrix in offsets form (`POST /collections/{name}/points/search/matrix/offsets`). */
    public suspend fun searchMatrixOffsets(name: String, request: SearchMatrixRequest): SearchMatrixOffsets

    // --- Cluster & sharding (M32) ---

    /** How the collection's shards are distributed (`GET /collections/{name}/cluster`). */
    public suspend fun collectionClusterInfo(name: String): CollectionClusterInfo

    /** Apply a shard placement change (`POST /collections/{name}/cluster`); [timeout] is in seconds. */
    public suspend fun updateCollectionCluster(name: String, operation: ClusterOperation, timeout: Int?)

    /** Create a custom sharding key (`PUT /collections/{name}/shards`); [timeout] is in seconds. */
    public suspend fun createShardKey(name: String, request: CreateShardKeyRequest, timeout: Int?)

    /** A collection's shard keys (`GET /collections/{name}/shards`). */
    public suspend fun listShardKeys(name: String): List<ShardKey>

    /** The cluster as the answering peer sees it (`GET /cluster`). */
    public suspend fun clusterStatus(): ClusterStatus

    /** Telemetry of every peer (`GET /cluster/telemetry`); [timeout] is in seconds. */
    public suspend fun clusterTelemetry(detailsLevel: Int?, timeout: Int?): JsonObject

    /** Take a peer out of the cluster (`DELETE /cluster/peer/{peer_id}`); [timeout] is in seconds. */
    public suspend fun removePeer(peerId: Long, force: Boolean, timeout: Int?)

    /** Recover the answering peer's consensus state (`POST /cluster/recover`). */
    public suspend fun recoverRaftState()

    /** The shared indexing switch (`GET /cluster/settings/shared_indexing`). */
    public suspend fun sharedIndexing(): SharedIndexing

    /** Set the shared indexing switch (`PUT /cluster/settings/shared_indexing`). */
    public suspend fun setSharedIndexing(enabled: Boolean, wait: Boolean)

    /** Drop a custom sharding key and its shards (`POST /collections/{name}/shards/delete`). */
    public suspend fun deleteShardKey(name: String, shardKey: ShardKey, timeout: Int?)

    // --- Snapshots (M20) ---

    /** Create a collection snapshot (`POST /collections/{name}/snapshots`). */
    public suspend fun createSnapshot(name: String, wait: Boolean): SnapshotDescription

    /** List a collection's snapshots (`GET /collections/{name}/snapshots`). */
    public suspend fun listSnapshots(name: String): List<SnapshotDescription>

    /** Delete a collection snapshot (`DELETE /collections/{name}/snapshots/{snapshot}`). */
    public suspend fun deleteSnapshot(name: String, snapshotName: String, wait: Boolean)

    /** Recover a collection from a snapshot location (`PUT /collections/{name}/snapshots/recover`). */
    public suspend fun recoverSnapshot(
        name: String,
        location: String,
        priority: SnapshotPriority?,
        checksum: String?,
        wait: Boolean,
        apiKey: String? = null,
    )

    /** Stream a collection snapshot's bytes (`GET /collections/{name}/snapshots/{snapshot}`). */
    public fun downloadSnapshot(name: String, snapshotName: String): Flow<ByteArray>

    /** Upload a snapshot file and recover from it (`POST /collections/{name}/snapshots/upload`). */
    public suspend fun uploadSnapshot(
        name: String,
        data: Flow<ByteArray>,
        priority: SnapshotPriority?,
        checksum: String?,
        wait: Boolean,
    )

    // --- Shard-scope snapshots (M36) ---

    /** Create a snapshot of one shard (`POST /collections/{name}/shards/{shard}/snapshots`). */
    public suspend fun createShardSnapshot(name: String, shardId: Int, wait: Boolean): SnapshotDescription

    /** List one shard's snapshots (`GET /collections/{name}/shards/{shard}/snapshots`). */
    public suspend fun listShardSnapshots(name: String, shardId: Int): List<SnapshotDescription>

    /** Delete a shard snapshot (`DELETE /collections/{name}/shards/{shard}/snapshots/{snapshot}`). */
    public suspend fun deleteShardSnapshot(name: String, shardId: Int, snapshotName: String, wait: Boolean)

    /** Recover one shard from a snapshot location (`PUT /collections/{name}/shards/{shard}/snapshots/recover`). */
    public suspend fun recoverShardSnapshot(
        name: String,
        shardId: Int,
        location: String,
        priority: SnapshotPriority?,
        checksum: String?,
        wait: Boolean,
        apiKey: String? = null,
    )

    /** Stream a shard snapshot's bytes (`GET /collections/{name}/shards/{shard}/snapshots/{snapshot}`). */
    public fun downloadShardSnapshot(name: String, shardId: Int, snapshotName: String): Flow<ByteArray>

    /** Stream a shard's current state as a snapshot (`GET /collections/{name}/shards/{shard}/snapshot`). */
    public fun downloadShardSnapshot(name: String, shardId: Int): Flow<ByteArray>

    /** Upload a shard snapshot and recover from it (`POST /collections/{name}/shards/{shard}/snapshots/upload`). */
    public suspend fun uploadShardSnapshot(
        name: String,
        shardId: Int,
        data: Flow<ByteArray>,
        priority: SnapshotPriority?,
        checksum: String?,
        wait: Boolean,
    )

    /** Create a full-storage snapshot (`POST /snapshots`). */
    public suspend fun createStorageSnapshot(wait: Boolean): SnapshotDescription

    /** List full-storage snapshots (`GET /snapshots`). */
    public suspend fun listStorageSnapshots(): List<SnapshotDescription>

    /** Delete a full-storage snapshot (`DELETE /snapshots/{snapshot}`). */
    public suspend fun deleteStorageSnapshot(snapshotName: String, wait: Boolean)

    /** Stream a full-storage snapshot's bytes (`GET /snapshots/{snapshot}`). */
    public fun downloadStorageSnapshot(snapshotName: String): Flow<ByteArray>
}
