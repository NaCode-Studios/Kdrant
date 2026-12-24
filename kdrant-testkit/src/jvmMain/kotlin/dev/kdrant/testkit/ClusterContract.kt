package dev.kdrant.testkit

import dev.kdrant.KdrantException
import dev.kdrant.QdrantClient
import dev.kdrant.dsl.filter
import dev.kdrant.model.ClusterOperation
import dev.kdrant.model.CollectionClusterInfo
import dev.kdrant.model.Distance
import dev.kdrant.model.PointId
import dev.kdrant.model.ReadConsistency
import dev.kdrant.model.ReplicaState
import dev.kdrant.model.RequestOptions
import dev.kdrant.model.ShardKey
import dev.kdrant.model.ShardKeySelector
import dev.kdrant.model.ShardTransferMethod
import dev.kdrant.model.ShardingMethod
import dev.kdrant.model.WriteOrdering
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.assertThrows
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/**
 * What the client can do to a cluster that is well: place points by shard key, and move shards about.
 *
 * Every one of these is refused by a node on its own, so nothing short of two peers can say whether the
 * requests do what they ask for. [DegradedClusterContract] is the other half, for a cluster that is not
 * well. Only what both engines carry is here; the rest is in the REST module's own tests.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class ClusterContract {

    private lateinit var cluster: QdrantCluster
    private lateinit var client: QdrantClient

    /** Builds the client under test against the cluster's first node. */
    protected abstract fun connect(cluster: QdrantCluster): QdrantClient

    @BeforeAll
    public fun startCluster() {
        cluster = QdrantCluster.startOrSkip()
        client = connect(cluster)
    }

    @AfterAll
    public fun stopCluster() {
        if (::client.isInitialized) client.close()
        if (::cluster.isInitialized) cluster.close()
    }

    @Test
    public fun `points written under a shard key are read under it, and under no other`(): Unit = runBlocking {
        val name = "by-region"
        val eu = ShardKey.of("eu")
        val us = ShardKey.of("us")
        customSharded(name)
        client.createShardKey(name, eu)
        client.createShardKey(name, us)
        assertEquals(setOf(eu, us), client.listShardKeys(name).toSet())

        client.on(eu).write(name, 1L..3L)
        client.on(us).write(name, 11L..12L)

        assertEquals(3, client.on(eu).count(name))
        assertEquals(2, client.on(us).count(name))
        assertEquals(5, client.withOptions(RequestOptions(shardKey = ShardKeySelector.of(eu, us))).count(name))
        assertEquals(5, client.count(name))
        val hits = client.search(name) { query(1f, 0f); shardKey = us }
        assertEquals(setOf(PointId.num(11), PointId.num(12)), hits.map { it.id }.toSet())
        assertEquals(setOf(us), hits.map { it.shardKey }.toSet())

        client.deleteShardKey(name, us)

        assertEquals(listOf(eu), client.listShardKeys(name))
        assertEquals(3, client.count(name))
    }

    /** The whole life of a tenant that outgrows the shard it shares, seen from requests that never change. */
    @Test
    public fun `a tenant moves out of a shared shard while its requests stay the same`(): Unit = runBlocking {
        val name = "by-tenant"
        val shared = ShardKey.of("shared")
        val acme = ShardKey.of("acme")
        val ofAcme = filter { must { "tenant" eq "acme" } }
        customSharded(name)
        client.createShardKey(name, shared)
        client.on(shared).write(name, 1L..4L, tenant = "other")
        val tenant = client.withOptions(RequestOptions(shardKey = ShardKeySelector.WithFallback(acme, shared)))

        tenant.write(name, 11L..13L, tenant = "acme")
        assertEquals(3, tenant.countOf("acme", name), "the tenant has no shard yet")

        client.createShardKey(name, acme, initialState = ReplicaState.PARTIAL)
        client.updateCollectionCluster(name, ClusterOperation.ReplicatePoints(shared, acme, ofAcme))
        client.waitFor(name, "the tenant's own shard to be active") { info ->
            info.shardTransfers.isEmpty() && info.states(acme).let { it.isNotEmpty() && it.all(::isActive) }
        }

        assertEquals(3, client.on(acme).count(name), "only the tenant's points were to be copied")
        assertEquals(3, tenant.countOf("acme", name))
    }

    @Test
    public fun `a shard is copied, dropped and moved the way it was asked to be`(): Unit = runBlocking {
        val name = "moved"
        client.createCollection(name) { vector { size = 2; distance = Distance.DOT }; shardNumber = 2 }
        client.write(name, 1L..20L)
        val start = client.collectionClusterInfo(name)
        val here = start.peerId
        val there = start.remoteShards.single().peerId
        val shard = start.localShards.single().shardId

        client.updateCollectionCluster(
            name,
            ClusterOperation.ReplicateShard(shard, here, there, ShardTransferMethod.STREAM_RECORDS),
        )
        client.waitFor(name, "a second replica") { it.isSettledOn(shard, setOf(here, there)) }

        client.updateCollectionCluster(name, ClusterOperation.DropReplica(shard, here))
        client.waitFor(name, "the first replica to go") { it.isSettledOn(shard, setOf(there)) }

        client.updateCollectionCluster(
            name,
            ClusterOperation.MoveShard(shard, there, here, ShardTransferMethod.SNAPSHOT),
        )
        client.waitFor(name, "the shard to come back") { it.isSettledOn(shard, setOf(here)) }

        assertEquals(20, client.count(name), "a point was lost on the way")
    }

    /** Neither has anything to act on, so what comes back shows the server understood which transfer was meant. */
    @Test
    public fun `restarting or aborting a transfer that is not running is refused`(): Unit = runBlocking {
        val name = "still"
        client.createCollection(name) { vector { size = 2; distance = Distance.DOT }; shardNumber = 2 }
        val info = client.collectionClusterInfo(name)
        val shard = info.localShards.single().shardId
        val there = info.remoteShards.single().peerId

        for (operation in listOf(
            ClusterOperation.AbortTransfer(shard, info.peerId, there),
            ClusterOperation.RestartTransfer(shard, info.peerId, there, ShardTransferMethod.STREAM_RECORDS),
        )) {
            assertThrows<KdrantException>("$operation") {
                runBlocking { client.updateCollectionCluster(name, operation) }
            }
        }
    }

    @Test
    public fun `a write every replica took is read whichever way it is asked for`(): Unit = runBlocking {
        val name = "replicated"
        client.createCollection(name) {
            vector { size = 2; distance = Distance.DOT }
            shardNumber = 1
            replicationFactor = 2
            writeConsistencyFactor = 2
        }
        for ((index, order) in WriteOrdering.entries.withIndex()) {
            client.withOptions(RequestOptions(ordering = order)).write(name, (index * 2 + 1L)..(index * 2 + 2L))
        }
        val every = listOf(ReadConsistency.Factor(2), ReadConsistency.Majority, ReadConsistency.All)
        for (choice in every) {
            val reader = client.withOptions(RequestOptions(consistency = choice))
            assertEquals(6, reader.retrieve(name, (1L..6L).map(PointId::num)).size, "$choice")
            assertEquals(6, reader.search(name) { query(1f, 0f) }.size, "$choice")
        }
    }

    private suspend fun customSharded(name: String) {
        client.createCollection(name) {
            vector { size = 2; distance = Distance.DOT }
            shardNumber = 1
            shardingMethod = ShardingMethod.CUSTOM
        }
        assertEquals(ShardingMethod.CUSTOM, client.getCollection(name).config?.params?.shardingMethod)
    }

    private fun QdrantClient.on(key: ShardKey) = withOptions(RequestOptions(shardKey = ShardKeySelector.of(key)))

    private suspend fun QdrantClient.write(name: String, ids: LongRange, tenant: String = "none") {
        upsert(name, wait = true) {
            for (id in ids) point(id) { vector(1f, id / 100f); payload("tenant" to tenant) }
        }
    }

    private suspend fun QdrantClient.countOf(tenant: String, name: String) = count(name) { must { "tenant" eq tenant } }

    private fun isActive(state: ReplicaState) = state == ReplicaState.ACTIVE

    private fun CollectionClusterInfo.states(key: ShardKey): List<ReplicaState> =
        localShards.filter { it.shardKey == key }.map { it.state } +
            remoteShards.filter { it.shardKey == key }.map { it.state }

    /** Whether [shard] is served by exactly [peers], with nothing still on its way. */
    private fun CollectionClusterInfo.isSettledOn(shard: Int, peers: Set<Long>): Boolean {
        val active = localShards.filter { it.shardId == shard && isActive(it.state) }.map { peerId } +
            remoteShards.filter { it.shardId == shard && isActive(it.state) }.map { it.peerId }
        return shardTransfers.isEmpty() && active.toSet() == peers
    }

    private suspend fun QdrantClient.waitFor(name: String, what: String, done: (CollectionClusterInfo) -> Boolean) {
        var last: CollectionClusterInfo? = null
        try {
            // Long because of the copy and not of Qdrant: an empty shard is 200 MB of preallocated log, and a busy
            // disk has taken more than half a minute over it.
            withTimeout(2.minutes) {
                while (!done(collectionClusterInfo(name).also { last = it })) delay(100.milliseconds)
            }
        } catch (e: TimeoutCancellationException) {
            throw AssertionError("gave up waiting for $what; the cluster last said $last", e)
        }
    }
}
