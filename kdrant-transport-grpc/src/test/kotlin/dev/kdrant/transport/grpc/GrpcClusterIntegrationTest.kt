package dev.kdrant.transport.grpc

import dev.kdrant.QdrantClient
import dev.kdrant.testkit.ClusterContract
import dev.kdrant.testkit.QdrantCluster

/** The cluster contract over the gRPC engine. */
class GrpcClusterIntegrationTest : ClusterContract() {
    override fun connect(cluster: QdrantCluster): QdrantClient =
        KdrantGrpc(host = cluster.host, port = cluster.grpcPort)
}
