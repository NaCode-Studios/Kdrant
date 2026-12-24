package dev.kdrant.inmemory

import dev.kdrant.KdrantException
import dev.kdrant.kdrantJson
import dev.kdrant.model.CollectionInfo
import dev.kdrant.model.CollectionStatus
import dev.kdrant.model.CreateCollectionRequest
import dev.kdrant.model.DeleteSelector
import dev.kdrant.model.Filter
import dev.kdrant.model.NamedVectorConfig
import dev.kdrant.model.OptimizerStatus
import dev.kdrant.model.Payload
import dev.kdrant.model.PayloadIndexInfo
import dev.kdrant.model.PayloadIndexParams
import dev.kdrant.model.PayloadSchemaType
import dev.kdrant.model.PointId
import dev.kdrant.model.PointStruct
import dev.kdrant.model.PointVectors
import dev.kdrant.model.PointsUpdateOperation
import dev.kdrant.model.UpdateCollectionRequest
import dev.kdrant.model.UpdateMode
import dev.kdrant.model.UpsertCondition
import dev.kdrant.model.VectorData
import dev.kdrant.model.WithVector
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

internal class StoredPoint(
    val id: PointId,
    val vectors: Map<String, StoredVector>,
    val payload: Payload,
    val version: Long,
)

/** One collection: its settings, its points and the indexes it was told about. Not safe to share on its own. */
internal class StoredCollection(request: CreateCollectionRequest) {

    var settings: Settings = Settings.of(request)
        private set

    private val points = mutableMapOf<PointId, StoredPoint>()

    /** The type and parameters of each payload index, as `getCollection` describes them. */
    private val indexes = mutableMapOf<String, JsonObject>()
    private var version = 0L

    @OptIn(ExperimentalTime::class)
    private val createdAt = Clock.System.now().toString()

    val size: Long get() = points.size.toLong()

    operator fun get(id: PointId): StoredPoint? = points[id.canonical()]

    fun kind(vector: String): VectorKind = settings.vectors[vector] ?: throw noSuchVector(vector)

    /** The points a filter selects, in the order of their ids. */
    fun matching(filter: Filter?): List<StoredPoint> =
        points.values.filter {
            filter == null || filter.holds(it, it.payload)
        }.sortedWith(compareBy(ID_ORDER) { it.id })

    // --- Settings and indexes ---------------------------------------------------------------------

    fun update(request: UpdateCollectionRequest) {
        settings = settings.updated(request)
    }

    fun addVector(name: String, config: NamedVectorConfig) {
        if (name !in settings.vectors) settings = settings.withVector(name, config)
    }

    fun removeVector(name: String) {
        settings = settings.withoutVector(name)
        points.keys.toList().forEach { change(it) { point -> point.with(vectors = point.vectors - name) } }
    }

    fun addIndex(field: String, type: PayloadSchemaType) {
        parsePath(field)
        indexes[field] =
            JsonObject(mapOf("data_type" to kdrantJson.encodeToJsonElement(PayloadSchemaType.serializer(), type)))
    }

    fun addIndex(field: String, params: PayloadIndexParams) {
        parsePath(field)
        params.refuseWhatChangesAnswers()
        val given = kdrantJson.encodeToJsonElement(PayloadIndexParams.serializer(), params) as JsonObject
        // Reported with the brackets, however it was written.
        val nested = params.nested?.let { mapOf("nested" to JsonPrimitive("${it.removeSuffix("[]")}[]")) }.orEmpty()
        indexes[field] =
            JsonObject(mapOf("data_type" to given.getValue("type"), "params" to JsonObject(given + nested)))
    }

    fun removeIndex(field: String) {
        indexes -= field
    }

    /** The type of the index on [field], if it is there and does what [use] needs of it. */
    fun indexFor(field: String, use: IndexUse): String? {
        val index = indexes[field] ?: return null
        val switchedOff = (index["params"] as? JsonObject)?.get(use.switch)?.jsonPrimitive?.content == "false"
        return index.getValue("data_type").jsonPrimitive.content
            .takeIf { it in use.types && !(it == "integer" && switchedOff) }
    }

    fun describe(): CollectionInfo = CollectionInfo(
        status = CollectionStatus.GREEN,
        pointsCount = size,
        config = settings.config,
        createdAt = createdAt,
        optimizerStatus = OptimizerStatus(ok = true),
        payloadSchema = indexes.mapValues { (field, index) ->
            val holding = points.values.count { point -> point.payload.valuesAt(parsePath(field)).isNotEmpty() }
            kdrantJson.decodeFromJsonElement(
                PayloadIndexInfo.serializer(),
                JsonObject(index + ("points" to JsonPrimitive(holding))),
            )
        },
    )

    // --- Writes -----------------------------------------------------------------------------------

    fun apply(operation: PointsUpdateOperation) {
        version++
        when (operation) {
            is PointsUpdateOperation.Upsert -> upsert(operation.points, operation.condition)
            is PointsUpdateOperation.Delete -> when (val selector = operation.selector) {
                is DeleteSelector.Ids -> points -= selector.ids.map { it.canonical() }.toSet()
                is DeleteSelector.ByFilter -> points -= matching(selector.filter).map { it.id }.toSet()
            }
            is PointsUpdateOperation.SetPayload -> {
                val path = operation.key?.let(::parsePath).orEmpty()
                changeEach(operation.selector) {
                    it.with(payload = it.payload.mergedAt(path, operation.payload) as JsonObject)
                }
            }
            is PointsUpdateOperation.OverwritePayload ->
                changeEach(operation.selector) { it.with(payload = operation.payload) }
            is PointsUpdateOperation.DeletePayload -> {
                val paths = operation.keys.map(::parsePath)
                changeEach(operation.selector) {
                    it.with(payload = paths.fold(it.payload) { left, path -> left.without(path) as JsonObject })
                }
            }
            is PointsUpdateOperation.ClearPayload ->
                changeEach(operation.selector) { it.with(payload = JsonObject(emptyMap())) }
            is PointsUpdateOperation.UpdateVectors -> updateVectors(operation.points, operation.onlyIf)
            is PointsUpdateOperation.DeleteVectors -> {
                operation.vectors.forEach(::kind)
                changeEach(operation.selector) { it.with(vectors = it.vectors - operation.vectors.toSet()) }
            }
        }
    }

    /** All or nothing: every point is read before the first is written. */
    private fun upsert(batch: List<PointStruct>, condition: UpsertCondition?) {
        val read = batch.map { StoredPoint(it.id.canonical(), it.vector.stored(), it.payload ?: NO_PAYLOAD, version) }
        for (point in read) {
            val existing = points[point.id]
            val wanted = when (condition?.mode ?: UpdateMode.UPSERT) {
                UpdateMode.UPSERT -> true
                UpdateMode.INSERT_ONLY -> existing == null
                UpdateMode.UPDATE_ONLY -> existing != null
            }
            // A condition is about the point that is there. A new one has nothing to hold it against.
            val holds = existing == null || condition?.filter?.holds(existing, existing.payload) ?: true
            if (wanted && holds) points[point.id] = point
        }
    }

    private fun updateVectors(updates: List<PointVectors>, onlyIf: Filter?) {
        val read = updates.map { it.id.canonical() to it.vector.stored() }
        for ((id, vectors) in read) {
            val point = points[id]
            if (point != null && onlyIf?.holds(point, point.payload) == false) continue
            change(id) { it.with(vectors = it.vectors + vectors) }
        }
        read.firstOrNull { (id, _) -> id !in points }?.let { throw NoSuchPoint(it.first) }
    }

    /** A missing id is reported after the others were changed, because that is when Qdrant finds it missing. */
    private fun changeEach(selector: DeleteSelector, change: (StoredPoint) -> StoredPoint) {
        val ids = when (selector) {
            is DeleteSelector.Ids -> selector.ids.map { it.canonical() }
            is DeleteSelector.ByFilter -> matching(selector.filter).map { it.id }
        }
        ids.forEach { change(it, change) }
        ids.firstOrNull { it !in points }?.let { throw NoSuchPoint(it) }
    }

    private fun change(id: PointId, change: (StoredPoint) -> StoredPoint) {
        points[id]?.let { points[id] = change(it) }
    }

    private fun StoredPoint.with(
        vectors: Map<String, StoredVector> = this.vectors,
        payload: Payload = this.payload,
    ) = StoredPoint(id, vectors, payload, this@StoredCollection.version)

    // --- Vectors in and out -----------------------------------------------------------------------

    private fun VectorData.stored(): Map<String, StoredVector> =
        if (this is VectorData.Named) {
            vectors.mapValues { (name, vector) -> vector.stored(kind(name)) }
        } else {
            mapOf("" to stored(kind("")))
        }

    private fun VectorData.stored(kind: VectorKind): StoredVector = when (this) {
        is VectorData.Dense -> kind.dense(listOf(values))
        is VectorData.DenseArray -> kind.dense(listOf(values.asList()))
        is VectorData.MultiDense -> kind.dense(vectors)
        is VectorData.Sparse -> kind.sparse(indices, values)
        is VectorData.Inference -> throw NotInMemoryException("inference")
        is VectorData.Raw, is VectorData.Named -> throw wrongKind()
    }

    /** The vectors a read returns. The unnamed one comes back bare when it is alone. */
    fun StoredPoint.selected(selector: WithVector): VectorData? {
        val chosen = when (selector) {
            WithVector.None -> return null
            WithVector.All -> vectors
            is WithVector.Include -> {
                selector.names.forEach(::kind)
                vectors.filterKeys { it in selector.names }
            }
        }
        val bare = chosen[""].takeIf { chosen.size == 1 }
        return bare?.toData() ?: VectorData.Named(chosen.mapValues { it.value.toData() })
    }

    private companion object {
        val NO_PAYLOAD = JsonObject(emptyMap())
    }
}

/** What an operation needs of a payload index. An integer index can have either half switched off. */
internal enum class IndexUse(val types: Set<String>, val switch: String) {
    ORDER(setOf("integer", "float", "datetime"), "range"),
    FACET(setOf("keyword", "integer", "bool", "uuid"), "lookup"),
}

internal fun noSuchVector(name: String): KdrantException =
    KdrantException.InvalidRequest("Not existing vector name error: $name")
