package dev.kdrant.transport.rest

import dev.kdrant.QdrantClient
import dev.kdrant.testkit.ClusterContract
import dev.kdrant.testkit.QdrantCluster

/** The cluster contract over the REST engine. */
class RestClusterIntegrationTest : ClusterContract() {
    override fun connect(cluster: QdrantCluster): QdrantClient =
        Kdrant(host = cluster.host, port = cluster.restPort)
}
