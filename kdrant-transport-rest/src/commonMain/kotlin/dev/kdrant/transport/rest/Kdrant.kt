package dev.kdrant.transport.rest

import dev.kdrant.KdrantConfigBuilder
import dev.kdrant.QdrantClient
import dev.kdrant.kdrantConfig
import dev.kdrant.transport.QdrantTransport
import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.logging.LogLevel
import kotlin.time.Duration

/**
 * Entry point: creates a [QdrantClient] backed by the REST/Ktor engine.
 *
 * ```kotlin
 * Kdrant(host = "localhost", port = 6333) {
 *     apiKey = "test-key"
 *     requestTimeout = 5.seconds
 * }.use { qdrant ->
 *     qdrant.createCollection("docs") { vector { size = 768; distance = Distance.COSINE } }
 * }
 * ```
 *
 * @param port defaults to 6333 (Qdrant's REST port; gRPC's 6334 is not used by this engine).
 * @param upsertBatchSize maximum points per upsert request; larger batches are split automatically.
 * @param maxUpsertBytes soft cap on an upsert batch's serialized size, so the ~32 MiB REST payload limit is
 *   respected even for high-dimensional vectors. A batch is also split when it reaches [upsertBatchSize]
 *   points, whichever comes first.
 * @param logLevel when non-null, installs request/response logging at this level with the `api-key`
 *   header redacted so the key never reaches the logs. `null` (default) disables logging.
 * @param maxConnectionsPerRoute how many connections may be open to the Qdrant host at once, and so how
 *   many requests run at the same time: the ones beyond it wait. `null` (default) is 100. It is an engine
 *   setting, not a connection setting, which is why it lives here rather than on
 *   [dev.kdrant.KdrantConfig]: that stays transport-neutral. Applied on the JVM and on Android; the native
 *   engines do not expose a pool and ignore it.
 * @param keepAliveTime how long a connection nobody is using is kept for the next request. `null` (default)
 *   is three seconds, because Qdrant itself closes one after five. A longer time is worth setting when a
 *   proxy in front of Qdrant keeps connections longer. Applied and ignored like [maxConnectionsPerRoute].
 * @param requestId called once per request for the value of an `X-Request-Id` header, so a call can be
 *   followed into Qdrant's logs. `null` (default) sends no header. Return your own trace id to tie the
 *   two together, or `{ UUID.randomUUID().toString() }` for a standalone one.
 * @param configureClient an escape hatch applied last to the underlying Ktor [HttpClientConfig] — install
 *   your own plugins (metrics, tracing) or override any default Kdrant set. Runs after Kdrant's own
 *   setup, so it wins.
 * @param decorateTransport wraps the engine before the client is built, for anything that belongs above
 *   the wire rather than inside it. `kdrant-otel`'s `kdrantTracing(...)` is one; a caching or
 *   rate-limiting decorator of your own is another. The default returns the engine untouched.
 */
public fun Kdrant(
    host: String,
    port: Int = 6333,
    upsertBatchSize: Int = 1000,
    maxUpsertBytes: Int = DEFAULT_MAX_UPSERT_BYTES,
    logLevel: LogLevel? = null,
    maxConnectionsPerRoute: Int? = null,
    keepAliveTime: Duration? = null,
    requestId: (() -> String)? = null,
    configureClient: (HttpClientConfig<*>.() -> Unit)? = null,
    decorateTransport: (QdrantTransport) -> QdrantTransport = { it },
    configure: KdrantConfigBuilder.() -> Unit = {},
): QdrantClient =
    QdrantClient(
        decorateTransport(
            RestQdrantTransport(
                kdrantConfig(host, port, configure),
                upsertBatchSize = upsertBatchSize,
                maxUpsertBytes = maxUpsertBytes,
                logLevel = logLevel,
                maxConnectionsPerRoute = maxConnectionsPerRoute,
                keepAliveTime = keepAliveTime,
                requestId = requestId,
                configureClient = configureClient,
            ),
        ),
    )
