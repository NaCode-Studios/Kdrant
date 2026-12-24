package dev.kdrant.transport.grpc

import dev.kdrant.KdrantException
import dev.kdrant.TrustAnchors
import io.grpc.Grpc
import io.grpc.Server
import io.grpc.TlsServerCredentials
import io.ktor.network.tls.certificates.KeyType
import io.ktor.network.tls.certificates.buildKeyStore
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import qdrant.Collections.ListCollectionsRequest
import qdrant.Collections.ListCollectionsResponse
import qdrant.CollectionsGrpcKt
import qdrant.listCollectionsResponse
import java.security.KeyPair
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Base64
import javax.security.auth.x500.X500Principal

/**
 * The trust decisions the REST engine is held to in `TrustAnchorsTest`, taken by this one: a config moved
 * from 6333 to 6334 must not go back to the platform's store without saying so.
 */
class GrpcTrustAnchorsTest {

    private val node = issue("node", KeyType.Server)

    @Test
    fun `a self-signed certificate is refused by default`() = presenting(node) { port ->
        assertRefused(TrustAnchors.System, port)
    }

    @Test
    fun `a PEM bundle is the whole of what is trusted`() = presenting(node) { port ->
        assertEquals(0, listCollections(TrustAnchors.Pem(pem("CERTIFICATE", node.certificate.encoded)), port).size)

        val other = issue("node", KeyType.Server)
        assertRefused(TrustAnchors.Pem(pem("CERTIFICATE", other.certificate.encoded)), port)
    }

    @Test
    fun `a pin accepts the server that holds the key and no other`() = presenting(node) { port ->
        assertEquals(0, listCollections(pin(node), port).size)
        assertRefused(pin(issue("node", KeyType.Server)), port)
    }

    @Test
    fun `the pinned certificate sent behind another one does not vouch for it`() {
        val impostor = issue("impostor", KeyType.Server, by = issue("node", KeyType.CA))

        presenting(impostor, node) { port -> assertRefused(pin(node), port) }
    }

    private class Issued(val key: PrivateKey, val certificate: X509Certificate)

    private fun issue(name: String, type: KeyType, by: Issued? = null): Issued {
        val store = buildKeyStore {
            certificate(name) {
                password = PASSWORD
                keyType = type
                subject = X500Principal("CN=$name")
                domains = listOf("localhost")
                by?.let { signWith(KeyPair(it.certificate.publicKey, it.key), it.certificate) }
            }
        }
        val key = store.getKey(name, PASSWORD.toCharArray()) as PrivateKey
        return Issued(key, store.getCertificate(name) as X509Certificate)
    }

    /** Runs [block] against a server that holds the key of the first of [chain] and sends all of it. */
    private fun presenting(vararg chain: Issued, block: (port: Int) -> Unit) {
        val credentials = TlsServerCredentials.create(
            chain.joinToString("") { pem("CERTIFICATE", it.certificate.encoded) }.byteInputStream(),
            pem("PRIVATE KEY", chain.first().key.encoded).byteInputStream(),
        )
        val server: Server = Grpc.newServerBuilderForPort(0, credentials).addService(NoCollections).build().start()
        try {
            block(server.port)
        } finally {
            server.shutdownNow()
        }
    }

    private fun listCollections(anchors: TrustAnchors, port: Int) = KdrantGrpc(host = "localhost", port = port) {
        useTls = true
        trustAnchors = anchors
        maxRetries = 0
    }.use { runBlocking { it.listCollections() } }

    private fun assertRefused(anchors: TrustAnchors, port: Int) {
        assertThrows(KdrantException::class.java) { listCollections(anchors, port) }
    }

    private fun pin(issued: Issued): TrustAnchors {
        val digest = MessageDigest.getInstance("SHA-256").digest(issued.certificate.publicKey.encoded)
        return TrustAnchors.Pinned(setOf(Base64.getEncoder().encodeToString(digest)))
    }

    private fun pem(what: String, der: ByteArray): String =
        "-----BEGIN $what-----\n${Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der)}\n-----END $what-----\n"

    private object NoCollections : CollectionsGrpcKt.CollectionsCoroutineImplBase() {
        override suspend fun list(request: ListCollectionsRequest): ListCollectionsResponse = listCollectionsResponse { }
    }

    private companion object {
        const val PASSWORD = "kdrant-test"
    }
}
