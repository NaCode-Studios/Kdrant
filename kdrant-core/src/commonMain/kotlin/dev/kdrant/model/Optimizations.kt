package dev.kdrant.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * What the optimizers of a collection are doing: the difference between a collection that is yellow and
 * nearly done, and one that is yellow and has hours to go.
 */
@Serializable
public data class CollectionOptimizations(
    @SerialName("summary")
    public val summary: OptimizationsSummary,

    @SerialName("running")
    public val running: List<Optimization> = emptyList(),

    /** Estimated, and only when asked for with [OptimizationDetail.QUEUED]. */
    @SerialName("queued")
    public val queued: List<PendingOptimization>? = null,

    /** Only when asked for with [OptimizationDetail.COMPLETED]. */
    @SerialName("completed")
    public val completed: List<Optimization>? = null,

    /** Segments with nothing left to do. Only when asked for with [OptimizationDetail.IDLE_SEGMENTS]. */
    @SerialName("idle_segments")
    public val idleSegments: List<OptimizationSegment>? = null,
)

/** The parts of [CollectionOptimizations] the server leaves out unless they are asked for. */
public enum class OptimizationDetail {
    QUEUED,
    COMPLETED,
    IDLE_SEGMENTS,
}

/** How much optimization a collection still needs. */
@Serializable
public data class OptimizationsSummary(
    @SerialName("queued_optimizations")
    public val queuedOptimizations: Long = 0,

    @SerialName("queued_segments")
    public val queuedSegments: Long = 0,

    /** Points in segments that are waiting, which is what says how long is left. */
    @SerialName("queued_points")
    public val queuedPoints: Long = 0,

    @SerialName("idle_segments")
    public val idleSegments: Long = 0,
)

/** One optimization, running or finished. */
@Serializable
public data class Optimization(
    /** Also the id of the segment it will leave behind. */
    @SerialName("uuid")
    public val uuid: String,

    /** Which optimizer does it, such as `indexing` or `merge`. */
    @SerialName("optimizer")
    public val optimizer: String,

    @SerialName("status")
    public val status: OptimizationStatus,

    /** The segments it replaces. */
    @SerialName("segments")
    public val segments: List<OptimizationSegment> = emptyList(),

    @SerialName("progress")
    public val progress: OptimizationProgress,
)

/** An optimization that has not started. */
@Serializable
public data class PendingOptimization(
    @SerialName("optimizer")
    public val optimizer: String,

    @SerialName("segments")
    public val segments: List<OptimizationSegment> = emptyList(),
)

/** A segment and how many points it holds. */
@Serializable
public data class OptimizationSegment(
    @SerialName("uuid")
    public val uuid: String,

    @SerialName("points_count")
    public val pointsCount: Long = 0,
)

/** One step of an optimization, with the steps it is made of. */
@Serializable
public data class OptimizationProgress(
    @SerialName("name")
    public val name: String,

    /** RFC 3339 timestamp, or `null` while the step is waiting. */
    @SerialName("started_at")
    public val startedAt: String? = null,

    @SerialName("finished_at")
    public val finishedAt: String? = null,

    @SerialName("duration_sec")
    public val durationSeconds: Double? = null,

    /** Units of work done, on the steps that count them. */
    @SerialName("done")
    public val done: Long? = null,

    @SerialName("total")
    public val total: Long? = null,

    @SerialName("children")
    public val children: List<OptimizationProgress> = emptyList(),
)

/** How an optimization stands. */
@Serializable(with = OptimizationStatusSerializer::class)
public sealed interface OptimizationStatus {

    public data object Running : OptimizationStatus

    public data object Done : OptimizationStatus

    /** Stopped on purpose, usually because the collection changed under it. */
    public data class Cancelled(public val reason: String) : OptimizationStatus

    public data class Failed(public val error: String) : OptimizationStatus

    /** A status this client version does not recognise, as the server wrote it. */
    public data class Unknown(public val raw: String) : OptimizationStatus
}

/** Two words and two single-key objects: `"done"`, `{"cancelled": "..."}`. */
internal object OptimizationStatusSerializer : KSerializer<OptimizationStatus> {

    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("dev.kdrant.model.OptimizationStatus")

    override fun deserialize(decoder: Decoder): OptimizationStatus {
        val json = decoder as? JsonDecoder ?: throw SerializationException("OptimizationStatus requires JSON")
        return when (val element = json.decodeJsonElement()) {
            is JsonPrimitive -> when (element.contentOrNull) {
                "optimizing" -> OptimizationStatus.Running
                "done" -> OptimizationStatus.Done
                else -> OptimizationStatus.Unknown(element.toString())
            }
            is JsonObject -> element.text("cancelled")?.let(OptimizationStatus::Cancelled)
                ?: element.text("error")?.let(OptimizationStatus::Failed)
                ?: OptimizationStatus.Unknown(element.toString())
            else -> OptimizationStatus.Unknown(element.toString())
        }
    }

    private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull

    override fun serialize(encoder: Encoder, value: OptimizationStatus) {
        val json = encoder as? JsonEncoder ?: throw SerializationException("OptimizationStatus requires JSON")
        val element: JsonElement = when (value) {
            OptimizationStatus.Running -> JsonPrimitive("optimizing")
            OptimizationStatus.Done -> JsonPrimitive("done")
            is OptimizationStatus.Cancelled -> JsonObject(mapOf("cancelled" to JsonPrimitive(value.reason)))
            is OptimizationStatus.Failed -> JsonObject(mapOf("error" to JsonPrimitive(value.error)))
            is OptimizationStatus.Unknown -> JsonNull
        }
        json.encodeJsonElement(element)
    }
}
