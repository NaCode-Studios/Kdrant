package dev.kdrant.model

import dev.kdrant.dsl.requireConditions
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Choices that belong to a request rather than to what it asks for: how long it may take, which replicas
 * have to agree, and which shards it concerns.
 *
 * They are set on a view of the client instead of on every method, because they come from where the call
 * is made and not from the call: a page that must see its own writes, a tenant that lives in one shard, a
 * request with little time left.
 *
 * ```kotlin
 * val eu = qdrant.withOptions(RequestOptions(shardKey = ShardKeySelector.of(ShardKey.of("eu"))))
 * eu.upsert("docs") { point(1) { vector(0.1f, 0.2f) } }
 * eu.count("docs")
 * ```
 *
 * An option a request has no use for is left out of it: a consistency means nothing to a write. A value
 * set on the request itself, such as `shardKey` in a search, wins over the one here.
 */
public data class RequestOptions(
    /**
     * How long the request may take, instead of the client's own request timeout. Qdrant is told as well,
     * so it stops working on an answer nobody is waiting for. It counts in whole seconds, so it gets this
     * value rounded up.
     */
    public val timeout: Duration? = null,

    /** How many replicas a read asks, and what it makes of their answers. */
    public val consistency: ReadConsistency? = null,

    /** How strictly a write is ordered against others on the same points. */
    public val ordering: WriteOrdering? = null,

    /** Which shards to read or write, on a collection with custom sharding. */
    public val shardKey: ShardKeySelector? = null,
) {
    init {
        timeout?.let { require(it.isPositive()) { "timeout must be positive, was $it" } }
    }

    /** These options, with [other]'s in place of each one [other] sets. */
    public operator fun plus(other: RequestOptions): RequestOptions = RequestOptions(
        timeout = other.timeout ?: timeout,
        consistency = other.consistency ?: consistency,
        ordering = other.ordering ?: ordering,
        shardKey = other.shardKey ?: shardKey,
    )

    /** [timeout] in the unit Qdrant takes, rounded up so that it never becomes zero or less than was asked. */
    public val timeoutSeconds: Int?
        get() = timeout?.let {
            val whole = it.inWholeSeconds
            val seconds = if (it > whole.seconds) whole + 1 else whole
            seconds.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }
}

/**
 * How many replicas a read consults. The server's default is one, which is the fastest and can return a
 * point as it was before the latest write reached that replica.
 */
public sealed interface ReadConsistency {

    /** Ask this many replicas and return what all of them have. */
    public data class Factor(public val replicas: Int) : ReadConsistency {
        init {
            require(replicas >= 1) { "replicas must be >= 1, was $replicas" }
        }
    }

    /** Ask more than half of the replicas and return what all of those have. */
    public data object Majority : ReadConsistency

    /** Ask every replica and return what more than half of them have. */
    public data object Quorum : ReadConsistency

    /** Ask every replica and return what all of them have. Fails while one is down. */
    public data object All : ReadConsistency
}

/** How strictly a write is ordered against others on the same points. */
public enum class WriteOrdering {
    /** Any replica takes the write, and concurrent ones may be reordered. The fastest, and the default. */
    WEAK,

    /** One replica, chosen as leader, orders the writes. Can be inconsistent briefly while it changes. */
    MEDIUM,

    /** The shard's permanent leader orders the writes. Fails while that one node is down. */
    STRONG,
}

/** Which shards a request concerns, on a collection with [ShardingMethod.CUSTOM]. */
public sealed interface ShardKeySelector {

    /** The shards holding any of [keys]. A write goes to all of them. */
    public data class Keys(public val keys: List<ShardKey>) : ShardKeySelector {
        init {
            require(keys.isNotEmpty()) { "name at least one shard key, or set none to use every shard" }
        }
    }

    /**
     * The shards holding [target], and those holding [fallback] while [target] is not there yet.
     *
     * It serves tenants that start together in one shared shard and move to their own when they grow: the
     * request names the tenant from the first day and keeps working before, during and after the move.
     */
    public data class WithFallback(
        public val target: ShardKey,
        public val fallback: ShardKey,
    ) : ShardKeySelector

    public companion object {
        public fun of(vararg keys: ShardKey): ShardKeySelector = Keys(keys.toList())
    }
}

/** Which points an upsert may touch. Without one it inserts what is new and replaces what exists. */
public data class UpsertCondition(
    /** Whether to insert, update or both. `null` is both, which is [UpdateMode.UPSERT]. */
    public val mode: UpdateMode? = null,

    /**
     * Replace an existing point only when it matches this filter, and leave it as it is otherwise. Points
     * that do not exist yet are inserted either way, unless [mode] says not to.
     */
    public val filter: Filter? = null,
) {
    init {
        filter?.requireConditions("the filter of a conditional upsert")
    }
}

/** What an upsert may do with each point. */
public enum class UpdateMode {
    /** Insert the points that are new and replace the ones that exist. The default. */
    UPSERT,

    /** Insert the points that are new and leave the ones that exist as they are. */
    INSERT_ONLY,

    /** Replace the points that exist and drop the ones that are new. */
    UPDATE_ONLY,
}
