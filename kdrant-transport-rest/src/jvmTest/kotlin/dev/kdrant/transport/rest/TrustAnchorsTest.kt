package dev.kdrant.transport.rest

import dev.kdrant.KdrantException
import dev.kdrant.TrustAnchors
import io.ktor.client.engine.okhttp.OkHttpConfig
import io.ktor.network.tls.certificates.KeyType
import io.ktor.network.tls.certificates.buildKeyStore
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.sslConnector
import io.ktor.server.netty.Netty
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.net.ServerSocket
import java.security.KeyPair
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal

/**
 * A caller-supplied trust decision, against a server whose certificate nothing trusts by default.
 *
 * The certificate is generated in memory for the run, which is what makes this a real check rather
 * than a shaped one: nothing in the JDK's store vouches for it, so a client that connects has honoured
 * the bundle it was handed, and a client that connects with the wrong bundle would be a bug this test
 * would miss if the certificate were a public one.
 *
 * It is not a Qdrant. TLS is decided below the protocol, and standing up a Qdrant with certificates
 * would test Docker's volume mounts. The CI job that runs the client contract against a TLS Qdrant is
 * where the two meet.
 *
 * The server is Netty because Ktor's CIO server has no HTTPS at all.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TrustAnchorsTest {

    private lateinit var server: EmbeddedServer<*, *>
    private lateinit var certificate: X509Certificate
    private var port = 0

    @BeforeAll
    fun startTlsServer() {
        val keyStore = buildKeyStore {
            certificate("kdrant") {
                password = PASSWORD
                domains = listOf("localhost", "127.0.0.1")
            }
        }
        certificate = keyStore.getCertificate("kdrant") as X509Certificate
        port = ServerSocket(0).use { it.localPort }
        server = tlsServer(keyStore, port)
    }

    private fun tlsServer(keyStore: KeyStore, port: Int): EmbeddedServer<*, *> = embeddedServer(
        Netty,
        configure = {
            sslConnector(
                keyStore = keyStore,
                keyAlias = "kdrant",
                keyStorePassword = { PASSWORD.toCharArray() },
                privateKeyPassword = { PASSWORD.toCharArray() },
            ) { this.port = port }
        },
    ) {
        routing {
            get("/collections") {
                call.respondText(
                    """{"result":{"collections":[{"name":"docs"}]},"status":"ok"}""",
                    io.ktor.http.ContentType.Application.Json,
                )
            }
        }
    }.also { it.start(wait = false) }

    @AfterAll
    fun stopTlsServer() {
        if (::server.isInitialized) server.stop(gracePeriodMillis = 0, timeoutMillis = 1_000)
    }

    private fun listCollections(anchors: TrustAnchors, port: Int = this.port) = Kdrant(host = "localhost", port = port) {
        useTls = true
        trustAnchors = anchors
        maxRetries = 0
    }.use { runBlocking { it.listCollections() } }

    @Test
    fun `a self-signed certificate is refused by default, which is the behaviour worth keeping`() {
        val failure = assertThrows(KdrantException::class.java) { listCollections(TrustAnchors.System) }

        assertNotNull(failure.message)
    }

    @Test
    fun `a PEM bundle naming that certificate completes a real request`() {
        val collections = listCollections(TrustAnchors.Pem(pemOf(certificate)))

        assertEquals(listOf("docs"), collections.map { it.name })
    }

    @Test
    fun `a PEM bundle naming a different certificate is refused`() {
        val other = buildKeyStore {
            certificate("other") { password = PASSWORD; domains = listOf("localhost") }
        }.getCertificate("other") as X509Certificate

        assertThrows(KdrantException::class.java) { listCollections(TrustAnchors.Pem(pemOf(other))) }
    }

    @Test
    fun `a matching public-key pin completes a real request`() {
        val collections = listCollections(TrustAnchors.Pinned(setOf(pinOf(certificate))))

        assertEquals(listOf("docs"), collections.map { it.name })
    }

    @Test
    fun `a pin that does not match is refused, which is the whole point of pinning`() {
        val failure = assertThrows(KdrantException::class.java) {
            listCollections(TrustAnchors.Pinned(setOf("Zm9vYmFyZm9vYmFyZm9vYmFyZm9vYmFyZm9vYmFyZm8=")))
        }

        assertInstanceOf(KdrantException::class.java, failure)
    }

    @Test
    fun `a pinned authority vouches for the certificate it issued`() {
        val authority = issue("authority", KeyType.CA)
        val issued = issue("node", KeyType.Server, by = authority)

        presenting(issued.key, issued.certificate, authority.certificate) { port ->
            assertEquals(1, listCollections(pin(authority), port).size)
        }
    }

    @Test
    fun `what the caller sets on the engine does not undo a pin`() {
        val trustEverything = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustEverything), null) }

        fun list(anchors: TrustAnchors) = Kdrant(host = "localhost", port = port, configureClient = {
            engine { (this as OkHttpConfig).config { sslSocketFactory(tls.socketFactory, trustEverything) } }
        }) {
            useTls = true
            trustAnchors = anchors
            maxRetries = 0
        }.use { runBlocking { it.listCollections() } }

        // The first line proves the setting reaches the engine, or the second would pass whatever happened to it.
        assertEquals(1, list(TrustAnchors.System).size)
        assertThrows(KdrantException::class.java) { list(pin(issue("other", KeyType.Server))) }
    }

    // The next three are one attack in three shapes. A certificate is public: whoever sits between the client
    // and the server has the real one, and can send it after their own. The handshake proves the key of the
    // first certificate and says nothing about the others.

    @Test
    fun `the pinned certificate sent behind another one does not vouch for it`() {
        val genuine = issue("node", KeyType.Server)
        val impostor = issue("impostor", KeyType.Server, by = issue("node", KeyType.CA))

        presenting(impostor.key, impostor.certificate, genuine.certificate) { port ->
            assertRefused(pin(genuine), port)
        }
    }

    @Test
    fun `a pinned authority does not vouch for a certificate it never signed`() {
        val authority = issue("authority", KeyType.CA)
        val impostor = issue("node", KeyType.Server, by = issue("authority", KeyType.CA))

        presenting(impostor.key, impostor.certificate, authority.certificate) { port ->
            assertRefused(pin(authority), port)
        }
    }

    @Test
    fun `a certificate the pinned authority issued cannot issue another`() {
        val authority = issue("authority", KeyType.CA)
        val customer = issue("customer", KeyType.Server, by = authority)
        val impostor = issue("node", KeyType.Server, by = customer)

        presenting(impostor.key, impostor.certificate, customer.certificate, authority.certificate) { port ->
            assertRefused(pin(authority), port)
        }
    }

    @Test
    fun `a certificate the pinned authority issued for another host is refused`() {
        val authority = issue("authority", KeyType.CA)
        val elsewhere = issue("node", KeyType.Server, by = authority, host = "elsewhere.example")

        presenting(elsewhere.key, elsewhere.certificate, authority.certificate) { port ->
            assertRefused(pin(authority), port)
        }
    }

    @Test
    fun `a trust decision without TLS is refused at construction, because there is no certificate to judge`() {
        val failure = assertThrows(IllegalArgumentException::class.java) {
            Kdrant(host = "localhost", port = port) { trustAnchors = TrustAnchors.Pem(pemOf(certificate)) }
        }

        assertEquals(true, failure.message?.contains("useTls"))
    }

    @Test
    fun `text that is not PEM is refused where the caller can still fix it`() {
        val failure = assertThrows(IllegalArgumentException::class.java) {
            TrustAnchors.Pem("MIIC... this is DER in base64, not PEM")
        }

        assertEquals(true, failure.message?.contains("BEGIN CERTIFICATE"))
    }

    @Test
    fun `an empty pin set is refused rather than trusting nothing at connection time`() {
        assertThrows(IllegalArgumentException::class.java) { TrustAnchors.Pinned(emptySet()) }
    }

    private class Issued(val key: PrivateKey, val certificate: X509Certificate)

    private fun issue(name: String, type: KeyType, by: Issued? = null, host: String = "localhost"): Issued {
        val store = buildKeyStore {
            certificate(name) {
                password = PASSWORD
                keyType = type
                subject = X500Principal("CN=$name")
                domains = listOf(host)
                ipAddresses = emptyList()
                by?.let { signWith(KeyPair(it.certificate.publicKey, it.key), it.certificate) }
            }
        }
        val key = store.getKey(name, PASSWORD.toCharArray()) as PrivateKey
        return Issued(key, store.getCertificate(name) as X509Certificate)
    }

    /** Runs [block] against a server that holds [key] and sends [chain], whether or not the two make sense. */
    private fun presenting(key: PrivateKey, vararg chain: X509Certificate, block: (port: Int) -> Unit) {
        val keyStore = KeyStore.getInstance("JKS").apply {
            load(null, null)
            setKeyEntry("kdrant", key, PASSWORD.toCharArray(), chain)
        }
        val port = ServerSocket(0).use { it.localPort }
        val server = tlsServer(keyStore, port)
        try {
            block(port)
        } finally {
            server.stop(gracePeriodMillis = 0, timeoutMillis = 1_000)
        }
    }

    private fun pin(issued: Issued) = TrustAnchors.Pinned(setOf(pinOf(issued.certificate)))

    private fun assertRefused(anchors: TrustAnchors, port: Int) {
        assertThrows(KdrantException::class.java) { listCollections(anchors, port) }
    }

    private fun pemOf(certificate: X509Certificate): String = buildString {
        appendLine("-----BEGIN CERTIFICATE-----")
        appendLine(Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(certificate.encoded))
        appendLine("-----END CERTIFICATE-----")
    }

    private fun pinOf(certificate: X509Certificate): String =
        Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(certificate.publicKey.encoded),
        )

    private companion object {
        const val PASSWORD = "kdrant-test"

        @Suppress("unused")
        val keyStoreType: String = KeyStore.getDefaultType()
    }
}
