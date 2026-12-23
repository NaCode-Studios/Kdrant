package dev.kdrant.transport.rest

import dev.kdrant.QdrantClient
import dev.kdrant.testkit.DegradedClusterContract
import dev.kdrant.testkit.QdrantCluster

/** The degraded-cluster contract over the REST engine. */
class RestDegradedClusterIntegrationTest : DegradedClusterContract() {
    override fun connect(cluster: QdrantCluster): QdrantClient =
        // What is asserted is the exception a refusal becomes. With retries on, the client first waits
        // out the server's 60-second `Retry-After`, which is right in production and proves nothing here.
        Kdrant(host = cluster.host, port = cluster.restPort) { maxRetries = 0 }
}
