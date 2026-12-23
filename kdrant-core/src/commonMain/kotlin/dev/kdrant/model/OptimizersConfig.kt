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
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive

/**
 * Optimizer tuning for a collection. All fields are optional; on create, omitted ones use Qdrant's
 * defaults; on update, omitted ones keep the current value.
 */
@Serializable
public data class OptimizersConfig(
    /** Target number of segments the optimizer keeps. */
    @SerialName("default_segment_number")
    @Serializable(with = SaturatingIntSerializer::class)
    public val defaultSegmentNumber: Int? = null,

    /** Number of vectors in a segment before a vector index is built (0 disables ANN). */
    @SerialName("indexing_threshold")
    @Serializable(with = SaturatingIntSerializer::class)
    public val indexingThreshold: Int? = null,

    /** Number of vectors in a segment before it is memory-mapped to disk. */
    @SerialName("memmap_threshold")
    @Serializable(with = SaturatingIntSerializer::class)
    public val memmapThreshold: Int? = null,

    @SerialName("flush_interval_sec")
    @Serializable(with = SaturatingIntSerializer::class)
    public val flushIntervalSec: Int? = null,

    /**
     * Threads that run optimizations, per shard. Zero stops them, and [AUTO_THREADS] hands the choice
     * back to the server on a collection where it was fixed earlier.
     */
    @SerialName("max_optimization_threads")
    @Serializable(with = OptimizationThreadsSerializer::class)
    public val maxOptimizationThreads: Int? = null,

    @SerialName("deleted_threshold")
    public val deletedThreshold: Double? = null,

    @SerialName("vacuum_min_vector_number")
    @Serializable(with = SaturatingIntSerializer::class)
    public val vacuumMinVectorNumber: Int? = null,

    @SerialName("max_segment_size")
    @Serializable(with = SaturatingIntSerializer::class)
    public val maxSegmentSize: Int? = null,

    /**
     * Hold new points back from search until they are indexed, instead of letting a large segment be
     * scanned. The points held back are counted by [UpdateQueueInfo.deferredPoints].
     */
    @SerialName("prevent_unoptimized")
    public val preventUnoptimized: Boolean? = null,
) {
    public companion object {
        /** For [maxOptimizationThreads]: let the server choose, which is what it does when nothing is set. */
        public const val AUTO_THREADS: Int = -1
    }
}

/** Writes [OptimizersConfig.AUTO_THREADS] as the word Qdrant uses for it, and any other value as a number. */
internal object OptimizationThreadsSerializer : KSerializer<Int> {

    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("dev.kdrant.model.OptimizationThreads", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Int) {
        if (value == OptimizersConfig.AUTO_THREADS) encoder.encodeString(AUTO) else encoder.encodeInt(value)
    }

    override fun deserialize(decoder: Decoder): Int {
        val json = decoder as? JsonDecoder ?: return decoder.decodeInt()
        val primitive = json.decodeJsonElement() as? JsonPrimitive
        return when {
            primitive == null -> throw SerializationException("expected a thread count or \"auto\"")
            primitive.content == AUTO -> OptimizersConfig.AUTO_THREADS
            else -> json.json.decodeFromJsonElement(SaturatingIntSerializer, primitive)
        }
    }

    private const val AUTO = "auto"
}
