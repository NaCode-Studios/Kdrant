@file:OptIn(InternalKdrantApi::class)

package dev.kdrant.transport.rest

import dev.kdrant.KdrantConfig
import dev.kdrant.KdrantException
import dev.kdrant.internal.DegradedState
import dev.kdrant.internal.InternalKdrantApi
import dev.kdrant.internal.KdrantJson
import dev.kdrant.internal.namesSomethingElseMissing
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
import dev.kdrant.transport.QdrantTransport
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpRequestRetry
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.logging.Logging
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.forms.ChannelProvider
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.URLProtocol
import io.ktor.http.content.TextContent
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import io.ktor.utils.io.readBuffer
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import kotlinx.io.readByteArray
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * REST/Ktor engine: the default Kdrant transport.
 *
 * Owns a Ktor [HttpClient] preconfigured with the base URL, credentials, JSON content negotiation,
 * and a request timeout. Translates HTTP and transport failures into a [KdrantException] and always
 * re-throws [CancellationException]. The engine is chosen per target by [platformHttpClient]; every
 * line below this one is the same on all of them.
 *
 * @param engine optional engine override, used by tests to plug in a `MockEngine`; production
 *   code leaves it null and gets the target's engine.
 * @param upsertBatchSize maximum points per upsert request; larger batches are split to stay
 *   under Qdrant's 32 MiB REST payload cap.
 * @param maxConnectionsPerRoute connection-pool size per host on the JVM engine; `null` keeps the
 *   engine default. Ignored when [engine] is supplied, since the pool belongs to the engine, and on
 *   the native engines, which do not expose one.
 * @param keepAliveTime how long the JVM engine keeps an idle pooled connection; `null` keeps the
 *   engine default.
 * @param requestId called to produce the `X-Request-Id` value of each request; `null` sends no header.
 */
// One class on purpose: it is the whole wire mapping for one protocol, and every method is the same
// three lines around a different endpoint. Splitting it by topic would hide that uniformity behind an
// index of files without removing a line.
@Suppress("LargeClass", "LongParameterList", "TooManyFunctions")
internal class RestQdrantTransport(
    private val config: KdrantConfig,
    engine: HttpClientEngine? = null,
    private val upsertBatchSize: Int = 1000,
    private val maxUpsertBytes: Int = DEFAULT_MAX_UPSERT_BYTES,
    private val logLevel: LogLevel? = null,
    private val logger: Logger? = null,
    private val maxConnectionsPerRoute: Int? = null,
    private val keepAliveTime: Duration? = null,
    private val requestId: (() -> String)? = null,
    private val configureClient: (HttpClientConfig<*>.() -> Unit)? = null,
    private val options: RequestOptions = RequestOptions(),
    /** The client of the transport this one is a view of, which is also the one that closes it. */
    private val sharedClient: HttpClient? = null,
) : QdrantTransport {

    init {
        require(upsertBatchSize > 0) { "upsertBatchSize must be > 0, was $upsertBatchSize" }
        require(maxUpsertBytes > 0) { "maxUpsertBytes must be > 0, was $maxUpsertBytes" }
        maxConnectionsPerRoute?.let {
            require(it > 0) { "maxConnectionsPerRoute must be > 0, was $it" }
        }
        keepAliveTime?.let { require(it.isPositive()) { "keepAliveTime must be positive, was $it" } }
    }

    private val client: HttpClient = when {
        sharedClient != null -> sharedClient
        engine != null -> HttpClient(engine) { applyCommonConfig() }
        else -> platformHttpClient(maxConnectionsPerRoute, keepAliveTime, config.trustAnchors) { applyCommonConfig() }
    }

    private val http = HttpCalls(client, options.timeout, config.socketTimeout)

    override fun withOptions(options: RequestOptions): QdrantTransport = RestQdrantTransport(
        config = config,
        upsertBatchSize = upsertBatchSize,
        maxUpsertBytes = maxUpsertBytes,
        options = options,
        sharedClient = client,
    )

    private fun HttpClientConfig<*>.applyCommonConfig() {
        expectSuccess = false
        install(ContentNegotiation) { json(KdrantJson) }
        install(HttpTimeout) {
            requestTimeoutMillis = config.requestTimeout.inWholeMilliseconds
            config.connectTimeout?.let { connectTimeoutMillis = it.inWholeMilliseconds }
            config.socketTimeout?.let { socketTimeoutMillis = it.inWholeMilliseconds }
        }
        install(HttpRequestRetry) {
            maxRetries = config.maxRetries
            // Retry only transient server states and I/O errors — never a 4xx (except 429) or a timeout.
            retryIf { _, response -> response.status.value in RETRYABLE_STATUS_CODES }
            retryOnExceptionIf { _, cause -> cause is IOException && cause !is HttpRequestTimeoutException }
            exponentialDelay(
                base = 2.0,
                baseDelayMs = config.retryBaseDelay.inWholeMilliseconds,
                maxDelayMs = config.retryMaxDelay.inWholeMilliseconds,
                randomizationMs = config.retryBaseDelay.inWholeMilliseconds,
                respectRetryAfterHeader = true,
            )
        }
        defaultRequest {
            url {
                protocol = if (config.useTls) URLProtocol.HTTPS else URLProtocol.HTTP
                host = config.host
                port = config.port
            }
            config.apiKey?.let { headers.append(API_KEY_HEADER, it) }
            // Qdrant accepts a JWT under either header; Authorization is the one every proxy,
            // gateway and log scrubber in front of it already knows to treat as a secret.
            config.bearerToken?.let { headers.append(HttpHeaders.Authorization, "Bearer $it") }
            // Evaluated per request, so a caller can hand back the id its own tracing context carries.
            requestId?.let { headers.append(REQUEST_ID_HEADER, it()) }
            contentType(ContentType.Application.Json)
        }
        logLevel?.let { level ->
            // Capture the constructor param here: inside install(Logging) { } an unqualified `logger`
            // would resolve to the plugin config's own non-null logger, not ours.
            val configuredLogger = logger
            install(Logging) {
                this.level = level
                // Never let a credential reach the logs, even at HEADERS/ALL level. A snapshot recovery
                // carries one in its body.
                val destination = configuredLogger ?: this.logger
                this.logger = object : Logger {
                    override fun log(message: String) = destination.log(BODY_API_KEY.replace(message, "$1\"***\""))
                }
                sanitizeHeader { header ->
                    header.equals(API_KEY_HEADER, ignoreCase = true) ||
                        header.equals(HttpHeaders.Authorization, ignoreCase = true)
                }
            }
        }
        // Applied last so callers can install plugins (metrics, tracing), tune the CIO engine, or
        // override any default set above.
        configureClient?.invoke(this)
    }

    override suspend fun createCollection(name: String, request: CreateCollectionRequest) {
        execute(name) {
            http.put("/collections/${encode(name)}") { timeLimit(); setBody(request) }
        }
    }

    override suspend fun deleteCollection(name: String) {
        execute(name) {
            http.delete("/collections/${encode(name)}") { timeLimit() }
        }
    }

    override suspend fun updateCollection(name: String, request: UpdateCollectionRequest) {
        execute(name) {
            http.patch("/collections/${encode(name)}") { timeLimit(); setBody(request) }
        }
    }

    override suspend fun upsert(name: String, points: List<PointStruct>, wait: Boolean) {
        if (points.isEmpty()) return
        upsertStreaming(name, points.asFlow(), wait, condition = null)
    }

    override suspend fun upsert(name: String, points: Flow<PointStruct>, wait: Boolean) {
        upsertStreaming(name, points, wait, condition = null)
    }

    override suspend fun upsert(name: String, points: Flow<PointStruct>, wait: Boolean, condition: UpsertCondition) {
        upsertStreaming(name, points, wait, condition)
    }

    /**
     * Buffers points into batches bounded by BOTH the point count ([upsertBatchSize]) and the serialized
     * size ([maxUpsertBytes], so Qdrant's ~32 MiB REST cap is respected even for high-dimensional vectors),
     * then PUTs each batch. Each point is serialized exactly once and the batch body is the concatenation
     * of those fragments (no re-serialization). The size bound uses the JSON character length, a close
     * proxy for UTF-8 bytes on numeric-vector-dominated payloads.
     */
    private suspend fun upsertStreaming(
        name: String,
        points: Flow<PointStruct>,
        wait: Boolean,
        condition: UpsertCondition?,
    ) {
        val suffix = upsertSuffix(condition, shardKeyField())
        val batch = ArrayList<String>()
        var bytes = 0
        // What the server acknowledged, and what it was given. A caller who is only told that the call
        // failed cannot tell "nothing was written" from "the first four hundred thousand were", and the
        // two call for opposite recoveries.
        var applied = 0
        points.collect { point ->
            val json = KdrantJson.encodeToString(PointStruct.serializer(), point)
            // A single point over the cap can't be split; flush what we have, then send it alone.
            if (batch.isNotEmpty() && (batch.size >= upsertBatchSize || bytes + json.length > maxUpsertBytes)) {
                flushUpsert(name, batch, suffix, wait, applied)
                applied += batch.size
                batch.clear()
                bytes = 0
            }
            batch.add(json)
            bytes += json.length
        }
        if (batch.isNotEmpty()) flushUpsert(name, batch, suffix, wait, applied)
    }

    /**
     * Sends one upsert batch of pre-serialized point fragments (`PUT /collections/{name}/points`).
     *
     * A failure after an earlier batch landed is reported as [KdrantException.PartiallyApplied] naming
     * how many points were written, rather than as the underlying failure alone. [alreadyApplied] is
     * the count the server acknowledged before this batch; the first batch of a call has nothing behind
     * it and its failure is reported unchanged, because nothing was partially applied.
     */
    private suspend fun flushUpsert(
        name: String,
        pointsJson: List<String>,
        suffix: String,
        wait: Boolean,
        alreadyApplied: Int,
    ) {
        val body = pointsJson.joinToString(separator = ",", prefix = """{"points":[""", postfix = "]$suffix}")
        try {
            write(name, wait) {
                http.put("/collections/${encode(name)}/points") {
                    writeOptions(wait)
                    setBody(TextContent(body, ContentType.Application.Json))
                }
            }
        } catch (e: KdrantException) {
            if (alreadyApplied == 0) throw e
            throw KdrantException.PartiallyApplied(alreadyApplied, e)
        }
    }

    override suspend fun query(name: String, request: SearchRequest): List<ScoredPoint> {
        val response = execute(name) {
            http.post("/collections/${encode(name)}/points/query") {
                routeAffinity(request.routeAffinity)
                readOptions()
                setRequest(request, wireExtras(request.withVectors, shardKeyField(request.shardKey)))
            }
        }
        return decodeBody(response) { it.body<QueryResponse>().result.points }
    }

    override suspend fun queryBatch(name: String, requests: List<SearchRequest>): List<List<ScoredPoint>> =
        sendBatch(name, requests, onError = null).map { it.points }

    override suspend fun queryBatchOutcomes(name: String, requests: List<SearchRequest>): List<SearchOutcome> =
        sendBatch(name, requests, onError = "fail_query").map { result ->
            result.error?.let(SearchOutcome::Failed) ?: SearchOutcome.Hits(result.points)
        }

    private suspend fun sendBatch(name: String, requests: List<SearchRequest>, onError: String?): List<QueryResult> {
        // A batch is one HTTP request, so it carries one affinity token. Two searches asking to be
        // pinned to different replicas cannot both be honoured here, and silently dropping one is the
        // way a caller ends up debugging a stale read that has nothing to do with their code.
        val tokens = requests.mapNotNull { it.routeAffinity }.distinct()
        require(tokens.size <= 1) {
            "a batch is one request and carries one routeAffinity, but its searches asked for $tokens. " +
                "Send them as separate searches, or give them the same token."
        }
        val extras = requests.map { wireExtras(it.withVectors, shardKeyField(it.shardKey)) }
        val response = execute(name) {
            http.post("/collections/${encode(name)}/points/query/batch") {
                routeAffinity(tokens.firstOrNull())
                readOptions()
                if (extras.all { it.isEmpty() }) {
                    setBody(BatchQueryRequest(requests, onError))
                } else {
                    val searches = requests.zip(extras) { request, extra -> jsonWith(request, extra) }
                    setBody(
                        buildJsonObject {
                            put("searches", JsonArray(searches))
                            onError?.let { put("on_error", it) }
                        },
                    )
                }
            }
        }
        return decodeBody(response) { it.body<BatchQueryResponse>().result }
    }

    override suspend fun queryGroups(name: String, request: SearchGroupsRequest): List<PointGroup> {
        val response = execute(name) {
            http.post("/collections/${encode(name)}/points/query/groups") {
                routeAffinity(request.routeAffinity)
                readOptions()
                setRequest(request, wireExtras(request.withVectors, shardKeyField(request.shardKey)))
            }
        }
        return decodeBody(response) { it.body<GroupsResponse>().result.groups }
    }

    override suspend fun createPayloadIndex(name: String, field: String, schema: PayloadSchemaType, wait: Boolean) {
        write(name, wait) {
            http.put("/collections/${encode(name)}/index") {
                writeOptions(wait)
                setBody(CreateFieldIndexRequest(field, schema))
            }
        }
    }

    override suspend fun createPayloadIndex(name: String, field: String, params: PayloadIndexParams, wait: Boolean) {
        write(name, wait) {
            http.put("/collections/${encode(name)}/index") {
                writeOptions(wait)
                setBody(CreateFieldIndexParamsRequest(field, params))
            }
        }
    }

    override suspend fun deletePayloadIndex(name: String, field: String, wait: Boolean) {
        write(name, wait) {
            http.delete("/collections/${encode(name)}/index/${encode(field)}") { writeOptions(wait) }
        }
    }

    override suspend fun setPayload(
        name: String,
        payload: Payload,
        selector: DeleteSelector,
        key: String?,
        wait: Boolean,
    ) {
        val body = buildJsonObject {
            put("payload", payload)
            putSelector(selector)
            key?.let { put("key", JsonPrimitive(it)) }
            putShardKey()
        }
        write(name, wait) {
            http.post("/collections/${encode(name)}/points/payload") { writeOptions(wait); setBody(body) }
        }
    }

    override suspend fun overwritePayload(
        name: String,
        payload: Payload,
        selector: DeleteSelector,
        wait: Boolean,
    ) {
        val body = buildJsonObject {
            put("payload", payload)
            putSelector(selector)
            putShardKey()
        }
        write(name, wait) {
            http.put("/collections/${encode(name)}/points/payload") { writeOptions(wait); setBody(body) }
        }
    }

    override suspend fun deletePayload(name: String, keys: List<String>, selector: DeleteSelector, wait: Boolean) {
        val body = buildJsonObject {
            put("keys", JsonArray(keys.map { JsonPrimitive(it) }))
            putSelector(selector)
            putShardKey()
        }
        write(name, wait) {
            http.post("/collections/${encode(name)}/points/payload/delete") { writeOptions(wait); setBody(body) }
        }
    }

    override suspend fun clearPayload(name: String, selector: DeleteSelector, wait: Boolean) {
        val body = buildJsonObject {
            putSelector(selector)
            putShardKey()
        }
        write(name, wait) {
            http.post("/collections/${encode(name)}/points/payload/clear") { writeOptions(wait); setBody(body) }
        }
    }

    override suspend fun updateVectors(name: String, points: List<PointVectors>, wait: Boolean) {
        writeVectors(name, points, wait, onlyIf = null)
    }

    override suspend fun updateVectors(name: String, points: List<PointVectors>, wait: Boolean, onlyIf: Filter) {
        writeVectors(name, points, wait, onlyIf)
    }

    private suspend fun writeVectors(name: String, points: List<PointVectors>, wait: Boolean, onlyIf: Filter?) {
        write(name, wait) {
            http.put("/collections/${encode(name)}/points/vectors") {
                writeOptions(wait)
                setBody(UpdateVectorsRequest(points, shardKeyField(), onlyIf))
            }
        }
    }

    override suspend fun createNamedVector(name: String, vector: String, config: NamedVectorConfig, wait: Boolean) {
        write(name, wait) {
            http.put("/collections/${encode(name)}/vectors/${encode(vector)}") {
                writeOptions(wait)
                setBody(config)
            }
        }
    }

    override suspend fun deleteNamedVector(name: String, vector: String, wait: Boolean) {
        write(name, wait) {
            http.delete("/collections/${encode(name)}/vectors/${encode(vector)}") { writeOptions(wait) }
        }
    }

    override suspend fun deleteVectors(name: String, vectors: List<String>, selector: DeleteSelector, wait: Boolean) {
        val body = buildJsonObject {
            put("vector", JsonArray(vectors.map { JsonPrimitive(it) }))
            putSelector(selector)
            putShardKey()
        }
        write(name, wait) {
            http.post("/collections/${encode(name)}/points/vectors/delete") { writeOptions(wait); setBody(body) }
        }
    }

    override suspend fun batchUpdate(name: String, operations: List<PointsUpdateOperation>, wait: Boolean) {
        if (operations.isEmpty()) return
        val body =
            buildJsonObject { put("operations", JsonArray(operations.map { operationJson(it, shardKeyField()) })) }
        write(name, wait) {
            http.post("/collections/${encode(name)}/points/batch") { writeOptions(wait); setBody(body) }
        }
    }

    // --- Cluster & sharding (M32) ---

    override suspend fun collectionClusterInfo(name: String): CollectionClusterInfo {
        val response = execute(name) { http.get("/collections/${encode(name)}/cluster") }
        return decodeBody(response) { it.body<CollectionClusterResponse>().result }
    }

    override suspend fun updateCollectionCluster(name: String, operation: ClusterOperation, timeout: Int?) {
        execute(name) {
            http.post("/collections/${encode(name)}/cluster") {
                timeLimit(timeout ?: options.timeoutSeconds)
                setBody(KdrantJson.encodeToJsonElement(ClusterOperation.serializer(), operation))
            }
        }
    }

    override suspend fun createShardKey(name: String, request: CreateShardKeyRequest, timeout: Int?) {
        execute(name) {
            http.put("/collections/${encode(name)}/shards") {
                timeLimit(timeout ?: options.timeoutSeconds)
                setBody(request)
            }
        }
    }

    override suspend fun listShardKeys(name: String): List<ShardKey> {
        val response = execute(name) { http.get("/collections/${encode(name)}/shards") }
        return decodeBody(response) { body -> body.body<ShardKeysResponse>().result.shardKeys.orEmpty().map { it.key } }
    }

    override suspend fun clusterStatus(): ClusterStatus {
        val response = execute { http.get("/cluster") }
        return decodeBody(response) { it.body<ClusterStatusResponse>().result }
    }

    override suspend fun clusterTelemetry(detailsLevel: Int?, timeout: Int?): JsonObject {
        val response = execute {
            http.get("/cluster/telemetry") {
                parameter("details_level", detailsLevel)
                timeLimit(timeout ?: options.timeoutSeconds)
            }
        }
        return decodeBody(response) { it.body<JsonObject>()["result"]?.jsonObject ?: JsonObject(emptyMap()) }
    }

    override suspend fun removePeer(peerId: Long, force: Boolean, timeout: Int?) {
        execute {
            http.delete("/cluster/peer/$peerId") {
                parameter("force", force)
                timeLimit(timeout ?: options.timeoutSeconds)
            }
        }
    }

    override suspend fun recoverRaftState() {
        execute { http.post("/cluster/recover") }
    }

    override suspend fun sharedIndexing(): SharedIndexing {
        val response = execute { http.get("/cluster/settings/shared_indexing") }
        return decodeBody(response) { it.body<SharedIndexingResponse>().result }
    }

    override suspend fun setSharedIndexing(enabled: Boolean, wait: Boolean) {
        execute {
            http.put("/cluster/settings/shared_indexing") {
                parameter("wait", wait)
                setBody(buildJsonObject { put("enabled", enabled) })
            }
        }
    }

    override suspend fun deleteShardKey(name: String, shardKey: ShardKey, timeout: Int?) {
        val body = buildJsonObject {
            put("shard_key", KdrantJson.encodeToJsonElement(ShardKey.serializer(), shardKey))
        }
        execute(name) {
            http.post("/collections/${encode(name)}/shards/delete") {
                timeLimit(timeout ?: options.timeoutSeconds)
                setBody(body)
            }
        }
    }

    override suspend fun scroll(name: String, request: ScrollRequest): ScrollPage {
        val response = execute(name) {
            http.post("/collections/${encode(name)}/points/scroll") {
                routeAffinity(request.routeAffinity)
                readOptions()
                setRequest(request, wireExtras(request.withVectors, shardKeyField(request.shardKey)))
            }
        }
        return decodeBody(response) { it.body<ScrollResponse>().result }
    }

    override suspend fun delete(name: String, selector: DeleteSelector, wait: Boolean) {
        val body = buildJsonObject {
            putSelector(selector)
            putShardKey()
        }
        write(name, wait) {
            http.post("/collections/${encode(name)}/points/delete") { writeOptions(wait); setBody(body) }
        }
    }

    override suspend fun collectionExists(name: String): Boolean =
        try {
            val response = execute(name) { http.get("/collections/${encode(name)}/exists") }
            decodeBody(response) { it.body<ExistsResponse>().result.exists }
        } catch (e: KdrantException.CollectionNotFound) {
            // The exists endpoint returns 200 {"exists":false} for a missing collection; a 404 here
            // (e.g. an older server without the endpoint) still means "not present" per the contract.
            false
        }

    override suspend fun getCollection(name: String): CollectionInfo {
        val response = execute(name) { http.get("/collections/${encode(name)}") }
        return decodeBody(response) { it.body<CollectionInfoResponse>().result }
    }

    override suspend fun count(name: String, filter: Filter?, exact: Boolean, routeAffinity: String?): Long {
        val response = execute(name) {
            http.post("/collections/${encode(name)}/points/count") {
                routeAffinity(routeAffinity)
                readOptions()
                setBody(CountRequest(filter, exact, shardKeyField()))
            }
        }
        return decodeBody(response) { it.body<CountResponse>().result.count }
    }

    override suspend fun retrieve(
        name: String,
        ids: List<PointId>,
        withPayload: WithPayload?,
        withVector: Boolean?,
        routeAffinity: String?,
    ): List<Record> {
        val vectors = withVector?.let { if (it) WithVector.All else WithVector.None }
        return fetch(name, PointRequest(ids, withPayload, vectors, shardKeyField()), routeAffinity)
    }

    override suspend fun retrieve(
        name: String,
        ids: List<PointId>,
        withPayload: WithPayload?,
        withVectors: WithVector,
        routeAffinity: String?,
    ): List<Record> = fetch(name, PointRequest(ids, withPayload, withVectors, shardKeyField()), routeAffinity)

    private suspend fun fetch(name: String, request: PointRequest, routeAffinity: String?): List<Record> {
        val response = execute(name) {
            http.post("/collections/${encode(name)}/points") {
                routeAffinity(routeAffinity)
                readOptions()
                setBody(request)
            }
        }
        return decodeBody(response) { it.body<RetrieveResponse>().result }
    }

    override suspend fun updateAliases(operations: List<AliasOperation>, timeout: Int?) {
        execute {
            http.post("/collections/aliases") {
                timeLimit(timeout ?: options.timeoutSeconds)
                setBody(ChangeAliasesRequest(operations))
            }
        }
    }

    override suspend fun listAliases(): List<AliasDescription> {
        val response = execute { http.get("/aliases") }
        return decodeBody(response) { it.body<AliasesResponse>().result.aliases }
    }

    override suspend fun listCollectionAliases(name: String): List<AliasDescription> {
        val response = execute(name) { http.get("/collections/${encode(name)}/aliases") }
        return decodeBody(response) { it.body<AliasesResponse>().result.aliases }
    }

    override suspend fun healthz(): Boolean = probe("/healthz")

    override suspend fun readyz(): Boolean = probe("/readyz")

    override suspend fun livez(): Boolean = probe("/livez")

    override suspend fun listCollections(): List<CollectionDescription> {
        val response = execute { http.get("/collections") }
        return decodeBody(response) { it.body<CollectionsListResponse>().result.collections }
    }

    override suspend fun quotas(): QuotaStatus {
        val response = execute { http.get("/quotas") }
        return decodeBody(response) { it.body<QuotaStatusResponse>().result }
    }

    override suspend fun updateQuotas(config: QuotaConfig, wait: Boolean): QuotaStatus {
        val response = execute {
            http.put("/quotas") {
                parameter("wait", wait)
                setBody(config)
            }
        }
        return decodeBody(response) { it.body<QuotaStatusResponse>().result }
    }

    override suspend fun telemetry(detailsLevel: Int?, perCollection: Boolean?, anonymize: Boolean?): JsonObject {
        val response = execute {
            http.get("/telemetry") {
                parameter("details_level", detailsLevel)
                parameter("per_collection", perCollection)
                parameter("anonymize", anonymize)
                timeLimit()
            }
        }
        return decodeBody(response) { it.body<JsonObject>()["result"]?.jsonObject ?: JsonObject(emptyMap()) }
    }

    override suspend fun metrics(perCollection: Boolean?, anonymize: Boolean?): String {
        val response = execute {
            http.get("/metrics") {
                parameter("per_collection", perCollection)
                parameter("anonymize", anonymize)
                timeLimit()
            }
        }
        return decodeBody(response) { it.bodyAsText() }
    }

    override suspend fun serverVersion(): ServerVersion {
        val response = execute { http.get("/") }
        return decodeBody(response) { it.body<ServerVersion>() }
    }

    override suspend fun optimizations(
        name: String,
        include: Set<OptimizationDetail>,
        completedLimit: Int?,
    ): CollectionOptimizations {
        val response = execute(name) {
            http.get("/collections/${encode(name)}/optimizations") {
                if (include.isNotEmpty()) parameter("with", include.joinToString(",") { it.name.lowercase() })
                parameter("completed_limit", completedLimit)
            }
        }
        return decodeBody(response) { it.body<OptimizationsResponse>().result }
    }

    override suspend fun listIssues(): JsonElement {
        val response = execute { http.get("/issues") }
        return decodeBody(response) { it.body<JsonObject>()["result"] ?: JsonNull }
    }

    override suspend fun clearIssues() {
        execute { http.delete("/issues") }
    }

    override suspend fun facet(
        name: String,
        key: String,
        filter: Filter?,
        limit: Int?,
        exact: Boolean,
    ): List<FacetHit> {
        val response = execute(name) {
            http.post("/collections/${encode(name)}/facet") {
                readOptions()
                setBody(
                    FacetRequest(
                        key = key,
                        limit = limit,
                        filter = filter,
                        exact = exact.takeIf { it },
                        shardKey = shardKeyField(),
                    ),
                )
            }
        }
        return decodeBody(response) { it.body<FacetResponse>().result.hits }
    }

    override suspend fun searchMatrixPairs(name: String, request: SearchMatrixRequest): SearchMatrixPairs {
        val response = execute(name) {
            http.post("/collections/${encode(name)}/points/search/matrix/pairs") {
                readOptions()
                setRequest(request, wireExtras(null, shardKeyField(request.shardKey)))
            }
        }
        return decodeBody(response) { it.body<MatrixPairsResponse>().result }
    }

    override suspend fun searchMatrixOffsets(name: String, request: SearchMatrixRequest): SearchMatrixOffsets {
        val response = execute(name) {
            http.post("/collections/${encode(name)}/points/search/matrix/offsets") {
                readOptions()
                setRequest(request, wireExtras(null, shardKeyField(request.shardKey)))
            }
        }
        return decodeBody(response) { it.body<MatrixOffsetsResponse>().result }
    }

    override suspend fun createSnapshot(name: String, wait: Boolean): SnapshotDescription {
        val response = execute(name) {
            http.post("/collections/${encode(name)}/snapshots") { parameter("wait", wait) }
        }
        return decodeBody(response) { it.body<SnapshotResponse>().result ?: SnapshotDescription.PENDING }
    }

    override suspend fun listSnapshots(name: String): List<SnapshotDescription> {
        val response = execute(name) { http.get("/collections/${encode(name)}/snapshots") }
        return decodeBody(response) { it.body<SnapshotListResponse>().result }
    }

    override suspend fun deleteSnapshot(name: String, snapshotName: String, wait: Boolean) {
        execute(name) {
            http.delete("/collections/${encode(name)}/snapshots/${encode(snapshotName)}") { parameter("wait", wait) }
        }
    }

    override suspend fun recoverSnapshot(
        name: String,
        location: String,
        priority: SnapshotPriority?,
        checksum: String?,
        wait: Boolean,
        apiKey: String?,
    ) {
        execute(name) {
            http.put("/collections/${encode(name)}/snapshots/recover") {
                parameter("wait", wait)
                setBody(SnapshotRecoverRequest(location, priority, checksum, apiKey))
            }
        }
    }

    override fun downloadSnapshot(name: String, snapshotName: String): Flow<ByteArray> =
        downloadStream("/collections/${encode(name)}/snapshots/${encode(snapshotName)}", name)

    override suspend fun uploadSnapshot(
        name: String,
        data: Flow<ByteArray>,
        priority: SnapshotPriority?,
        checksum: String?,
        wait: Boolean,
    ) {
        coroutineScope {
            // Bridge the caller's Flow into a ByteReadChannel that Ktor streams as the multipart file part.
            val snapshotChannel = writer { data.collect { channel.writeFully(it) } }.channel
            val parts = formData {
                append(
                    key = "snapshot",
                    value = ChannelProvider { snapshotChannel },
                    headers = Headers.build {
                        append(HttpHeaders.ContentDisposition, "filename=\"snapshot.snapshot\"")
                        append(HttpHeaders.ContentType, ContentType.Application.OctetStream.toString())
                    },
                )
            }
            execute(name) {
                http.post("/collections/${encode(name)}/snapshots/upload") {
                    parameter("wait", wait)
                    priority?.let { parameter("priority", it.toWireName()) }
                    checksum?.let { parameter("checksum", it) }
                    setBody(MultiPartFormDataContent(parts))
                }
            }
        }
    }

    // --- Shard-scope snapshots (M36) ---

    override suspend fun createShardSnapshot(name: String, shardId: Int, wait: Boolean): SnapshotDescription {
        val response = execute(name) {
            http.post("${shardSnapshots(name, shardId)}") { parameter("wait", wait) }
        }
        return decodeBody(response) { it.body<SnapshotResponse>().result ?: SnapshotDescription.PENDING }
    }

    override suspend fun listShardSnapshots(name: String, shardId: Int): List<SnapshotDescription> {
        val response = execute(name) { http.get("${shardSnapshots(name, shardId)}") }
        return decodeBody(response) { it.body<SnapshotListResponse>().result }
    }

    override suspend fun deleteShardSnapshot(name: String, shardId: Int, snapshotName: String, wait: Boolean) {
        execute(name) {
            http.delete("${shardSnapshots(name, shardId)}/${encode(snapshotName)}") { parameter("wait", wait) }
        }
    }

    override suspend fun recoverShardSnapshot(
        name: String,
        shardId: Int,
        location: String,
        priority: SnapshotPriority?,
        checksum: String?,
        wait: Boolean,
        apiKey: String?,
    ) {
        execute(name) {
            http.put("${shardSnapshots(name, shardId)}/recover") {
                parameter("wait", wait)
                setBody(SnapshotRecoverRequest(location, priority, checksum, apiKey))
            }
        }
    }

    override fun downloadShardSnapshot(name: String, shardId: Int, snapshotName: String): Flow<ByteArray> =
        downloadStream("${shardSnapshots(name, shardId)}/${encode(snapshotName)}", name)

    override fun downloadShardSnapshot(name: String, shardId: Int): Flow<ByteArray> =
        downloadStream("/collections/${encode(name)}/shards/$shardId/snapshot", name)

    override suspend fun uploadShardSnapshot(
        name: String,
        shardId: Int,
        data: Flow<ByteArray>,
        priority: SnapshotPriority?,
        checksum: String?,
        wait: Boolean,
    ) {
        coroutineScope {
            val snapshotChannel = writer { data.collect { channel.writeFully(it) } }.channel
            val parts = formData {
                append(
                    key = "snapshot",
                    value = ChannelProvider { snapshotChannel },
                    headers = Headers.build {
                        append(HttpHeaders.ContentDisposition, "filename=\"snapshot.snapshot\"")
                        append(HttpHeaders.ContentType, ContentType.Application.OctetStream.toString())
                    },
                )
            }
            execute(name) {
                http.post("${shardSnapshots(name, shardId)}/upload") {
                    parameter("wait", wait)
                    priority?.let { parameter("priority", it.toWireName()) }
                    checksum?.let { parameter("checksum", it) }
                    setBody(MultiPartFormDataContent(parts))
                }
            }
        }
    }

    /** Shard ids are server-assigned integers, so they need no encoding; the collection name does. */
    private fun shardSnapshots(name: String, shardId: Int): String =
        "/collections/${encode(name)}/shards/$shardId/snapshots"

    override suspend fun createStorageSnapshot(wait: Boolean): SnapshotDescription {
        val response = execute { http.post("/snapshots") { parameter("wait", wait) } }
        return decodeBody(response) { it.body<SnapshotResponse>().result ?: SnapshotDescription.PENDING }
    }

    override suspend fun listStorageSnapshots(): List<SnapshotDescription> {
        val response = execute { http.get("/snapshots") }
        return decodeBody(response) { it.body<SnapshotListResponse>().result }
    }

    override suspend fun deleteStorageSnapshot(snapshotName: String, wait: Boolean) {
        execute { http.delete("/snapshots/${encode(snapshotName)}") { parameter("wait", wait) } }
    }

    override fun downloadStorageSnapshot(snapshotName: String): Flow<ByteArray> =
        downloadStream("/snapshots/${encode(snapshotName)}", collection = null)

    /**
     * Streams a snapshot download as a cold [Flow], holding the HTTP response open for the lifetime of
     * the collection so nothing is buffered in memory. Runs on [config.dispatcher].
     */
    private fun downloadStream(path: String, collection: String?): Flow<ByteArray> =
        channelFlow {
            try {
                http.prepareGet(path).execute { response ->
                    ensureSuccess(response, collection)
                    val bytes = response.bodyAsChannel()
                    while (!bytes.isClosedForRead) {
                        val packet = bytes.readBuffer(SNAPSHOT_CHUNK_BYTES.toLong())
                        while (!packet.exhausted()) {
                            send(packet.readByteArray())
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpRequestTimeoutException) {
                throw KdrantException.Timeout("Request to Qdrant timed out", e)
            } catch (e: IOException) {
                throw KdrantException.Transport("Failed to reach Qdrant at ${config.host}:${config.port}", e)
            }
        }.flowOn(config.dispatcher)

    override fun close() {
        if (sharedClient == null) client.close()
    }

    /** Tells the server how long it has, on the endpoints that take a limit. */
    private fun HttpRequestBuilder.timeLimit(seconds: Int? = options.timeoutSeconds) {
        seconds?.let { parameter("timeout", it) }
    }

    private fun HttpRequestBuilder.readOptions() {
        options.consistency?.let { parameter("consistency", it.wire()) }
        timeLimit()
    }

    private fun HttpRequestBuilder.writeOptions(wait: Boolean) {
        parameter("wait", wait)
        options.ordering?.let { parameter("ordering", it.name.lowercase()) }
        timeLimit()
    }

    /** The shard selector of these options as a `shard_key`, unless the request names a shard itself. */
    private fun shardKeyField(own: ShardKey? = null): JsonElement? =
        if (own == null) options.shardKey?.let(::shardKeySelectorJson) else null

    /**
     * Runs a write. Asked to wait, the server answers 200 with the status `wait_timeout` when time runs
     * out before the change is applied, and a caller told that it succeeded would read stale points.
     */
    private suspend fun write(name: String, wait: Boolean, call: suspend () -> HttpResponse) {
        val response = execute(name, call)
        if (wait && timedOutWaiting(response)) {
            throw KdrantException.Timeout(
                "Qdrant accepted the write and had not applied it when ${options.timeout} ran out. It is " +
                    "queued and will be applied, so sending it again is not needed.",
            )
        }
    }

    private suspend fun timedOutWaiting(response: HttpResponse): Boolean {
        val result = decodeBody(response) { it.body<JsonObject>() }["result"]
        val updates = result as? JsonArray ?: listOfNotNull(result)
        return updates.any { ((it as? JsonObject)?.get("status") as? JsonPrimitive)?.content == "wait_timeout" }
    }

    /** Runs a call not scoped to a collection (service, aliases list, storage snapshots). */
    private suspend fun execute(call: suspend () -> HttpResponse): HttpResponse =
        execute(collection = null, call = call)

    private suspend fun execute(collection: String?, call: suspend () -> HttpResponse): HttpResponse =
        withContext(config.dispatcher) {
            val response = try {
                call()
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpRequestTimeoutException) {
                throw KdrantException.Timeout("Request to Qdrant timed out", e)
            } catch (e: IOException) {
                throw KdrantException.Transport("Failed to reach Qdrant at ${config.host}:${config.port}", e)
            } catch (e: KdrantException) {
                throw e
            } catch (e: UnusableNameException) {
                throw e
            } catch (e: Throwable) {
                // A refused certificate is not an IOException on every platform: the JVM raises
                // CertPathValidatorException and CertificateException, which used to escape this seam
                // and reach a caller who was told every failure here is a KdrantException. Widening the
                // catch is what makes that sentence true; the cause is kept, so the certificate problem
                // is still readable underneath.
                throw KdrantException.Transport(
                    "Failed to reach Qdrant at ${config.host}:${config.port}: ${e.message ?: e::class.simpleName}",
                    e,
                )
            }
            ensureSuccess(response, collection)
            response
        }

    /**
     * GETs a Kubernetes-style health probe: `true` on a 2xx, `false` on any other status (so a
     * "not ready" 503 is a signal, not an exception). Still throws when the server is unreachable.
     */
    private suspend fun probe(path: String): Boolean =
        withContext(config.dispatcher) {
            val response = try {
                http.get(path)
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpRequestTimeoutException) {
                throw KdrantException.Timeout("Request to Qdrant timed out", e)
            } catch (e: IOException) {
                throw KdrantException.Transport("Failed to reach Qdrant at ${config.host}:${config.port}", e)
            }
            response.status.isSuccess()
        }

    /** Decodes a success response body on [config.dispatcher], mapping parse failures to [KdrantException]. */
    private suspend fun <T> decodeBody(response: HttpResponse, decode: suspend (HttpResponse) -> T): T =
        withContext(config.dispatcher) {
            try {
                decode(response)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw KdrantException.Transport("Failed to parse the Qdrant response", e)
            }
        }

    private suspend fun ensureSuccess(response: HttpResponse, collection: String?) {
        if (response.status.isSuccess()) return
        val message = errorMessage(response)
        throw when (response.status.value) {
            401 -> KdrantException.Unauthorized(message ?: "Unauthorized")
            403 -> refused(collection, message)
            404 -> notFound(collection, message)
            408 -> KdrantException.Timeout(message ?: "Qdrant reported a request timeout (HTTP 408)")
            409 -> KdrantException.AlreadyExists(message ?: "Resource already exists (HTTP 409)")
            429 -> KdrantException.RateLimited(retryAfter(response), message ?: "Rate limited by Qdrant (HTTP 429)")
            503 -> KdrantException.ServiceUnavailable(message ?: "Qdrant is temporarily unavailable (HTTP 503)")
            in 400..499 -> clientError(collection, message, response)
            in 500..599 -> serverError(collection, message, response)
            else -> KdrantException.Transport(message ?: "Unexpected response: ${response.status}")
        }
    }

    /**
     * 401 is "who are you"; 403 is "you, specifically, may not". A scoped token refused on a write has
     * to be told apart from a missing key, because only one of them is a bug in the token rather than
     * in the deployment. Qdrant also answers 403 when the *node* may not write, which is a third thing
     * again: nothing is wrong with the credential and waiting is the fix.
     */
    private fun refused(collection: String?, message: String?): KdrantException =
        if (DegradedState.namesReadOnly(message)) {
            KdrantException.ReadOnly(collection, message)
        } else {
            KdrantException.Forbidden(collection, message)
        }

    private fun notFound(collection: String?, message: String?): KdrantException =
        if (collection != null && !namesSomethingElseMissing(message)) {
            KdrantException.CollectionNotFound(collection, message)
        } else {
            KdrantException.InvalidRequest(message ?: "Not found (HTTP 404)")
        }

    /**
     * A degraded cluster answers on both sides of the 4xx/5xx line depending on which check refused
     * first, so the status cannot decide which failure it is and the message has to.
     */
    private fun clientError(collection: String?, message: String?, response: HttpResponse): KdrantException = when {
        DegradedState.namesUnavailableShard(message) -> KdrantException.ShardUnavailable(collection, message)
        // Strict mode refuses a write over its disk or memory ceiling with a 4xx rather than a 403, so
        // the same state arrives on both sides of the auth line.
        DegradedState.namesReadOnly(message) -> KdrantException.ReadOnly(collection, message)
        else -> KdrantException.InvalidRequest(message ?: "Bad request: ${response.status}")
    }

    private fun serverError(collection: String?, message: String?, response: HttpResponse): KdrantException =
        if (DegradedState.namesUnavailableShard(message)) {
            KdrantException.ShardUnavailable(collection, message)
        } else {
            KdrantException.ServerError(message ?: "Qdrant server error: ${response.status}")
        }

    /** Parses the `Retry-After` header (delta-seconds form) into a [Duration], if present and numeric. */
    private fun retryAfter(response: HttpResponse): Duration? =
        response.headers[HttpHeaders.RetryAfter]?.trim()?.toLongOrNull()?.seconds

    /**
     * Best-effort extraction of Qdrant's `{"status":{"error":"..."}}` error message.
     * Uses try/catch (not runCatching) so a [CancellationException] while reading the body
     * propagates instead of being swallowed.
     */
    private suspend fun errorMessage(response: HttpResponse): String? {
        val text = try {
            response.bodyAsText()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        val statusError = runCatching {
            KdrantJson.parseToJsonElement(text).jsonObject["status"]?.jsonObject?.get("error")?.jsonPrimitive?.content
        }.getOrNull()
        return statusError ?: text.ifBlank { null }
    }

    private fun JsonObjectBuilder.putShardKey() {
        shardKeyField()?.let { put("shard_key", it) }
    }

    private fun encode(name: String): String = encodePathSegment(name)
}

/** An `api_key` field in a logged JSON body, with its value. */
private val BODY_API_KEY = Regex("""("api_key"\s*:\s*)"(?:[^"\\]|\\.)*"""")

/**
 * Percent-encodes one path segment per RFC 3986: the unreserved set survives, everything else
 * becomes the percent-encoded UTF-8 bytes.
 *
 * `java.net.URLEncoder` used to do this and did it slightly wrong — it is form encoding, which is
 * why the call site had to rewrite `+` back to `%20` — and it is JVM-only, which is the reason it
 * had to go. A collection named `my docs` is still addressed as `my%20docs`.
 *
 * `.` and `..` are refused, because no encoding makes them safe. A proxy that tidies up paths turns the
 * deletion of the index `..` into the deletion of the collection that holds it.
 */
internal fun encodePathSegment(segment: String): String {
    if (segment == "." || segment == "..") throw UnusableNameException(segment)
    return buildString(segment.length) {
        for (byte in segment.encodeToByteArray()) {
            val value = byte.toInt() and 0xFF
            if (isUnreserved(value)) {
                append(Char(value))
            } else {
                append('%')
                append(HEX_DIGITS[value shr 4])
                append(HEX_DIGITS[value and 0xF])
            }
        }
    }
}

/** The caller's mistake and not a failure to reach the server, so it passes the seam as it is. */
private class UnusableNameException(name: String) :
    IllegalArgumentException("'$name' cannot be a name: in a URL it means another path")

/** `A-Z`, `a-z`, `0-9`, `-`, `.`, `_`, `~` — the characters RFC 3986 says never need encoding. */
private fun isUnreserved(byte: Int): Boolean =
    byte in 'A'.code..'Z'.code ||
        byte in 'a'.code..'z'.code ||
        byte in '0'.code..'9'.code ||
        byte == '-'.code ||
        byte == '.'.code ||
        byte == '_'.code ||
        byte == '~'.code

private const val HEX_DIGITS: String = "0123456789ABCDEF"

/** HTTP statuses worth retrying: rate-limit plus transient gateway/service errors. */
private val RETRYABLE_STATUS_CODES: Set<Int> = setOf(429, 502, 503, 504)

/** Default soft cap on an upsert batch's serialized size — under Qdrant's ~32 MiB REST limit, with margin. */
internal const val DEFAULT_MAX_UPSERT_BYTES: Int = 30 * 1024 * 1024

/** Correlation header, the spelling Qdrant and the common proxies in front of it log. */
private const val REQUEST_ID_HEADER: String = "X-Request-Id"

/** Qdrant's read-affinity hint. Absent means the server routes the read however it likes. */
private const val ROUTE_AFFINITY_HEADER: String = "X-Qdrant-Route-Affinity"

/** Sends [token] as the read-affinity header, or nothing at all when there is none to send. */
private fun HttpRequestBuilder.routeAffinity(token: String?) {
    token?.let { header(ROUTE_AFFINITY_HEADER, it) }
}

/** Qdrant's own header for the master key. */
private const val API_KEY_HEADER: String = "api-key"

/** Chunk size (bytes) for streaming a snapshot download. */
private const val SNAPSHOT_CHUNK_BYTES: Int = 64 * 1024

/** Wire form of a [SnapshotPriority] for use as a query parameter (the body uses the enum's serializer). */
private fun SnapshotPriority.toWireName(): String = when (this) {
    SnapshotPriority.NO_SYNC -> "no_sync"
    SnapshotPriority.SNAPSHOT -> "snapshot"
    SnapshotPriority.REPLICA -> "replica"
}

/**
 * One entry of a `points/batch` body: a single-key object naming the operation, whose value is the
 * same shape the standalone endpoint for that operation takes.
 */
private fun operationJson(operation: PointsUpdateOperation, shardKey: JsonElement?): JsonObject = buildJsonObject {
    fun JsonObjectBuilder.putShardKey() {
        shardKey?.let { put("shard_key", it) }
    }
    when (operation) {
        is PointsUpdateOperation.Upsert -> putJsonObject("upsert") {
            put(
                "points",
                JsonArray(
                    operation.points.map {
                        KdrantJson.encodeToJsonElement(PointStruct.serializer(), it)
                    },
                ),
            )
            putCondition(operation.condition)
            putShardKey()
        }
        is PointsUpdateOperation.Delete -> putJsonObject("delete") {
            putSelector(operation.selector)
            putShardKey()
        }
        is PointsUpdateOperation.SetPayload -> putJsonObject("set_payload") {
            put("payload", operation.payload)
            putSelector(operation.selector)
            operation.key?.let { put("key", JsonPrimitive(it)) }
            putShardKey()
        }
        is PointsUpdateOperation.OverwritePayload -> putJsonObject("overwrite_payload") {
            put("payload", operation.payload)
            putSelector(operation.selector)
            putShardKey()
        }
        is PointsUpdateOperation.DeletePayload -> putJsonObject("delete_payload") {
            put("keys", JsonArray(operation.keys.map { JsonPrimitive(it) }))
            putSelector(operation.selector)
            putShardKey()
        }
        is PointsUpdateOperation.ClearPayload -> putJsonObject("clear_payload") {
            putSelector(operation.selector)
            putShardKey()
        }
        is PointsUpdateOperation.UpdateVectors -> putJsonObject("update_vectors") {
            put(
                "points",
                JsonArray(operation.points.map { KdrantJson.encodeToJsonElement(PointVectors.serializer(), it) }),
            )
            operation.onlyIf?.let { put("update_filter", KdrantJson.encodeToJsonElement(Filter.serializer(), it)) }
            putShardKey()
        }
        is PointsUpdateOperation.DeleteVectors -> putJsonObject("delete_vectors") {
            put("vector", JsonArray(operation.vectors.map { JsonPrimitive(it) }))
            putSelector(operation.selector)
            putShardKey()
        }
    }
}

/** Adds the `points` or `filter` selector to a payload/vector mutation body. */
private fun JsonObjectBuilder.putSelector(selector: DeleteSelector) {
    when (selector) {
        is DeleteSelector.Ids ->
            put("points", JsonArray(selector.ids.map { KdrantJson.encodeToJsonElement(PointId.serializer(), it) }))
        is DeleteSelector.ByFilter ->
            put("filter", KdrantJson.encodeToJsonElement(Filter.serializer(), selector.filter))
    }
}
