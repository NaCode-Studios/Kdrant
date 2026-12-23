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
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/**
 * Optimization/health status of a collection. Unrecognized values (from a newer server) decode
 * to [UNKNOWN] rather than failing the whole response.
 */
@Serializable(with = CollectionStatusSerializer::class)
public enum class CollectionStatus {
    /** Ready to serve. */
    GREEN,

    /** Optimization in progress. */
    YELLOW,

    /** Optimization pending. */
    GREY,

    /** An unrecoverable error occurred. */
    RED,

    /** A status value this client version does not recognize. */
    UNKNOWN,
}

internal object CollectionStatusSerializer : KSerializer<CollectionStatus> {
    private val byWire = mapOf(
        "green" to CollectionStatus.GREEN,
        "yellow" to CollectionStatus.YELLOW,
        "grey" to CollectionStatus.GREY,
        "red" to CollectionStatus.RED,
    )
    private val toWire = byWire.entries.associate { (wire, status) -> status to wire }

    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("dev.kdrant.model.CollectionStatus", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: CollectionStatus) {
        encoder.encodeString(toWire[value] ?: "unknown")
    }

    override fun deserialize(decoder: Decoder): CollectionStatus =
        byWire[decoder.decodeString()] ?: CollectionStatus.UNKNOWN
}

/** Summary of a collection returned by `getCollection`. */
@Serializable
public data class CollectionInfo(
    @SerialName("status")
    public val status: CollectionStatus = CollectionStatus.UNKNOWN,

    @SerialName("points_count")
    public val pointsCount: Long? = null,

    @SerialName("indexed_vectors_count")
    public val indexedVectorsCount: Long? = null,

    @SerialName("segments_count")
    public val segmentsCount: Int? = null,

    /**
     * The collection's stored configuration. This is the read-back that makes a rerunnable bootstrap
     * script able to check what it found rather than assume it — see `ensureCollection`.
     */
    @SerialName("config")
    public val config: CollectionConfig? = null,

    /** The payload field indexes that exist, keyed by field name. */
    @SerialName("payload_schema")
    public val payloadSchema: Map<String, PayloadIndexInfo> = emptyMap(),

    /** Whether background optimization is working, and the error that stopped it when it is not. */
    @SerialName("optimizer_status")
    @Serializable(with = LenientOptimizerStatusSerializer::class)
    public val optimizerStatus: OptimizerStatus? = null,

    /** What the server thinks is wrong with this collection's setup, in its own words. */
    @SerialName("warnings")
    public val warnings: List<CollectionWarning> = emptyList(),

    /** Updates accepted and not applied yet. */
    @SerialName("update_queue")
    public val updateQueue: UpdateQueueInfo? = null,

    /**
     * When the collection was created, as RFC 3339 text. Qdrant 1.20 and later, and `null` for a
     * collection older than that.
     */
    @SerialName("created_at")
    public val createdAt: String? = null,
)

/** State of the optimizer, which merges segments and builds indexes in the background. */
@Serializable(with = OptimizerStatusSerializer::class)
public data class OptimizerStatus(
    public val ok: Boolean,
    /** Why it stopped. `null` when [ok]. */
    public val error: String? = null,
)

/** The word `"ok"`, or an object holding the error. */
internal object OptimizerStatusSerializer : KSerializer<OptimizerStatus> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("dev.kdrant.model.OptimizerStatus", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: OptimizerStatus) {
        val json = encoder as? JsonEncoder
            ?: throw SerializationException("OptimizerStatus can only be serialized to JSON")
        json.encodeJsonElement(
            if (value.ok) JsonPrimitive("ok") else JsonObject(mapOf("error" to JsonPrimitive(value.error.orEmpty()))),
        )
    }

    override fun deserialize(decoder: Decoder): OptimizerStatus {
        val json = decoder as? JsonDecoder
            ?: throw SerializationException("OptimizerStatus can only be deserialized from JSON")
        val element = json.decodeJsonElement()
        return when {
            element is JsonPrimitive && element.content == "ok" -> OptimizerStatus(ok = true)
            element is JsonObject && "error" in element ->
                OptimizerStatus(ok = false, error = element.getValue("error").jsonPrimitive.content)
            else -> throw SerializationException("unknown optimizer status: $element")
        }
    }
}

/** Something about a collection's setup the server advises against. */
@Serializable
public data class CollectionWarning(
    @SerialName("message")
    public val message: String,
)

/** How far a collection's updates are behind the requests that asked for them. */
@Serializable
public data class UpdateQueueInfo(
    /** Operations waiting to be applied. */
    @SerialName("length")
    public val length: Long = 0,

    /** Points written and held back from search until they are indexed. See [OptimizersConfig.preventUnoptimized]. */
    @SerialName("deferred_points")
    public val deferredPoints: Long? = null,
)

/**
 * A collection's stored configuration, as returned by `getCollection`.
 *
 * A section is `null` when the collection has none, and also when a newer server sent it in a shape this
 * client version cannot read. The rest of the configuration is unaffected either way.
 */
@Serializable
public data class CollectionConfig(
    @SerialName("params")
    public val params: CollectionParams? = null,

    @SerialName("hnsw_config")
    @Serializable(with = LenientHnswConfigSerializer::class)
    public val hnswConfig: HnswConfig? = null,

    @SerialName("optimizer_config")
    @Serializable(with = LenientOptimizersConfigSerializer::class)
    public val optimizersConfig: OptimizersConfig? = null,

    @SerialName("wal_config")
    @Serializable(with = LenientWalConfigSerializer::class)
    public val walConfig: WalConfig? = null,

    @SerialName("quantization_config")
    @Serializable(with = LenientQuantizationConfigSerializer::class)
    public val quantizationConfig: QuantizationConfig? = null,

    @SerialName("strict_mode_config")
    @Serializable(with = LenientStrictModeConfigSerializer::class)
    public val strictModeConfig: StrictModeConfig? = null,

    /** The application's own notes about the collection. Qdrant stores them and reads nothing into them. */
    @SerialName("metadata")
    public val metadata: JsonObject? = null,

    /** `null` stands for [RescoringStrategy.AUTO], which the server leaves out. */
    @SerialName("rescoring_strategy")
    public val rescoringStrategy: RescoringStrategy? = null,
)

/** The vector and sharding parameters a collection was created with. */
@Serializable
public data class CollectionParams(
    @SerialName("vectors")
    public val vectors: VectorsConfig? = null,

    @SerialName("sparse_vectors")
    public val sparseVectors: Map<String, SparseVectorParams>? = null,

    @SerialName("shard_number")
    public val shardNumber: Int? = null,

    @SerialName("replication_factor")
    public val replicationFactor: Int? = null,

    @SerialName("write_consistency_factor")
    public val writeConsistencyFactor: Int? = null,

    @SerialName("on_disk_payload")
    public val onDiskPayload: Boolean? = null,

    /** Payload-storage placement returned by Qdrant 1.19+. */
    @SerialName("payload")
    public val payload: PayloadStorageParams? = null,

    /** How points are assigned to shards. `null` stands for [ShardingMethod.AUTO]. */
    @SerialName("sharding_method")
    public val shardingMethod: ShardingMethod? = null,

    /** Extra replicas every read is also sent to. See [CollectionParamsDiff.readFanOutFactor]. */
    @SerialName("read_fan_out_factor")
    public val readFanOutFactor: Int? = null,

    /** How long a read waits before trying another replica, in milliseconds. */
    @SerialName("read_fan_out_delay_ms")
    public val readFanOutDelayMs: Long? = null,

    /** Id-tracker placement returned by Qdrant 1.19.2+. */
    @SerialName("id_tracker")
    public val idTracker: IdTrackerParams? = null,
)

/** What kind of index exists on a payload field, and how many points it covers. */
@Serializable
public data class PayloadIndexInfo(
    /**
     * The index type's wire name (`keyword`, `integer`, ...). Kept as a string so an index type added
     * by a newer Qdrant cannot fail the whole `getCollection` response; use [schemaType] for the
     * typed form.
     */
    @SerialName("data_type")
    public val dataType: String? = null,

    @SerialName("points")
    public val points: Long? = null,

    /** What the index was built with. `null` when it was built from its type alone. */
    @SerialName("params")
    @Serializable(with = LenientPayloadIndexParamsSerializer::class)
    public val params: PayloadIndexParams? = null,
) {
    /** [dataType] as a [PayloadSchemaType], or `null` if this client version does not know the type. */
    public val schemaType: PayloadSchemaType?
        get() = PayloadSchemaType.entries.firstOrNull { it.name.equals(dataType, ignoreCase = true) }
}
