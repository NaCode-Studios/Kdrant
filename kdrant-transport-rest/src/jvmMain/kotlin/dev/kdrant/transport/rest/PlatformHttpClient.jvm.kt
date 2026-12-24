package dev.kdrant.transport.rest

import dev.kdrant.TrustAnchors
import dev.kdrant.internal.InternalKdrantApi
import dev.kdrant.internal.trustManagerFor
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.okhttp.OkHttp
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import java.net.InetAddress
import java.net.Proxy
import java.net.Socket
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * OkHttp, on the JVM and on Android.
 *
 * It keeps its connections. Ktor's own CIO engine, which this used to be, opens one for every request unless
 * HTTP pipelining is on, and with pipelining a slow answer holds up the ones behind it.
 */
@OptIn(InternalKdrantApi::class)
internal actual fun platformHttpClient(
    maxConnectionsPerRoute: Int?,
    keepAliveTime: Duration?,
    trustAnchors: TrustAnchors,
    configure: HttpClientConfig<*>.() -> Unit,
): HttpClient {
    val connections = maxConnectionsPerRoute ?: DEFAULT_MAX_CONNECTIONS
    val keepAlive = keepAliveTime ?: DEFAULT_KEEP_ALIVE
    // Out here and not in the block below, which runs again for every timeout a request asks for: Ktor makes
    // an OkHttpClient per timeout, and they have to share one pool to share a connection.
    val pool = ConnectionPool(connections, keepAlive.inWholeMilliseconds, TimeUnit.MILLISECONDS)
    val dispatcher = Dispatcher(daemonThreads()).apply {
        maxRequests = connections
        maxRequestsPerHost = connections
    }
    return HttpClient(OkHttp) {
        engine {
            config {
                connectionPool(pool)
                dispatcher(dispatcher)
                socketFactory(PromptSockets)
                // One request at a time on each connection, so that several clients behind a load balancer reach
                // several nodes, and a proxy only when somebody configures one here.
                protocols(listOf(Protocol.HTTP_1_1))
                proxy(Proxy.NO_PROXY)
                // OkHttp gives up on a read after ten seconds. Kdrant's timeouts are the ones that count.
                readTimeout(0, TimeUnit.MILLISECONDS)
                writeTimeout(0, TimeUnit.MILLISECONDS)
                addInterceptor(::withoutCompression)
            }
        }
        // Between the two on purpose: the caller's settings win over the ones above, and the trust decision
        // wins over the caller's settings, because a client that says it is pinned has to be.
        configure()
        engine { config { trustManagerFor(trustAnchors)?.let(::trust) } }
    }
}

/**
 * OkHttp asks for gzip on its own, and Qdrant obliges: a page of vectors takes a third longer that way next to
 * the server, and digits compress badly enough that it saves little further away. A caller who wants it installs
 * Ktor's `ContentEncoding`, whose header is left alone.
 */
private fun withoutCompression(chain: Interceptor.Chain): Response {
    val request = chain.request()
    if (request.header(ACCEPT_ENCODING) != null) return chain.proceed(request)
    return chain.proceed(request.newBuilder().header(ACCEPT_ENCODING, "identity").build())
}

private fun OkHttpClient.Builder.trust(manager: X509TrustManager) {
    val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(manager), null) }
    sslSocketFactory(context.socketFactory, manager)
}

/** What OkHttp makes for itself, but as daemons: a client nobody closed must not keep the JVM running. */
private fun daemonThreads() = ThreadPoolExecutor(0, Int.MAX_VALUE, 60, TimeUnit.SECONDS, SynchronousQueue()) { task ->
    Thread(task, "kdrant-http").apply { isDaemon = true }
}

/**
 * Sockets that send what they are given at once.
 *
 * OkHttp leaves Nagle's algorithm on. The last packet of a request then waits for the ones before it to be
 * acknowledged, and Linux puts an acknowledgement off for 40 ms: a search with 768 dimensions took 43 ms instead
 * of 2. A connection used once does not show it, because Linux acknowledges the first packets immediately.
 */
private object PromptSockets : SocketFactory() {
    private val platform: SocketFactory = getDefault()

    private fun Socket.prompt() = apply { tcpNoDelay = true }

    override fun createSocket() = platform.createSocket().prompt()

    override fun createSocket(host: String, port: Int) = platform.createSocket(host, port).prompt()

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int) =
        platform.createSocket(host, port, localHost, localPort).prompt()

    override fun createSocket(host: InetAddress, port: Int) = platform.createSocket(host, port).prompt()

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int) =
        platform.createSocket(address, port, localAddress, localPort).prompt()
}

private const val ACCEPT_ENCODING = "Accept-Encoding"
private const val DEFAULT_MAX_CONNECTIONS = 100

/** Qdrant closes a connection that has been idle for five seconds, and reusing one as it closes fails. */
private val DEFAULT_KEEP_ALIVE = 3.seconds
