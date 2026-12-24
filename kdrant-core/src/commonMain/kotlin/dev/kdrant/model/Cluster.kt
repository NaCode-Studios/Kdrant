package dev.kdrant.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * A user-defined sharding key: either a name or a number, the two forms Qdrant accepts.
 *
 * Custom sharding lets a collection be partitioned on something the application knows about, a region
 * or a tenant, so a query that only concerns one of them touches one shard instead of all of them.
 */
@Serializable(with = ShardKeySerializer::class)
public sealed interface ShardKey {

    /** A named key, e.g. `region_1`. */
    public data class Name(public val value: String) : ShardKey

    /** A numeric key. */
    public data class Num(public val value: ULong) : ShardKey

    public companion object {
        public fun of(value: String): ShardKey = Name(value)
        public fun of(value: ULong): ShardKey = Num(value)
        public fun of(value: Long): ShardKey {
            require(value >= 0) { "a numeric shard key must be >= 0, was $value" }
            return Num(value.toULong())
        }
    }
}

internal object ShardKeySerializer : KSerializer<ShardKey> {

    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("dev.kdrant.model.ShardKey", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: ShardKey) {
        val json = encoder as? JsonEncoder ?: throw SerializationException("ShardKey requires JSON")
        json.encodeJsonElement(
            when (value) {
                is ShardKey.Name -> JsonPrimitive(value.value)
                is ShardKey.Num -> JsonPrimitive(value.value)
            },
        )
    }

    override fun deserialize(decoder: Decoder): ShardKey {
        val json = decoder as? JsonDecoder ?: throw SerializationException("ShardKey requires JSON")
        val element = json.decodeJsonElement() as? JsonPrimitive
            ?: throw SerializationException("a shard key is a string or a number, got an object or array")
        return if (element.isString) ShardKey.Name(element.content) else ShardKey.Num(shardNumber(element))
    }

    private fun shardNumber(element: JsonPrimitive): ULong =
        element.longOrNull?.takeIf { it >= 0 }?.toULong()
            ?: element.content.toULongOrNull()
            ?: throw SerializationException(
                "a numeric shard key must be a non-negative integer, got ${element.content}",
            )
}

/**
 * State of one shard within a replica set. An unrecognized state from a newer server decodes to
 * [UNKNOWN] rather than failing the whole cluster-info response.
 */
@Serializable(with = ReplicaStateSerializer::class)
public enum class ReplicaState {
    ACTIVE,
    DEAD,
    PARTIAL,
    INITIALIZING,
    LISTENER,
    PARTIAL_SNAPSHOT,
    RECOVERY,
    RESHARDING,
    RESHARDING_SCALE_DOWN,
    ACTIVE_READ,
    MANUAL_RECOVERY,

    /** A state this client version does not recognize. */
    UNKNOWN,
}

internal object ReplicaStateSerializer : KSerializer<ReplicaState> {
    private val byWire = mapOf(
        "Active" to ReplicaState.ACTIVE,
        "Dead" to ReplicaState.DEAD,
        "Partial" to ReplicaState.PARTIAL,
        "Initializing" to ReplicaState.INITIALIZING,
        "Listener" to ReplicaState.LISTENER,
        "PartialSnapshot" to ReplicaState.PARTIAL_SNAPSHOT,
        "Recovery" to ReplicaState.RECOVERY,
        "Resharding" to ReplicaState.RESHARDING,
        "ReshardingScaleDown" to ReplicaState.RESHARDING_SCALE_DOWN,
        "ActiveRead" to ReplicaState.ACTIVE_READ,
        "ManualRecovery" to ReplicaState.MANUAL_RECOVERY,
    )
    private val toWire = byWire.entries.associate { (wire, state) -> state to wire }

    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("dev.kdrant.model.ReplicaState", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: ReplicaState) {
        encoder.encodeString(toWire[value] ?: "Unknown")
    }

    override fun deserialize(decoder: Decoder): ReplicaState =
        byWire[decoder.decodeString()] ?: ReplicaState.UNKNOWN
}

/** A shard served by the node that answered the request. */
@Serializable
public data class LocalShardInfo(
    @SerialName("shard_id") public val shardId: Int,
    @SerialName("shard_key") public val shardKey: ShardKey? = null,
    @SerialName("points_count") public val pointsCount: Long = 0,
    @SerialName("state") public val state: ReplicaState = ReplicaState.UNKNOWN,
)

/** A shard served by another peer. */
@Serializable
public data class RemoteShardInfo(
    @SerialName("shard_id") public val shardId: Int,
    @SerialName("shard_key") public val shardKey: ShardKey? = null,
    @SerialName("peer_id") public val peerId: Long,
    @SerialName("state") public val state: ReplicaState = ReplicaState.UNKNOWN,
)

/** A shard transfer in progress. [sync] distinguishes replicating a shard from moving it. */
@Serializable
public data class ShardTransferInfo(
    @SerialName("shard_id") public val shardId: Int,
    @SerialName("to_shard_id") public val toShardId: Int? = null,
    @SerialName("from") public val from: Long,
    @SerialName("to") public val to: Long,
    @SerialName("sync") public val sync: Boolean = false,
    /** How the data travels, or `null` when the server did not say. The gRPC engine never says. */
    @SerialName("method") public val method: ShardTransferMethod? = null,
    /** Progress in the server's words, from a peer that takes part in the transfer. */
    @SerialName("comment") public val comment: String? = null,
)

/** How a shard's data gets from one peer to another. */
@Serializable(with = ShardTransferMethodSerializer::class)
public enum class ShardTransferMethod {
    /** Point by point. Works between any two versions and rebuilds the index on arrival. */
    STREAM_RECORDS,

    /** As a snapshot, index included. */
    SNAPSHOT,

    /** Only what the target missed. For a replica that was away for a short time. */
    WAL_DELTA,

    /** Point by point into another shard. The server picks it while resharding. */
    RESHARDING_STREAM_RECORDS,

    /** A method this client version does not recognise. Only ever read, never sent. */
    UNKNOWN,
}

internal object ShardTransferMethodSerializer : OpenEnumSerializer<ShardTransferMethod>(
    name = "ShardTransferMethod",
    unknown = ShardTransferMethod.UNKNOWN,
    wire = mapOf(
        ShardTransferMethod.STREAM_RECORDS to "stream_records",
        ShardTransferMethod.SNAPSHOT to "snapshot",
        ShardTransferMethod.WAL_DELTA to "wal_delta",
        ShardTransferMethod.RESHARDING_STREAM_RECORDS to "resharding_stream_records",
    ),
)

/** A change in the number of shards that is in progress. */
@Serializable
public data class ReshardingInfo(
    @SerialName("direction") public val direction: ReshardingDirection,
    /** The shard being added or removed. */
    @SerialName("shard_id") public val shardId: Int,
    @SerialName("peer_id") public val peerId: Long,
    @SerialName("shard_key") public val shardKey: ShardKey? = null,
)

/** Whether resharding adds a shard or removes one. */
@Serializable(with = ReshardingDirectionSerializer::class)
public enum class ReshardingDirection {
    /** Add a shard. */
    UP,

    /** Remove a shard. */
    DOWN,

    /** A direction this client version does not recognise. Only ever read, never sent. */
    UNKNOWN,
}

internal object ReshardingDirectionSerializer : OpenEnumSerializer<ReshardingDirection>(
    name = "ReshardingDirection",
    unknown = ReshardingDirection.UNKNOWN,
    wire = mapOf(ReshardingDirection.UP to "up", ReshardingDirection.DOWN to "down"),
)

/** How a collection's shards are distributed right now, as the answering peer sees it. */
@Serializable
public data class CollectionClusterInfo(
    @SerialName("peer_id") public val peerId: Long,
    @SerialName("shard_count") public val shardCount: Int = 0,
    @SerialName("local_shards") public val localShards: List<LocalShardInfo> = emptyList(),
    @SerialName("remote_shards") public val remoteShards: List<RemoteShardInfo> = emptyList(),
    @SerialName("shard_transfers") public val shardTransfers: List<ShardTransferInfo> = emptyList(),
    @SerialName("resharding_operations") public val reshardingOperations: List<ReshardingInfo> = emptyList(),
)

/**
 * A change to a collection's shard placement, applied through `POST /collections/{name}/cluster`.
 *
 * These move data between peers, so they are asynchronous: the request is accepted and the transfer
 * shows up in [CollectionClusterInfo.shardTransfers] until it finishes.
 *
 * Request-only, like [Condition]: Qdrant never returns one.
 */
@Serializable(with = ClusterOperationSerializer::class)
public sealed interface ClusterOperation {

    /** Move a shard to another peer, removing it from the source. */
    public data class MoveShard(
        public val shardId: Int,
        public val fromPeerId: Long,
        public val toPeerId: Long,
        /** How the data travels. `null` leaves the choice to the server. */
        public val method: ShardTransferMethod? = null,
    ) : ClusterOperation

    /** Copy a shard to another peer, keeping the source: this is how a replica is added. */
    public data class ReplicateShard(
        public val shardId: Int,
        public val fromPeerId: Long,
        public val toPeerId: Long,
        /** How the data travels. `null` leaves the choice to the server. */
        public val method: ShardTransferMethod? = null,
    ) : ClusterOperation

    /** Abort a transfer that is in progress. */
    public data class AbortTransfer(
        public val shardId: Int,
        public val fromPeerId: Long,
        public val toPeerId: Long,
    ) : ClusterOperation

    /** Drop a replica of [shardId] from [peerId]. */
    public data class DropReplica(
        public val shardId: Int,
        public val peerId: Long,
    ) : ClusterOperation

    /** Start a transfer over, usually to change its [method]. */
    public data class RestartTransfer(
        public val shardId: Int,
        public val fromPeerId: Long,
        public val toPeerId: Long,
        public val method: ShardTransferMethod,
    ) : ClusterOperation

    /**
     * Copy the points matching [filter], or all of them, from one shard key to another.
     *
     * It is how a tenant leaves a shared shard for one of its own, with [ShardKeySelector.WithFallback]
     * keeping its requests answered during the move.
     */
    public data class ReplicatePoints(
        public val fromShardKey: ShardKey,
        public val toShardKey: ShardKey,
        public val filter: Filter? = null,
    ) : ClusterOperation

    /**
     * Add or remove one shard and spread the points again. REST only, and Qdrant Cloud only: a server you
     * run yourself refuses it.
     *
     * @property peerId where the new shard goes, or which peer gives one up. The server picks when null.
     * @property shardKey the shard key to do it for, on a collection with custom sharding.
     */
    public data class StartResharding(
        public val direction: ReshardingDirection,
        public val peerId: Long? = null,
        public val shardKey: ShardKey? = null,
    ) : ClusterOperation

    /** Give up a resharding in progress and return to the shards there were. REST only. */
    public data object AbortResharding : ClusterOperation
}

internal object ClusterOperationSerializer : KSerializer<ClusterOperation> {

    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("dev.kdrant.model.ClusterOperation", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: ClusterOperation) {
        val json = encoder as? JsonEncoder ?: throw SerializationException("ClusterOperation requires JSON")
        json.encodeJsonElement(
            buildJsonObject {
                when (value) {
                    is ClusterOperation.MoveShard -> putJsonObject("move_shard") {
                        transfer(value.shardId, value.fromPeerId, value.toPeerId, value.method)
                    }
                    is ClusterOperation.ReplicateShard -> putJsonObject("replicate_shard") {
                        transfer(value.shardId, value.fromPeerId, value.toPeerId, value.method)
                    }
                    is ClusterOperation.AbortTransfer -> putJsonObject("abort_transfer") {
                        transfer(value.shardId, value.fromPeerId, value.toPeerId, method = null)
                    }
                    is ClusterOperation.RestartTransfer -> putJsonObject("restart_transfer") {
                        transfer(value.shardId, value.fromPeerId, value.toPeerId, value.method)
                    }
                    is ClusterOperation.DropReplica -> putJsonObject("drop_replica") {
                        put("shard_id", JsonPrimitive(value.shardId))
                        put("peer_id", JsonPrimitive(value.peerId))
                    }
                    is ClusterOperation.ReplicatePoints -> putJsonObject("replicate_points") {
                        put("from_shard_key", json.json.encodeToJsonElement(ShardKeySerializer, value.fromShardKey))
                        put("to_shard_key", json.json.encodeToJsonElement(ShardKeySerializer, value.toShardKey))
                        value.filter?.let { put("filter", json.json.encodeToJsonElement(Filter.serializer(), it)) }
                    }
                    is ClusterOperation.StartResharding -> putJsonObject("start_resharding") {
                        put(
                            "direction",
                            json.json.encodeToJsonElement(ReshardingDirectionSerializer, value.direction),
                        )
                        value.peerId?.let { put("peer_id", JsonPrimitive(it)) }
                        value.shardKey?.let {
                            put("shard_key", json.json.encodeToJsonElement(ShardKeySerializer, it))
                        }
                    }
                    ClusterOperation.AbortResharding -> putJsonObject("abort_resharding") {}
                }
            },
        )
    }

    private fun JsonObjectBuilder.transfer(shardId: Int, from: Long, to: Long, method: ShardTransferMethod?) {
        put("shard_id", JsonPrimitive(shardId))
        put("from_peer_id", JsonPrimitive(from))
        put("to_peer_id", JsonPrimitive(to))
        method?.let { put("method", Json.encodeToJsonElement(ShardTransferMethodSerializer, it)) }
    }

    override fun deserialize(decoder: Decoder): ClusterOperation =
        throw SerializationException("cluster operations are request-only; Qdrant never returns one")
}

/** Request body for `PUT /collections/{name}/shards`. */
@Serializable
public data class CreateShardKeyRequest(
    @SerialName("shard_key") public val shardKey: ShardKey,
    @SerialName("shards_number") public val shardsNumber: Int? = null,
    @SerialName("replication_factor") public val replicationFactor: Int? = null,
    @SerialName("placement") public val placement: List<Long>? = null,
    /**
     * State the new shards start in. `null` takes them through [ReplicaState.INITIALIZING] to
     * [ReplicaState.ACTIVE]. [ReplicaState.PARTIAL] keeps them out of reads until
     * [ClusterOperation.ReplicatePoints] has filled them.
     */
    @SerialName("initial_state") public val initialState: ReplicaState? = null,
)
