package dev.kdrant.testkit

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.Network
import org.testcontainers.qdrant.QdrantContainer
import java.io.Closeable

/**
 * A two-node Qdrant cluster, so the states an operator meets can be reached from a test.
 *
 * The sharding tests that came before this asserted request bodies against a mock, which proves the
 * client can *ask* about a cluster and says nothing about what it does when one is unwell. Every
 * interesting behaviour here needs a real second node: a shard has to have somewhere else to live
 * before it can become unreachable.
 *
 * Consensus is why the two nodes are not symmetric. The first is the bootstrap peer and the second
 * joins it. In Docker it joins by a network alias, which only resolves inside the shared network, so
 * the peer URIs are internal names while the client talks to the mapped ports from outside. As two
 * processes they are both on loopback and the URIs are plain addresses.
 *
 * Closing it stops both nodes and removes what they left behind.
 */
public interface QdrantCluster : Closeable {
    /** Host of the first node, as reachable from the test process. */
    public val host: String

    /** REST port of the first node, as reachable from the test process. */
    public val restPort: Int

    /** gRPC port of the first node, as reachable from the test process. */
    public val grpcPort: Int

    /** Stops the second node without removing it, leaving any shard that lived only there unreachable. */
    public fun stopSecond()

    public companion object {
        /** Starts both nodes, or skips the calling test when this machine has no way to run them. */
        public fun startOrSkip(image: String = QdrantServer.image): QdrantCluster {
            val binary = QdrantBinary.find(image)
            if (binary != null) return ProcessCluster(binary).start()
            assumeTrue(
                DockerClientFactory.instance().isDockerAvailable,
                "Neither Docker nor a Qdrant binary for $image is available; skipping",
            )
            return ContainerCluster(image).start()
        }
    }
}

private class ContainerCluster(image: String) : QdrantCluster {
    private val network: Network = Network.newNetwork()

    private val first: QdrantContainer = QdrantContainer(image)
        .withNetwork(network)
        .withNetworkAliases(FIRST_ALIAS)
        .withEnv("QDRANT__CLUSTER__ENABLED", "true")
        .withCommand("./qdrant", "--uri", "http://$FIRST_ALIAS:6335")

    private val second: QdrantContainer = QdrantContainer(image)
        .withNetwork(network)
        .withNetworkAliases(SECOND_ALIAS)
        .withEnv("QDRANT__CLUSTER__ENABLED", "true")
        .withCommand(
            "./qdrant",
            "--bootstrap",
            "http://$FIRST_ALIAS:6335",
            "--uri",
            "http://$SECOND_ALIAS:6335",
        )

    /** In order: the second cannot join a peer that is not listening yet. */
    fun start(): ContainerCluster {
        first.start()
        second.start()
        return this
    }

    override val host: String get() = first.host
    override val restPort: Int get() = first.getMappedPort(REST_PORT)
    override val grpcPort: Int get() = first.grpcPort

    /**
     * Stopping rather than pausing: a paused container still holds its TCP connections open, so the
     * surviving peer waits on them instead of deciding the node is gone, and the test would measure a
     * timeout rather than the behaviour it came for.
     */
    override fun stopSecond() {
        if (second.isRunning) second.stop()
    }

    override fun close() {
        runCatching { if (second.isRunning) second.stop() }
        runCatching { if (first.isRunning) first.stop() }
        runCatching { network.close() }
    }

    private companion object {
        const val FIRST_ALIAS = "qdrant-1"
        const val SECOND_ALIAS = "qdrant-2"
        const val REST_PORT = 6333
    }
}

private class ProcessCluster(binary: java.io.File) : QdrantCluster {
    private val firstPeer = QdrantProcess.freePort()
    private val secondPeer = QdrantProcess.freePort()

    private val first = QdrantProcess(
        binary,
        environment = peer(firstPeer),
        arguments = listOf("--uri", "http://127.0.0.1:$firstPeer"),
    )

    private val second = QdrantProcess(
        binary,
        environment = peer(secondPeer),
        arguments = listOf(
            "--bootstrap",
            "http://127.0.0.1:$firstPeer",
            "--uri",
            "http://127.0.0.1:$secondPeer",
        ),
    )

    fun start(): ProcessCluster {
        try {
            first.start()
            second.start()
        } catch (e: IllegalStateException) {
            close()
            throw e
        }
        return this
    }

    override val host: String get() = first.host
    override val restPort: Int get() = first.restPort
    override val grpcPort: Int get() = first.grpcPort

    override fun stopSecond() = second.stop()

    override fun close() {
        runCatching { second.close() }
        runCatching { first.close() }
    }

    private fun peer(port: Int) = mapOf(
        "QDRANT__CLUSTER__ENABLED" to "true",
        "QDRANT__CLUSTER__P2P__PORT" to port.toString(),
    )
}
