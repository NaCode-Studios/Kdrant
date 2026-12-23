package dev.kdrant.transport.rest

import dev.kdrant.TrustAnchors
import dev.kdrant.internal.InternalKdrantApi
import dev.kdrant.internal.trustManagerFor
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.cio.CIO
import kotlin.time.Duration

/** CIO, the engine every Kdrant release before the module went multiplatform used on the JVM. */
@OptIn(InternalKdrantApi::class)
internal actual fun platformHttpClient(
    maxConnectionsPerRoute: Int?,
    keepAliveTime: Duration?,
    trustAnchors: TrustAnchors,
    configure: HttpClientConfig<*>.() -> Unit,
): HttpClient =
    HttpClient(CIO) {
        configure()
        engine {
            maxConnectionsPerRoute?.let { endpoint.maxConnectionsPerRoute = it }
            keepAliveTime?.let { endpoint.keepAliveTime = it.inWholeMilliseconds }
            trustManagerFor(trustAnchors)?.let { manager -> https { trustManager = manager } }
        }
    }
