package dev.kdrant.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The cluster as the peer that answered sees it: who is in it, and whether its members agree.
 *
 * Everything but [status] is there only on a node that runs in a cluster.
 */
@Serializable
public data class ClusterStatus(
    /** Whether this node is part of a cluster at all. */
    @SerialName("status")
    public val status: ClusterMode,

    /** The peer that answered. */
    @SerialName("peer_id")
    public val peerId: Long? = null,

    /** Every peer this one knows of, itself included, by id. */
    @SerialName("peers")
    public val peers: Map<Long, PeerInfo> = emptyMap(),

    @SerialName("raft_info")
    public val raft: RaftInfo? = null,

    @SerialName("consensus_thread_status")
    public val consensus: ConsensusThread? = null,

    /** Messages this peer could not deliver, by the address they were for. Empty when all is well. */
    @SerialName("message_send_failures")
    public val messageSendFailures: Map<String, MessageSendFailures> = emptyMap(),
)

/** Whether a node runs on its own or in a cluster. */
@Serializable(with = ClusterModeSerializer::class)
public enum class ClusterMode {
    ENABLED,
    DISABLED,

    /** A mode this client version does not recognise. */
    UNKNOWN,
}

internal object ClusterModeSerializer : OpenEnumSerializer<ClusterMode>(
    name = "ClusterMode",
    unknown = ClusterMode.UNKNOWN,
    wire = mapOf(ClusterMode.ENABLED to "enabled", ClusterMode.DISABLED to "disabled"),
)

/** One member of the cluster. */
@Serializable
public data class PeerInfo(
    /** Where the other peers reach it. */
    @SerialName("uri")
    public val uri: String,
)

/** Where a peer stands in the consensus that the cluster's shared state goes through. */
@Serializable
public data class RaftInfo(
    /** Grows by one with each election. */
    @SerialName("term")
    public val term: Long = 0,

    /** Index of the latest operation this peer knows to be agreed on. */
    @SerialName("commit")
    public val commit: Long = 0,

    /** Agreed operations this peer has not applied yet. A number that keeps growing is a peer falling behind. */
    @SerialName("pending_operations")
    public val pendingOperations: Int = 0,

    /** The peer leading this term, or `null` while there is none, when nothing shared can change. */
    @SerialName("leader")
    public val leader: Long? = null,

    @SerialName("role")
    public val role: RaftRole? = null,

    /** Whether this peer has a vote, or only follows. */
    @SerialName("is_voter")
    public val isVoter: Boolean = false,
)

/** What a peer does in the current term. */
@Serializable(with = RaftRoleSerializer::class)
public enum class RaftRole {
    FOLLOWER,
    CANDIDATE,
    LEADER,
    PRE_CANDIDATE,

    /** A role this client version does not recognise. */
    UNKNOWN,
}

internal object RaftRoleSerializer : OpenEnumSerializer<RaftRole>(
    name = "RaftRole",
    unknown = RaftRole.UNKNOWN,
    wire = mapOf(
        RaftRole.FOLLOWER to "Follower",
        RaftRole.CANDIDATE to "Candidate",
        RaftRole.LEADER to "Leader",
        RaftRole.PRE_CANDIDATE to "PreCandidate",
    ),
)

/** Whether the part of a peer that takes part in consensus is running. */
@Serializable
public data class ConsensusThread(
    @SerialName("consensus_thread_status")
    public val state: ConsensusThreadState,

    /** When it was last heard from, as an RFC 3339 timestamp, while it is running. */
    @SerialName("last_update")
    public val lastUpdate: String? = null,

    /** What stopped it, when [state] is [ConsensusThreadState.STOPPED_WITH_ERROR]. */
    @SerialName("err")
    public val error: String? = null,
)

/** State of a [ConsensusThread]. */
@Serializable(with = ConsensusThreadStateSerializer::class)
public enum class ConsensusThreadState {
    WORKING,
    STOPPED,
    STOPPED_WITH_ERROR,

    /** A state this client version does not recognise. */
    UNKNOWN,
}

internal object ConsensusThreadStateSerializer : OpenEnumSerializer<ConsensusThreadState>(
    name = "ConsensusThreadState",
    unknown = ConsensusThreadState.UNKNOWN,
    wire = mapOf(
        ConsensusThreadState.WORKING to "working",
        ConsensusThreadState.STOPPED to "stopped",
        ConsensusThreadState.STOPPED_WITH_ERROR to "stopped_with_err",
    ),
)

/** Messages that did not reach one address. */
@Serializable
public data class MessageSendFailures(
    @SerialName("count")
    public val count: Int = 0,

    @SerialName("latest_error")
    public val latestError: String? = null,

    /** When the latest one happened, as an RFC 3339 timestamp. */
    @SerialName("latest_error_timestamp")
    public val latestErrorTimestamp: String? = null,
)

/** Whether new index builds go to a shared indexing service instead of running on the node itself. */
@Serializable
public data class SharedIndexing(
    /** Whether the node that answered has a service to send builds to. Without one, [enabled] is `false`. */
    @SerialName("configured")
    public val configured: Boolean,

    @SerialName("enabled")
    public val enabled: Boolean,
)

/** What a server says it is. */
@Serializable
public data class ServerVersion(
    @SerialName("title")
    public val title: String,

    /** The version, such as `1.21.0`. */
    @SerialName("version")
    public val version: String,

    /** The commit it was built from, when the build recorded one. */
    @SerialName("commit")
    public val commit: String? = null,
)
