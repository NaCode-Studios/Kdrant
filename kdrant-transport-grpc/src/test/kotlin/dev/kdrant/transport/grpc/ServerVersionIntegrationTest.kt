package dev.kdrant.transport.grpc

import dev.kdrant.testkit.QdrantServer
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The one call this engine makes without a generated stub, against a server that wants a key for the rest. */
class ServerVersionIntegrationTest {

    @Test
    fun `the version is told to a client that has no key`() {
        QdrantServer.startOrSkip(environment = mapOf("QDRANT__SERVICE__API_KEY" to "a-key")).use { server ->
            val version = KdrantGrpc(host = server.host, port = server.grpcPort).use { client ->
                runBlocking { client.serverVersion() }
            }
            assertTrue(version.version.isNotEmpty(), "$version")
        }
    }
}
