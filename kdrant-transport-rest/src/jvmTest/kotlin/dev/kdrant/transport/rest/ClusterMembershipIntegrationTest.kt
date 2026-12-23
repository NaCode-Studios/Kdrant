package dev.kdrant.transport.rest

import dev.kdrant.KdrantException
import dev.kdrant.QdrantClient
import dev.kdrant.model.ClusterMode
import dev.kdrant.model.ClusterOperation
import dev.kdrant.model.ConsensusThreadState
import dev.kdrant.model.Distance
import dev.kdrant.model.ReshardingDirection
import dev.kdrant.testkit.QdrantCluster
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.TestMethodOrder
import org.junit.jupiter.api.assertThrows

/**
 * What Qdrant offers about the cluster itself, which it serves over HTTP only: who is in it, how consensus
 * is doing, and taking a peer out.
 *
 * Ordered because the last one leaves a cluster of one.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
class ClusterMembershipIntegrationTest {

    private lateinit var cluster: QdrantCluster
    private lateinit var client: QdrantClient

    @BeforeAll
    fun startCluster() {
        cluster = QdrantCluster.startOrSkip()
        client = Kdrant(host = cluster.host, port = cluster.restPort) { maxRetries = 0 }
    }

    @AfterAll
    fun stopCluster() {
        if (::client.isInitialized) client.close()
        if (::cluster.isInitialized) cluster.close()
    }

    @Test
    @Order(1)
    fun `the status names both peers and says consensus is working`(): Unit = runBlocking {
        val status = client.clusterStatus()

        assertEquals(ClusterMode.ENABLED, status.status)
        assertEquals(2, status.peers.size)
        assertTrue(status.peerId in status.peers.keys, "$status")
        assertTrue(status.raft?.leader in status.peers.keys, "$status")
        assertEquals(ConsensusThreadState.WORKING, status.consensus?.state)
    }

    @Test
    @Order(1)
    fun `telemetry of the whole cluster comes back as one object`(): Unit = runBlocking {
        val telemetry = client.clusterTelemetry(detailsLevel = 1, timeout = 10)
        assertTrue(telemetry.isNotEmpty(), "an empty report")
    }

    @Test
    @Order(1)
    fun `a peer can be told to fetch the consensus state again`(): Unit = runBlocking {
        client.recoverRaftState()
        assertEquals(2, client.clusterStatus().peers.size)
    }

    @Test
    @Order(1)
    fun `shared indexing is off, and cannot be turned on without a service to share`(): Unit = runBlocking {
        val state = client.sharedIndexing()
        assertFalse(state.configured)
        assertFalse(state.enabled)
        assertThrows<KdrantException> { client.setSharedIndexing(enabled = true) }
    }

    @Test
    @Order(1)
    fun `resharding reaches the server, which says where it is offered`(): Unit = runBlocking {
        val name = "resharded"
        client.createCollection(name) { vector { size = 2; distance = Distance.DOT }; shardNumber = 1 }

        val refusal = assertThrows<KdrantException.InvalidRequest> {
            client.updateCollectionCluster(name, ClusterOperation.StartResharding(ReshardingDirection.UP))
        }

        assertTrue("Qdrant Cloud" in refusal.message.orEmpty(), refusal.message)
    }

    @Test
    @Order(2)
    fun `a peer that is gone for good is taken out by force, and only by force`(): Unit = runBlocking {
        client.createCollection("spread") { vector { size = 2; distance = Distance.DOT }; shardNumber = 2 }
        val status = client.clusterStatus()
        val other = status.peers.keys.single { it != status.peerId }

        assertThrows<KdrantException> { client.removePeer(other) }
        client.removePeer(other, force = true)

        assertEquals(setOf(status.peerId), client.clusterStatus().peers.keys)
    }
}
