package dev.kdrant.inmemory

import dev.kdrant.KdrantException
import dev.kdrant.QdrantClient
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
import dev.kdrant.model.LookupLocation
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
import dev.kdrant.model.SearchError
import dev.kdrant.model.SearchErrorCode
import dev.kdrant.model.SearchGroupsRequest
import dev.kdrant.model.SearchMatrixOffsets
import dev.kdrant.model.SearchMatrixPair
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
import dev.kdrant.model.WithLookup
import dev.kdrant.model.WithPayload
import dev.kdrant.model.WithVector
import dev.kdrant.transport.QdrantTransport
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A client with no server behind it, for a test that needs a place to put points and nothing running to put
 * them in. Every call starts empty; keep the client to keep the points.
 *
 * ```kotlin
 * val qdrant = KdrantInMemory()
 * qdrant.createCollection("docs") { vector { size = 4; distance = Distance.COSINE } }
 * ```
 *
 * See [InMemoryQdrantTransport] for what it answers and what it refuses.
 */
public fun KdrantInMemory(): QdrantClient = QdrantClient(InMemoryQdrantTransport())

/**
 * A [QdrantTransport] that keeps its collections in memory.
 *
 * It is a test double and not a Qdrant. It is held to the client contract the REST and gRPC engines are held to,
 * and it does what that contract covers: collections and their named vectors, conditional and ordinary writes,
 * every filter condition, dense, sparse and multi-vector search, fusion of prefetches, groups, scrolls, facets,
 * the distance matrix and aliases.
 *
 * What it does not do throws [NotInMemoryException], naming what was asked for:
 *
 * - strict mode, `uint8` vectors, custom sharding and shard keys;
 * - a text index with options that change what a word is or how it scores, and the BM25 query over one;
 * - the queries that recommend, discover, explore a context, take feedback, sample, diversify or compute a formula;
 * - inference, a lookup of vectors in another collection, prefetches under a group, a search of the indexed points
 *   only, and rarity counted over a corpus of its own;
 * - snapshots, the cluster, and everything a server says about itself: its version, metrics, telemetry, issues,
 *   quotas and optimizations.
 *
 * Three differences are worth knowing, because a test that passes here can still be wrong about them.
 *
 * - Every search is exact. The settings of an index, a quantization or a memory tier are accepted and reported
 *   back, and change nothing, so the recall of a real collection is not something to measure here.
 * - A payload index is recorded and never read. An ordered scroll and a facet are refused without one, as they
 *   are by Qdrant, and a filter is answered as Qdrant answers it on a field with no index. An index drops the
 *   values that are not of its type, which a filter over mixed values can notice.
 * - A slice holds its own share of the points and not the share Qdrant would give it.
 *
 * Points are held in one place under one lock, so concurrent callers are safe and wait for each other. It is
 * made for the thousands of points a test writes.
 */
// One member for each operation of the seam, most of them one line.
@Suppress("LargeClass")
public class InMemoryQdrantTransport : QdrantTransport {

    private val lock = Mutex()
    private val collections = mutableMapOf<String, StoredCollection>()
    private val aliases = mutableMapOf<String, String>()

    /** Consistency, ordering and time limits have nothing to act on here. A shard key does, and is refused. */
    override fun withOptions(options: RequestOptions): QdrantTransport {
        if (options.shardKey != null) refuse("a shard key")
        return this
    }

    override fun close(): Unit = Unit

    private suspend fun <T> locked(block: () -> T): T = lock.withLock {
        try {
            block()
        } catch (e: NoSuchPoint) {
            throw KdrantException.InvalidRequest(e.message.orEmpty())
        }
    }

    private fun find(name: String): StoredCollection =
        collections[aliases[name] ?: name] ?: throw KdrantException.CollectionNotFound(name)

    private suspend fun <T> on(name: String, block: StoredCollection.() -> T): T = locked { find(name).block() }

    private fun refuse(feature: String): Nothing = throw NotInMemoryException(feature)

    // --- Collections ------------------------------------------------------------------------------

    override suspend fun createCollection(name: String, request: CreateCollectionRequest): Unit = locked {
        if (name in collections) throw KdrantException.AlreadyExists("Collection `$name` already exists!")
        if (name in aliases) throw KdrantException.InvalidRequest("`$name` is the name of an alias")
        collections[name] = StoredCollection(request)
    }

    override suspend fun updateCollection(name: String, request: UpdateCollectionRequest): Unit =
        on(name) { update(request) }

    override suspend fun deleteCollection(name: String): Unit = locked {
        collections -= name
        aliases.entries.removeAll { it.value == name }
    }

    override suspend fun collectionExists(name: String): Boolean = locked { (aliases[name] ?: name) in collections }

    override suspend fun getCollection(name: String): CollectionInfo = on(name) { describe() }

    override suspend fun listCollections(): List<CollectionDescription> =
        locked { collections.keys.sorted().map(::CollectionDescription) }

    override suspend fun createNamedVector(
        name: String,
        vector: String,
        config: NamedVectorConfig,
        wait: Boolean,
    ): Unit =
        on(name) { addVector(vector, config) }

    override suspend fun deleteNamedVector(name: String, vector: String, wait: Boolean): Unit =
        on(name) { removeVector(vector) }

    override suspend fun createPayloadIndex(
        name: String,
        field: String,
        schema: PayloadSchemaType,
        wait: Boolean,
    ): Unit =
        on(name) { addIndex(field, schema) }

    override suspend fun createPayloadIndex(
        name: String,
        field: String,
        params: PayloadIndexParams,
        wait: Boolean,
    ): Unit =
        on(name) { addIndex(field, params) }

    override suspend fun deletePayloadIndex(name: String, field: String, wait: Boolean): Unit =
        on(name) { removeIndex(field) }

    // --- Aliases ----------------------------------------------------------------------------------

    override suspend fun updateAliases(operations: List<AliasOperation>, timeout: Int?): Unit =
        locked { operations.forEach(::applyAlias) }

    private fun applyAlias(operation: AliasOperation) {
        when (operation) {
            is AliasOperation.Create -> {
                val (collection, alias) = operation.collectionName to operation.aliasName
                if (collection !in collections) throw KdrantException.CollectionNotFound(collection)
                if (alias in collections) throw KdrantException.AlreadyExists("`$alias` is the name of a collection")
                aliases[alias] = collection
            }
            is AliasOperation.Delete -> aliases -= operation.aliasName
            is AliasOperation.Rename -> {
                val target = aliases.remove(operation.oldAliasName)
                demand(target != null) { "Alias ${operation.oldAliasName} does not exist" }
                aliases[operation.newAliasName] = checkNotNull(target)
            }
        }
    }

    override suspend fun listAliases(): List<AliasDescription> =
        locked { aliases.map { (alias, collection) -> AliasDescription(alias, collection) } }

    override suspend fun listCollectionAliases(name: String): List<AliasDescription> =
        listAliases().filter { it.collectionName == name }

    // --- Writes -----------------------------------------------------------------------------------

    private suspend fun write(name: String, operation: PointsUpdateOperation) = on(name) { apply(operation) }

    override suspend fun upsert(name: String, points: List<PointStruct>, wait: Boolean): Unit =
        write(name, PointsUpdateOperation.Upsert(points))

    override suspend fun upsert(name: String, points: Flow<PointStruct>, wait: Boolean): Unit =
        upsertInBatches(name, points, condition = null)

    override suspend fun upsert(
        name: String,
        points: Flow<PointStruct>,
        wait: Boolean,
        condition: UpsertCondition,
    ): Unit = upsertInBatches(name, points, condition)

    /** Written as it arrives, the way the engines write it, so a flow that fails leaves what came before it. */
    private suspend fun upsertInBatches(name: String, points: Flow<PointStruct>, condition: UpsertCondition?) {
        val batch = mutableListOf<PointStruct>()
        var applied = 0
        suspend fun flush() {
            try {
                write(name, PointsUpdateOperation.Upsert(batch.toList(), condition))
            } catch (e: KdrantException) {
                throw if (applied == 0) e else KdrantException.PartiallyApplied(applied, e)
            }
            applied += batch.size
            batch.clear()
        }
        points.collect {
            batch += it
            if (batch.size == BATCH_SIZE) flush()
        }
        if (batch.isNotEmpty()) flush()
    }

    override suspend fun batchUpdate(name: String, operations: List<PointsUpdateOperation>, wait: Boolean): Unit =
        operations.asFlow().collect { write(name, it) }

    override suspend fun delete(name: String, selector: DeleteSelector, wait: Boolean): Unit =
        write(name, PointsUpdateOperation.Delete(selector))

    override suspend fun setPayload(
        name: String,
        payload: Payload,
        selector: DeleteSelector,
        key: String?,
        wait: Boolean,
    ): Unit = write(name, PointsUpdateOperation.SetPayload(payload, selector, key))

    override suspend fun overwritePayload(
        name: String,
        payload: Payload,
        selector: DeleteSelector,
        wait: Boolean,
    ): Unit = write(name, PointsUpdateOperation.OverwritePayload(payload, selector))

    override suspend fun deletePayload(
        name: String,
        keys: List<String>,
        selector: DeleteSelector,
        wait: Boolean,
    ): Unit = write(name, PointsUpdateOperation.DeletePayload(keys, selector))

    override suspend fun clearPayload(name: String, selector: DeleteSelector, wait: Boolean): Unit =
        write(name, PointsUpdateOperation.ClearPayload(selector))

    override suspend fun updateVectors(name: String, points: List<PointVectors>, wait: Boolean): Unit =
        write(name, PointsUpdateOperation.UpdateVectors(points))

    override suspend fun updateVectors(name: String, points: List<PointVectors>, wait: Boolean, onlyIf: Filter): Unit =
        write(name, PointsUpdateOperation.UpdateVectors(points, onlyIf))

    override suspend fun deleteVectors(
        name: String,
        vectors: List<String>,
        selector: DeleteSelector,
        wait: Boolean,
    ): Unit = write(name, PointsUpdateOperation.DeleteVectors(vectors, selector))

    // --- Reads ------------------------------------------------------------------------------------

    override suspend fun count(name: String, filter: Filter?, exact: Boolean, routeAffinity: String?): Long =
        on(name) { if (filter == null) size else matching(filter).size.toLong() }

    override suspend fun retrieve(
        name: String,
        ids: List<PointId>,
        withPayload: WithPayload?,
        withVector: Boolean?,
        routeAffinity: String?,
    ): List<Record> = retrieve(name, ids, withPayload, chosen(withVector, null), routeAffinity)

    override suspend fun retrieve(
        name: String,
        ids: List<PointId>,
        withPayload: WithPayload?,
        withVectors: WithVector,
        routeAffinity: String?,
    ): List<Record> = on(name) {
        ids.map { it.canonical() }.distinct().mapNotNull { this[it] }.map { record(it, withPayload, withVectors) }
    }

    override suspend fun scroll(name: String, request: ScrollRequest): ScrollPage = on(name) {
        if (request.shardKey != null) refuse("a shard key")
        // A scroll returns payloads unless it is told not to, and the other reads do not unless they are.
        val payload = request.withPayload ?: WithPayload.All
        val vectors = chosen(request.withVector, request.withVectors)
        val found = matching(request.filter)
        request.orderBy?.let { by ->
            if (request.offset != null) {
                throw KdrantException.InvalidRequest("Cannot use an `offset` when using `order_by`")
            }
            val rows = ordered(found, by.key, by.direction, by.startFrom).take(request.limit)
            return@on ScrollPage(rows.map { record(it.point, payload, vectors).copy(orderValue = it.order) })
        }
        val from = request.offset?.canonical()
        val left = if (from == null) found else found.dropWhile { ID_ORDER.compare(it.id, from) < 0 }
        ScrollPage(
            points = left.take(request.limit).map { record(it, payload, vectors) },
            nextPageOffset = left.getOrNull(request.limit)?.id,
        )
    }

    override suspend fun query(name: String, request: SearchRequest): List<ScoredPoint> = on(name) { answer(request) }

    override suspend fun queryBatch(name: String, requests: List<SearchRequest>): List<List<ScoredPoint>> =
        on(name) { requests.map { answer(it) } }

    override suspend fun queryBatchOutcomes(name: String, requests: List<SearchRequest>): List<SearchOutcome> =
        on(name) {
            requests.map { request ->
                try {
                    SearchOutcome.Hits(answer(request))
                } catch (e: NoSuchPoint) {
                    SearchOutcome.Failed(SearchError(SearchErrorCode.POINT_NOT_FOUND, e.message.orEmpty(), e.id))
                } catch (e: KdrantException) {
                    SearchOutcome.Failed(SearchError(SearchErrorCode.BAD_REQUEST, e.message.orEmpty()))
                }
            }
        }

    private fun StoredCollection.answer(request: SearchRequest): List<ScoredPoint> {
        refuseRouting(request.lookupFrom, request.shardKey)
        val offset = request.offset ?: 0
        val query = Query(
            prefetch = request.prefetch,
            query = request.query,
            using = request.using,
            filter = request.filter,
            limit = (offset.toLong() + (request.limit ?: DEFAULT_LIMIT)).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            threshold = request.scoreThreshold,
            params = request.params,
        )
        val vectors = chosen(request.withVector, request.withVectors)
        return search(query).drop(offset).map { hit ->
            scored(hit, request.withPayload, vectors).copy(
                orderValue = hit.order,
                prefetch = hit.prefetch.takeIf { request.withPrefetchScores == true },
            )
        }
    }

    override suspend fun queryGroups(name: String, request: SearchGroupsRequest): List<PointGroup> = on(name) {
        refuseRouting(request.lookupFrom, request.shardKey)
        if (!request.prefetch.isNullOrEmpty()) refuse("groups over prefetches")
        val hits = search(
            Query(
                prefetch = null,
                query = request.query,
                using = request.using,
                filter = request.filter,
                limit = Int.MAX_VALUE,
                threshold = request.scoreThreshold,
                params = request.params,
            ),
        )
        val path = parsePath(request.groupBy)
        val groups = linkedMapOf<Any, MutableList<Hit>>()
        for (hit in hits) {
            for (id in hit.point.payload.valuesAt(path).mapNotNull { it.scalar() }.distinct()) {
                if (id !is Boolean) groups.getOrPut(id) { mutableListOf() } += hit
            }
        }
        val vectors = chosen(request.withVector, request.withVectors)
        groups.entries.take(request.limit ?: DEFAULT_LIMIT).map { (id, found) ->
            PointGroup(
                id = if (id is Long) JsonPrimitive(id) else JsonPrimitive(id.toString()),
                hits = found.take(request.groupSize ?: DEFAULT_GROUP_SIZE)
                    .map { scored(it, request.withPayload, vectors) },
                lookup = request.withLookup?.let { lookUp(it, id) },
            )
        }
    }

    /** The point of the other collection whose id is the value the group shares. */
    private fun lookUp(lookup: WithLookup, group: Any): Record? {
        val id = when {
            group is Long && group >= 0 -> PointId.num(group)
            group is String -> PointId.uuid(group)
            else -> return null
        }
        val other = find(lookup.collection)
        val point = runCatching { other[id] }.getOrNull() ?: return null
        return other.record(point, lookup.withPayload ?: WithPayload.All, lookup.withVectors ?: WithVector.None)
    }

    override suspend fun facet(
        name: String,
        key: String,
        filter: Filter?,
        limit: Int?,
        exact: Boolean,
    ): List<FacetHit> =
        on(name) { facet(key, filter, limit ?: DEFAULT_LIMIT) }

    override suspend fun searchMatrixPairs(name: String, request: SearchMatrixRequest): SearchMatrixPairs {
        val rows = on(name) { neighbours(request) }
        return SearchMatrixPairs(
            rows.flatMap { (point, near) -> near.map { SearchMatrixPair(point, it.point.id, it.score) } },
        )
    }

    override suspend fun searchMatrixOffsets(name: String, request: SearchMatrixRequest): SearchMatrixOffsets {
        val rows = on(name) { neighbours(request) }
        val ids = rows.map { it.first }
        val cells = rows.flatMapIndexed { row, (_, near) -> near.map { Triple(row.toLong(), it.point.id, it.score) } }
        return SearchMatrixOffsets(
            offsetsRow = cells.map { it.first },
            offsetsCol = cells.map { ids.indexOf(it.second).toLong() },
            scores = cells.map { it.third },
            ids = ids,
        )
    }

    /** Qdrant samples at random. The first points are as good a sample for a test, and the same one each time. */
    private fun StoredCollection.neighbours(request: SearchMatrixRequest): List<Pair<PointId, List<Hit>>> {
        if (request.shardKey != null) refuse("a shard key")
        val name = request.using.orEmpty()
        val kind = kind(name)
        val sample = matching(request.filter).filter { name in it.vectors }.take(request.sample ?: DEFAULT_LIMIT)
        return sample.map { point ->
            val others = sample.filter { it !== point }
            point.id to
                score(name, kind, point.vectors.getValue(name), others).take(request.limit ?: DEFAULT_GROUP_SIZE)
        }
    }

    private fun refuseRouting(lookup: LookupLocation?, shardKey: ShardKey?) {
        if (lookup != null) refuse("a lookup in another collection")
        if (shardKey != null) refuse("a shard key")
    }

    private fun chosen(all: Boolean?, some: WithVector?): WithVector =
        some ?: if (all == true) WithVector.All else WithVector.None

    private fun StoredCollection.record(point: StoredPoint, payload: WithPayload?, vectors: WithVector) = Record(
        id = point.id,
        payload = point.payload.selected(payload ?: WithPayload.None),
        vector = point.selected(vectors),
    )

    private fun StoredCollection.scored(hit: Hit, payload: WithPayload?, vectors: WithVector) = ScoredPoint(
        id = hit.point.id,
        score = hit.score,
        version = hit.point.version,
        payload = hit.point.payload.selected(payload ?: WithPayload.None),
        vector = hit.point.selected(vectors),
    )

    // --- Health -----------------------------------------------------------------------------------

    override suspend fun healthz(): Boolean = true
    override suspend fun readyz(): Boolean = true
    override suspend fun livez(): Boolean = true

    // --- What there is no server for --------------------------------------------------------------

    override suspend fun serverVersion(): ServerVersion = refuse("a server version")
    override suspend fun quotas(): QuotaStatus = refuse("quotas")
    override suspend fun updateQuotas(config: QuotaConfig, wait: Boolean): QuotaStatus = refuse("quotas")
    override suspend fun telemetry(detailsLevel: Int?, perCollection: Boolean?, anonymize: Boolean?): JsonObject =
        refuse("telemetry")
    override suspend fun metrics(perCollection: Boolean?, anonymize: Boolean?): String = refuse("metrics")
    override suspend fun listIssues(): JsonElement = refuse("issues")
    override suspend fun clearIssues(): Unit = refuse("issues")
    override suspend fun optimizations(
        name: String,
        include: Set<OptimizationDetail>,
        completedLimit: Int?,
    ): CollectionOptimizations = refuse("optimizations")

    override suspend fun collectionClusterInfo(name: String): CollectionClusterInfo = refuse("a cluster")
    override suspend fun updateCollectionCluster(name: String, operation: ClusterOperation, timeout: Int?): Unit =
        refuse("a cluster")
    override suspend fun clusterStatus(): ClusterStatus = refuse("a cluster")
    override suspend fun clusterTelemetry(detailsLevel: Int?, timeout: Int?): JsonObject = refuse("a cluster")
    override suspend fun removePeer(peerId: Long, force: Boolean, timeout: Int?): Unit = refuse("a cluster")
    override suspend fun recoverRaftState(): Unit = refuse("a cluster")
    override suspend fun sharedIndexing(): SharedIndexing = refuse("shared indexing")
    override suspend fun setSharedIndexing(enabled: Boolean, wait: Boolean): Unit = refuse("shared indexing")
    override suspend fun createShardKey(name: String, request: CreateShardKeyRequest, timeout: Int?): Unit =
        refuse("a shard key")
    override suspend fun listShardKeys(name: String): List<ShardKey> = refuse("a shard key")
    override suspend fun deleteShardKey(name: String, shardKey: ShardKey, timeout: Int?): Unit = refuse("a shard key")

    override suspend fun createSnapshot(name: String, wait: Boolean): SnapshotDescription = refuse("a snapshot")
    override suspend fun listSnapshots(name: String): List<SnapshotDescription> = refuse("a snapshot")
    override suspend fun deleteSnapshot(name: String, snapshotName: String, wait: Boolean): Unit = refuse("a snapshot")
    override suspend fun recoverSnapshot(
        name: String,
        location: String,
        priority: SnapshotPriority?,
        checksum: String?,
        wait: Boolean,
        apiKey: String?,
    ): Unit = refuse("a snapshot")
    override fun downloadSnapshot(name: String, snapshotName: String): Flow<ByteArray> = refuse("a snapshot")
    override suspend fun uploadSnapshot(
        name: String,
        data: Flow<ByteArray>,
        priority: SnapshotPriority?,
        checksum: String?,
        wait: Boolean,
    ): Unit = refuse("a snapshot")

    override suspend fun createShardSnapshot(name: String, shardId: Int, wait: Boolean): SnapshotDescription =
        refuse("a snapshot")
    override suspend fun listShardSnapshots(name: String, shardId: Int): List<SnapshotDescription> =
        refuse("a snapshot")
    override suspend fun deleteShardSnapshot(name: String, shardId: Int, snapshotName: String, wait: Boolean): Unit =
        refuse("a snapshot")
    override suspend fun recoverShardSnapshot(
        name: String,
        shardId: Int,
        location: String,
        priority: SnapshotPriority?,
        checksum: String?,
        wait: Boolean,
        apiKey: String?,
    ): Unit = refuse("a snapshot")
    override fun downloadShardSnapshot(name: String, shardId: Int, snapshotName: String): Flow<ByteArray> =
        refuse("a snapshot")
    override fun downloadShardSnapshot(name: String, shardId: Int): Flow<ByteArray> = refuse("a snapshot")
    override suspend fun uploadShardSnapshot(
        name: String,
        shardId: Int,
        data: Flow<ByteArray>,
        priority: SnapshotPriority?,
        checksum: String?,
        wait: Boolean,
    ): Unit = refuse("a snapshot")

    override suspend fun createStorageSnapshot(wait: Boolean): SnapshotDescription = refuse("a snapshot")
    override suspend fun listStorageSnapshots(): List<SnapshotDescription> = refuse("a snapshot")
    override suspend fun deleteStorageSnapshot(snapshotName: String, wait: Boolean): Unit = refuse("a snapshot")
    override fun downloadStorageSnapshot(snapshotName: String): Flow<ByteArray> = refuse("a snapshot")
}

/** What the REST engine sends in one request, so a failure partway leaves the same points behind. */
private const val BATCH_SIZE = 256
private const val DEFAULT_GROUP_SIZE = 3
