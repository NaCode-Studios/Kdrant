package dev.kdrant.migrate

import dev.kdrant.KdrantException
import dev.kdrant.QdrantClient
import dev.kdrant.kdrantJson
import dev.kdrant.model.CollectionInfo
import dev.kdrant.model.CreateCollectionRequest
import dev.kdrant.model.NamedVectorConfig
import dev.kdrant.model.PayloadIndexInfo
import dev.kdrant.model.PayloadIndexParams
import dev.kdrant.model.SparseVectorParams
import dev.kdrant.model.UpdateCollectionRequest
import dev.kdrant.model.VectorParams
import dev.kdrant.model.VectorsConfig
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * One setting that is not what the declaration says.
 *
 * @property declared what the declaration asks for.
 * @property live what the collection has, or `null` where it has nothing.
 * @property refusal why [applyPlan] will not change it, or `null` when it will.
 */
public class Difference internal constructor(
    internal val path: List<String>,
    public val declared: JsonElement,
    public val live: JsonElement?,
    public val refusal: String?,
) {
    /** Where the setting is in the declaration: `hnsw_config.m`, `vectors.title.size`, `payload_indexes.lang`. */
    public val setting: String get() = path.filter { it.isNotEmpty() }.joinToString(".")

    override fun toString(): String =
        "$setting: ${live ?: "none"} -> $declared" + refusal?.let { ", refused: $it" }.orEmpty()
}

/**
 * What stands between a collection and its declaration, read from the server when it was made.
 *
 * Nothing is recorded anywhere. The server is the only account of what a collection is, so a plan made
 * after somebody changed the collection by hand is right about that change too.
 *
 * @property exists whether there is a collection at all. When there is not, [differences] is empty and
 *   applying the plan creates it.
 * @property undeclared what the collection has and the declaration does not mention, by the path it would
 *   have there: vectors, quantization and payload indexes. It is reported and never removed.
 */
public class CollectionPlan internal constructor(
    public val collection: String,
    public val declaration: CollectionDeclaration,
    public val exists: Boolean,
    public val differences: List<Difference>,
    public val undeclared: List<String>,
) {
    /** The differences [applyPlan] will remove. */
    public val changes: List<Difference> get() = differences.filter { it.refusal == null }

    /** The differences it will not, each with the reason in [Difference.refusal]. */
    public val refusals: List<Difference> get() = differences.filter { it.refusal != null }

    /** Whether the collection exists and is what the declaration says. */
    public val matches: Boolean get() = exists && differences.isEmpty()
}

/**
 * Compare the collection called [name] with its [declaration], changing nothing.
 *
 * Settings that Qdrant merges one by one are compared one by one. Quantization and payload indexes it
 * replaces whole, so they are compared whole: a declared index that says less than the live one is a
 * difference, because applying it would drop what it does not say.
 *
 * @throws IllegalStateException if the collection has a value this version of Kdrant cannot name, which it
 *   could not compare honestly.
 */
public suspend fun QdrantClient.planCollection(name: String, declaration: CollectionDeclaration): CollectionPlan {
    if (!collectionExists(name)) {
        return CollectionPlan(name, declaration, exists = false, differences = emptyList(), undeclared = emptyList())
    }
    val info = getCollection(name)
    val live = try {
        tree(info.asRequest())
    } catch (e: SerializationException) {
        throw IllegalStateException("$name has a setting this version of Kdrant cannot compare: ${e.message}", e)
    }
    val declared = tree(declaration.config)
    val indexes = declaration.payloadIndexes.mapNotNull { (field, index) ->
        indexDifference(field, index, info.payloadSchema[field])
    }
    return CollectionPlan(
        collection = name,
        declaration = declaration,
        exists = true,
        differences = compare(emptyList(), declared, live) + indexes,
        undeclared = undeclared(declared, live) +
            (info.payloadSchema.keys - declaration.payloadIndexes.keys).map { "$PAYLOAD_INDEXES.$it" },
    )
}

/**
 * Make the changes of a [plan] and read the collection again.
 *
 * The plan that comes back says what is still different: every refusal, and any change the server answered
 * `ok` to without making. Qdrant ignores a setting it is too old for, so that answer alone proves nothing.
 *
 * Each payload index is waited for. On a collection where building one outlasts the client's timeout this
 * throws [KdrantException.Timeout] while the server carries on, and planning again shows what is left.
 */
public suspend fun QdrantClient.applyPlan(plan: CollectionPlan): CollectionPlan {
    val name = plan.collection
    val changes = plan.changes
    if (plan.exists) {
        val added = changes.filter { it.isMissingVector }
        added.forEach { createNamedVector(name, it.path[1], it.newVector(), wait = true) }
        val settings = changes.filter { it.path[0] != PAYLOAD_INDEXES }.mapNotNull { it.patch() }
        if (settings.isNotEmpty()) {
            val body = settings.fold(JsonObject(emptyMap()), ::merge)
            updateCollection(name, kdrantJson.decodeFromJsonElement(UpdateCollectionRequest.serializer(), body))
        }
        changes.filter { it.path[0] == PAYLOAD_INDEXES }.forEach {
            createPayloadIndex(name, it.path[1], plan.declaration.payloadIndexes.getValue(it.path[1]), wait = true)
        }
    } else {
        createCollection(name, plan.declaration.config)
        plan.declaration.payloadIndexes.forEach { (field, index) ->
            createPayloadIndex(name, field, index, wait = true)
        }
    }
    return planCollection(name, plan.declaration)
}

private const val PAYLOAD_INDEXES = "payload_indexes"
private const val VECTORS = "vectors"
private const val SPARSE_VECTORS = "sparse_vectors"
private const val QUANTIZATION = "quantization_config"
private const val METADATA = "metadata"
private const val MEMORY = "memory"

/** What decides how a dense vector is stored, and therefore cannot change under the points that have one. */
private val STORED = setOf("size", "distance", "datatype", "multivector_config")

/** Chosen when a collection is created and fixed from then on. */
private val FIXED = setOf("shard_number", "sharding_method", "wal_config")

/** Settings whose place in an update is one level down from their place in a creation. */
private val COLLECTION_PARAMS =
    setOf("replication_factor", "write_consistency_factor", "on_disk_payload", "payload", "id_tracker")

/** What a setting is when the server does not mention it. */
private val IMPLIED = mapOf(
    "rescoring_strategy" to JsonPrimitive("auto"),
    "sharding_method" to JsonPrimitive("auto"),
    "datatype" to JsonPrimitive("float32"),
    "modifier" to JsonPrimitive("none"),
)

/**
 * The defaults of an index and of a quantization. The server echoes some of them back and leaves others
 * out, and rebuilding an index over the difference would be work for nothing.
 */
private val DEFAULTS = mapOf(
    "always_ram" to JsonPrimitive(false),
    "ascii_folding" to JsonPrimitive(false),
    "bits" to JsonPrimitive("bits4"),
    "enable_hnsw" to JsonPrimitive(true),
    "encoding" to JsonPrimitive("one_bit"),
    "is_principal" to JsonPrimitive(false),
    "is_tenant" to JsonPrimitive(false),
    "lookup" to JsonPrimitive(true),
    "lowercase" to JsonPrimitive(true),
    "on_disk" to JsonPrimitive(false),
    "phrase_matching" to JsonPrimitive(false),
    "prefix" to JsonPrimitive(false),
    "query_encoding" to JsonPrimitive("default"),
    "range" to JsonPrimitive(true),
    "tokenizer" to JsonPrimitive("word"),
)

/** The live collection as the request that would create it, so that both sides have one shape. */
private fun CollectionInfo.asRequest(): CreateCollectionRequest {
    val params = config?.params
    return CreateCollectionRequest(
        vectors = params?.vectors,
        sparseVectors = params?.sparseVectors,
        hnswConfig = config?.hnswConfig,
        onDiskPayload = params?.onDiskPayload,
        shardNumber = params?.shardNumber,
        replicationFactor = params?.replicationFactor,
        optimizersConfig = config?.optimizersConfig,
        quantizationConfig = config?.quantizationConfig,
        strictModeConfig = config?.strictModeConfig,
        payload = params?.payload,
        shardingMethod = params?.shardingMethod,
        writeConsistencyFactor = params?.writeConsistencyFactor,
        walConfig = config?.walConfig,
        metadata = config?.metadata,
        idTracker = params?.idTracker,
        rescoringStrategy = config?.rescoringStrategy,
    )
}

/** The request as JSON, with an unnamed vector under the empty name Qdrant itself uses for it. */
private fun tree(request: CreateCollectionRequest): JsonObject {
    val single = request.vectors as? VectorsConfig.Single
    val named = if (single == null) request else request.copy(vectors = VectorsConfig.Named(mapOf("" to single.params)))
    return kdrantJson.encodeToJsonElement(CreateCollectionRequest.serializer(), named) as JsonObject
}

private fun compare(path: List<String>, declared: JsonObject, live: JsonObject): List<Difference> =
    declared.flatMap { (key, wanted) ->
        val here = path + key
        val found = live[key]
        val overridden = overridingMemory(key, declared, live)
        when {
            wanted is JsonNull && (found == null || found is JsonNull) -> emptyList()
            overridden != null -> placementDifference(here, wanted, overridden)
            wanted is JsonObject && !isWhole(here) && !(isVector(here) && found == null) ->
                compare(here, wanted, found as? JsonObject ?: JsonObject(emptyMap()))
            sameValue(here, wanted, found) -> emptyList()
            else -> listOf(Difference(here, wanted, found, refusal(here)))
        }
    }

private fun isVector(path: List<String>) = path.size == 2 && (path[0] == VECTORS || path[0] == SPARSE_VECTORS)

/** Quantization is replaced in one piece by Qdrant, and so is the value under a metadata key. */
private fun isWhole(path: List<String>): Boolean =
    path.size == 2 &&
        path[0] == METADATA ||
        !isVector(path) &&
        (path.last() == QUANTIZATION || path.last() == "multivector_config")

private fun sameValue(path: List<String>, declared: JsonElement, live: JsonElement?): Boolean = when {
    path[0] == METADATA -> declared == live
    path.last() == QUANTIZATION -> withoutDefaults(declared) == live?.let(::withoutDefaults)
    else -> declared == (live ?: IMPLIED[path.last()])
}

private fun withoutDefaults(element: JsonElement): JsonElement = when (element) {
    is JsonObject -> JsonObject(
        element.filter { (key, value) ->
            DEFAULTS[key] != value
        }.mapValues { withoutDefaults(it.value) },
    )
    else -> element
}

private fun refusal(path: List<String>): String? = when {
    path[0] in FIXED ->
        "Qdrant fixes it when the collection is created. Copy the points into a new collection that has it"
    path == listOf(VECTORS, "") ->
        "a collection cannot gain an unnamed vector. Copy the points into a new collection that has one"
    path[0] != VECTORS || path.size < 3 -> null
    path[2] == "size" ->
        "the vectors already stored have the other size. Embed the points again into a new collection"
    path[2] in STORED ->
        "it decides how every vector is stored. Copy the points into a new collection that has it"
    else -> null
}

/** The `memory` a live setting has, where the declaration only speaks of the flag `memory` wins over. */
private fun overridingMemory(key: String, declared: JsonObject, live: JsonObject): JsonElement? = when (key) {
    "on_disk" -> live[MEMORY].takeIf { MEMORY !in declared }
    "on_disk_payload" -> (live["payload"] as? JsonObject)?.get(MEMORY).takeIf { "payload" !in declared }
    else -> null
}

private fun placementDifference(path: List<String>, declared: JsonElement, memory: JsonElement): List<Difference> {
    val onDisk = (declared as? JsonPrimitive)?.booleanOrNull
    if (onDisk == (memory == JsonPrimitive("cold"))) return emptyList()
    val reason = "the collection sets memory to $memory, which wins over this flag and cannot be unset. " +
        "Declare memory instead"
    return listOf(Difference(path, declared, memory, reason))
}

private fun indexDifference(field: String, declared: PayloadIndexParams, live: PayloadIndexInfo?): Difference? {
    val wanted = indexJson(declared)
    val found = live?.let { info ->
        info.params?.let(::indexJson) ?: JsonObject(mapOf("type" to JsonPrimitive(info.dataType)))
    }
    return if (wanted == found) null else Difference(listOf(PAYLOAD_INDEXES, field), wanted, found, refusal = null)
}

private fun indexJson(params: PayloadIndexParams): JsonObject {
    val json = kdrantJson.encodeToJsonElement(PayloadIndexParams.serializer(), params) as JsonObject
    // Qdrant writes the array out in full when it reads the setting back.
    val nested = params.nested?.let { mapOf("nested" to JsonPrimitive(it.removeSuffix("[]"))) }.orEmpty()
    return withoutDefaults(JsonObject(json + nested)) as JsonObject
}

private fun undeclared(declared: JsonObject, live: JsonObject): List<String> {
    val vectors = listOf(VECTORS, SPARSE_VECTORS).flatMap { kind ->
        val known = declared[kind] as? JsonObject ?: JsonObject(emptyMap())
        (live[kind] as? JsonObject).orEmpty().flatMap { (name, params) ->
            val path = if (name.isEmpty()) "$kind (the unnamed one)" else "$kind.$name"
            when (val mine = known[name] as? JsonObject) {
                null -> listOf(path)
                else -> listOf("$path.$QUANTIZATION").filter {
                    QUANTIZATION in (params as JsonObject) &&
                        QUANTIZATION !in mine
                }
            }
        }
    }
    return vectors + listOf(QUANTIZATION).filter { it in live && it !in declared }
}

private val Difference.isMissingVector: Boolean get() = isVector(path) && live == null

/** The part of a new vector that is fixed from then on, which is all Qdrant takes when adding one. */
private fun Difference.newVector(): NamedVectorConfig = if (path[0] == VECTORS) {
    val params = kdrantJson.decodeFromJsonElement(VectorParams.serializer(), declared)
    NamedVectorConfig.Dense(params.size, params.distance, params.multivectorConfig, params.datatype)
} else {
    val params = kdrantJson.decodeFromJsonElement(SparseVectorParams.serializer(), declared)
    NamedVectorConfig.Sparse(params.modifier, params.index?.datatype)
}

/** The piece of an update request that makes this change, or `null` when there is nothing left to update. */
private fun Difference.patch(): JsonObject? {
    val value = if (isMissingVector) JsonObject((declared as JsonObject) - STORED) else declared
    if (value is JsonObject && value.isEmpty() && isMissingVector) return null
    val target = if (path[0] in COLLECTION_PARAMS) listOf("params") + path else path
    return target.foldRight(value) { key, inner -> JsonObject(mapOf(key to inner)) } as JsonObject
}

private fun merge(into: JsonObject, other: JsonObject): JsonObject = JsonObject(
    into + other.mapValues { (key, value) ->
        val present = into[key]
        if (present is JsonObject && value is JsonObject) merge(present, value) else value
    },
)
