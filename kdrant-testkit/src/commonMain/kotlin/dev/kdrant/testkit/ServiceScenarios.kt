package dev.kdrant.testkit

import dev.kdrant.dsl.filter
import dev.kdrant.model.ClusterOperation
import dev.kdrant.model.OptimizationDetail
import dev.kdrant.model.ReplicaState
import dev.kdrant.model.ReshardingDirection
import dev.kdrant.model.ShardKey
import dev.kdrant.model.ShardTransferMethod
import dev.kdrant.model.SnapshotPriority
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList

private val ofAcme = filter { must { "tenant" eq "acme" } }
private val snapshotBytes = flowOf(byteArrayOf(1, 2, 3))

/** The cluster, its shards and what moves them. */
internal fun MutableList<RequestScenario>.cluster() {
    scenario("clusterStatus") { c -> c.clusterStatus() }
    scenario("clusterTelemetry") { c -> c.clusterTelemetry(detailsLevel = 1, timeout = 5) }
    scenario("removePeer") { c -> c.removePeer(7, force = true, timeout = 5) }
    scenario("recoverRaftState") { c -> c.recoverRaftState() }
    scenario("sharedIndexing") { c -> c.sharedIndexing() }
    scenario("setSharedIndexing") { c -> c.setSharedIndexing(enabled = true, wait = true) }
    scenario("collectionClusterInfo") { c -> c.collectionClusterInfo("docs") }
    scenario("listShardKeys") { c -> c.listShardKeys("docs") }
    scenario("deleteShardKeyInTime") { c -> c.deleteShardKey("docs", ShardKey.of("eu-west"), timeout = 5) }
    ReplicaState.entries.sendable().forEach { state ->
        scenario("createShardKey as $state") { c ->
            c.createShardKey("docs", ShardKey.of("eu-west"), timeout = 5, initialState = state)
        }
    }
    clusterOperations().forEach { operation ->
        scenario("updateCollectionCluster $operation") { c ->
            c.updateCollectionCluster("docs", operation, timeout = 5)
        }
    }
}

private fun clusterOperations(): List<ClusterOperation> = buildList {
    ShardTransferMethod.entries.sendable().forEach { add(ClusterOperation.MoveShard(1, 2, 3, it)) }
    add(ClusterOperation.ReplicateShard(1, 2, 3, ShardTransferMethod.SNAPSHOT))
    add(ClusterOperation.RestartTransfer(1, 2, 3, ShardTransferMethod.WAL_DELTA))
    add(ClusterOperation.AbortTransfer(1, 2, 3))
    add(ClusterOperation.DropReplica(1, 2))
    add(
        ClusterOperation.ReplicatePoints(
            ShardKey.of("shared"),
            ShardKey.of("acme"),
            ofAcme,
        ),
    )
    ReshardingDirection.entries.sendable().forEach {
        add(ClusterOperation.StartResharding(it, peerId = 1, shardKey = ShardKey.of("acme")))
    }
    add(ClusterOperation.AbortResharding)
}

/** Aliases, probes, reports and snapshots. */
internal fun MutableList<RequestScenario>.administration() {
    scenario("renameAlias") { c -> c.updateAliases { renameAlias(from = "docs", to = "documents") } }
    scenario("listAliases") { c -> c.listAliases() }
    scenario("listCollectionAliases") { c -> c.listCollectionAliases("docs") }
    scenario("healthz") { c -> c.healthz() }
    scenario("readyz") { c -> c.readyz() }
    scenario("livez") { c -> c.livez() }
    scenario("serverVersion") { c -> c.serverVersion() }
    scenario("quotas") { c -> c.quotas() }
    scenario("telemetry") { c ->
        c.withOptions(everyOption).telemetry(detailsLevel = 3, perCollection = true, anonymize = true)
    }
    scenario("metrics") { c -> c.withOptions(everyOption).metrics(perCollection = true, anonymize = true) }
    scenario("optimizations") { c ->
        c.optimizations("docs", OptimizationDetail.entries.toSet(), completedLimit = 4)
    }
    scenario("listIssues") { c -> c.listIssues() }
    scenario("clearIssues") { c -> c.clearIssues() }
    collectionSnapshots()
    shardSnapshots()
    scenario("createStorageSnapshot") { c -> c.createStorageSnapshot() }
    scenario("listStorageSnapshots") { c -> c.listStorageSnapshots() }
    scenario("deleteStorageSnapshot") { c -> c.deleteStorageSnapshot("s.snapshot") }
    scenario("downloadStorageSnapshot") { c -> c.downloadStorageSnapshot("s.snapshot").toList() }
}

private fun MutableList<RequestScenario>.collectionSnapshots() {
    scenario("createSnapshot") { c -> c.createSnapshot("docs") }
    scenario("listSnapshots") { c -> c.listSnapshots("docs") }
    scenario("deleteSnapshot") { c -> c.deleteSnapshot("docs", "s.snapshot") }
    scenario("downloadSnapshot") { c -> c.downloadSnapshot("docs", "s.snapshot").toList() }
    scenario("uploadSnapshot") { c -> c.uploadSnapshot("docs", snapshotBytes, SnapshotPriority.SNAPSHOT, "00") }
    SnapshotPriority.entries.forEach { choice ->
        scenario("recoverSnapshot, $choice first") { c ->
            c.recoverSnapshot("docs", "https://example.com/s.snapshot", choice, checksum = "00", apiKey = "key")
        }
    }
}

private fun MutableList<RequestScenario>.shardSnapshots() {
    scenario("createShardSnapshot") { c -> c.createShardSnapshot("docs", 0) }
    scenario("listShardSnapshots") { c -> c.listShardSnapshots("docs", 0) }
    scenario("deleteShardSnapshot") { c -> c.deleteShardSnapshot("docs", 0, "s.snapshot") }
    scenario("downloadShardSnapshot") { c -> c.downloadShardSnapshot("docs", 0, "s.snapshot").toList() }
    scenario("downloadShard") { c -> c.downloadShardSnapshot("docs", 0).toList() }
    scenario("uploadShardSnapshot") { c ->
        c.uploadShardSnapshot("docs", 0, snapshotBytes, SnapshotPriority.REPLICA, "00")
    }
    scenario("recoverShardSnapshot") { c ->
        c.recoverShardSnapshot(
            "docs",
            0,
            "https://example.com/s.snapshot",
            SnapshotPriority.REPLICA,
            checksum = "00",
            apiKey = "key",
        )
    }
}
