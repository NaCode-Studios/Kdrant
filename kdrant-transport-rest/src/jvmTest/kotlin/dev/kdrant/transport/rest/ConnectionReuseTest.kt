package dev.kdrant.transport.rest

import dev.kdrant.QdrantClient
import dev.kdrant.model.RequestOptions
import io.ktor.client.engine.okhttp.OkHttpConfig
import io.ktor.http.ContentType
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.Connection
import okhttp3.ConnectionPool
import okhttp3.EventListener
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.net.ServerSocket
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * How many connections a client opens, seen from the server.
 *
 * Nothing else notices. A client that opens one per request gives the right answer every time, and against a
 * server on the same machine it is barely slower. Against one across a network each request pays for a TCP and
 * a TLS handshake first, and under load the machine runs out of ports.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ConnectionReuseTest {

    private lateinit var server: EmbeddedServer<*, *>
    private var port = 0

    /** The client's port of every request: one per connection. */
    private val clientPorts = ConcurrentLinkedQueue<Int>()
    private val underway = AtomicInteger()
    private val mostUnderway = AtomicInteger()

    @BeforeAll
    fun startServer() {
        port = ServerSocket(0).use { it.localPort }
        server = embeddedServer(Netty, configure = { connector { port = this@ConnectionReuseTest.port } }) {
            routing {
                get("/collections") {
                    clientPorts += call.request.local.remotePort
                    mostUnderway.accumulateAndGet(underway.incrementAndGet(), ::maxOf)
                    delay(20)
                    underway.decrementAndGet()
                    call.respondText("""{"result":{"collections":[]},"status":"ok"}""", ContentType.Application.Json)
                }
            }
        }.also { it.start(wait = false) }
    }

    @AfterAll
    fun stopServer() {
        server.stop(gracePeriodMillis = 0, timeoutMillis = 1_000)
    }

    @BeforeEach
    fun forget() {
        clientPorts.clear()
        mostUnderway.set(0)
    }

    private fun connectionsOf(qdrant: QdrantClient, block: suspend (QdrantClient) -> Unit): Int {
        qdrant.use { runBlocking { block(it) } }
        return clientPorts.toSet().size
    }

    @Test
    fun `requests one after another share a connection`() {
        val opened = connectionsOf(Kdrant(host = "localhost", port = port)) { qdrant ->
            repeat(20) { qdrant.listCollections() }
        }

        assertEquals(20, clientPorts.size)
        assertEquals(1, opened)
    }

    @Test
    fun `a request with a timeout of its own shares it too`() {
        val opened = connectionsOf(Kdrant(host = "localhost", port = port)) { qdrant ->
            repeat(5) { qdrant.withOptions(RequestOptions(timeout = (10 + it).seconds)).listCollections() }
        }

        assertEquals(1, opened)
    }

    @Test
    fun `requests at the same time do not wait for one another, up to maxConnectionsPerRoute`() {
        suspend fun burst(qdrant: QdrantClient) = coroutineScope {
            List(40) { async { qdrant.listCollections() } }.awaitAll()
        }

        connectionsOf(Kdrant(host = "localhost", port = port), ::burst)
        assertTrue(mostUnderway.get() > 5, "only ${mostUnderway.get()} at a time")

        forget()
        connectionsOf(Kdrant(host = "localhost", port = port, maxConnectionsPerRoute = 3), ::burst)
        assertEquals(40, clientPorts.size)
        assertEquals(3, mostUnderway.get())
    }

    @Test
    fun `what the caller sets on the engine wins`() {
        val opened = connectionsOf(
            Kdrant(host = "localhost", port = port, configureClient = {
                engine { (this as OkHttpConfig).config { connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS)) } }
            }),
        ) { qdrant -> repeat(3) { qdrant.listCollections() } }

        assertEquals(3, opened)
    }

    // Without it a request that takes two packets waits for the first to be acknowledged, and Linux puts that off
    // for 40 ms. A search with 768 dimensions is such a request, and macOS does not show it.
    @Test
    fun `a connection sends what it is given at once`() {
        val withoutDelay = ConcurrentLinkedQueue<Boolean>()
        val listener = object : EventListener() {
            override fun connectionAcquired(call: Call, connection: Connection) {
                withoutDelay += connection.socket().tcpNoDelay
            }
        }
        connectionsOf(
            Kdrant(host = "localhost", port = port, configureClient = {
                engine { (this as OkHttpConfig).config { eventListener(listener) } }
            }),
        ) { it.listCollections() }

        assertEquals(listOf(true), withoutDelay.toList())
    }

    @Test
    fun `an idle connection is given up after keepAliveTime`() {
        val opened = connectionsOf(Kdrant(host = "localhost", port = port, keepAliveTime = 200.milliseconds)) { qdrant ->
            qdrant.listCollections()
            delay(600)
            qdrant.listCollections()
        }

        assertEquals(2, opened)
    }
}
