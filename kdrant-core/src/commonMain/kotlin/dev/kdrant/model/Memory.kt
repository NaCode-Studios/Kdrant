package dev.kdrant.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * How a Qdrant component is placed in memory. Data is always persisted on disk; this controls
 * preloading and eviction only. When set with a legacy `on_disk` flag, this value wins.
 */
@Serializable(with = MemorySerializer::class)
public enum class Memory {
    /** Load lazily and cache with use. Best for large or rarely queried components. */
    COLD,

    /** Preload into the OS page cache, but allow eviction under memory pressure. */
    CACHED,

    /** Keep resident and never evict. Not supported for dense-vector or payload storage. */
    PINNED,

    /** A placement this client version does not recognise. Only ever read, never sent. */
    UNKNOWN,
}

internal object MemorySerializer : OpenEnumSerializer<Memory>(
    name = "Memory",
    unknown = Memory.UNKNOWN,
    wire = mapOf(
        Memory.COLD to "cold",
        Memory.CACHED to "cached",
        Memory.PINNED to "pinned",
    ),
)

/** Configuration for the collection's payload storage. */
@Serializable
public data class PayloadStorageParams(
    /** Memory placement of payload values; overrides [CreateCollectionRequest.onDiskPayload]. */
    @SerialName("memory")
    public val memory: Memory? = null,
)
