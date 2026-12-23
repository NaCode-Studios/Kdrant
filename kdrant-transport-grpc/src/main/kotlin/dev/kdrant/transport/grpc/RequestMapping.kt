@file:Suppress("DEPRECATION") // Legacy `on_disk` stays writable while callers migrate to memory tiers.

package dev.kdrant.transport.grpc

import dev.kdrant.model.AcornSearchParams
import dev.kdrant.model.DeleteSelector
import dev.kdrant.model.Direction
import dev.kdrant.model.Memory
import dev.kdrant.model.OrderBy
import dev.kdrant.model.PayloadSchemaType
import dev.kdrant.model.PointVectors
import dev.kdrant.model.QuantizationSearchParams
import dev.kdrant.model.ScrollRequest
import dev.kdrant.model.SearchParams
import dev.kdrant.model.ShardKey
import dev.kdrant.model.WithPayload
import dev.kdrant.model.WithVector
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import qdrant.Collections
import qdrant.Points

/**
 * The small request shapes shared across the seam's operations: what to return, which points to act
 * on, which shards to read, and how to order a scroll.
 *
 * These are where REST's "one field, several JSON shapes" style meets protobuf's "one message per
 * shape". `with_payload` is `true` or a list of names or an exclusion object in JSON, and three
 * distinct wire variants here; `points` is an id array or a filter object, and a oneof here.
 */
internal object RequestMapping {

    /**
     * `null` means the caller did not choose, and the field is left off the request so Qdrant applies
     * its own default. Sending `enable = false` instead is not the same request: a scroll and a
     * retrieve default `with_payload` to **true**, so an explicit false would silently drop the payload
     * from every call that did not ask for one. The REST engine omits the field for the same reason,
     * and this is the difference the shared client contract caught.
     */
    fun withPayload(selector: WithPayload?): Points.WithPayloadSelector? = selector?.let {
        Points.WithPayloadSelector.newBuilder().apply {
            when (it) {
                WithPayload.None -> enable = false
                WithPayload.All -> enable = true
                is WithPayload.Include -> include = Points.PayloadIncludeSelector.newBuilder()
                    .addAllFields(it.fields)
                    .build()
                is WithPayload.Exclude -> exclude = Points.PayloadExcludeSelector.newBuilder()
                    .addAllFields(it.fields)
                    .build()
            }
        }.build()
    }

    /**
     * As [withPayload]: `null` leaves the field off rather than sending an explicit false. [selector]
     * wins over [include], as the models document.
     */
    fun withVectors(include: Boolean?, selector: WithVector? = null): Points.WithVectorsSelector? {
        if (include == null && selector == null) return null
        return Points.WithVectorsSelector.newBuilder().apply {
            when (selector) {
                null -> enable = include == true
                WithVector.All -> enable = true
                WithVector.None -> enable = false
                is WithVector.Include ->
                    this.include =
                        Points.VectorsSelector.newBuilder().addAllNames(selector.names).build()
            }
        }.build()
    }

    fun pointsSelector(selector: DeleteSelector): Points.PointsSelector =
        Points.PointsSelector.newBuilder().apply {
            when (selector) {
                is DeleteSelector.Ids -> points = Points.PointsIdsList.newBuilder()
                    .addAllIds(selector.ids.map(PointMapping::idToProto))
                    .build()
                is DeleteSelector.ByFilter -> filter = FilterMapping.toProto(selector.filter)
            }
        }.build()

    fun shardKeySelector(key: ShardKey?): Points.ShardKeySelector? = key?.let {
        Points.ShardKeySelector.newBuilder().addShardKeys(shardKey(it)).build()
    }

    fun shardKey(key: ShardKey): Collections.ShardKey = Collections.ShardKey.newBuilder().apply {
        when (key) {
            is ShardKey.Name -> keyword = key.value
            is ShardKey.Num -> number = key.value.toLong()
        }
    }.build()

    fun shardKeyToModel(key: Collections.ShardKey): ShardKey? = when (key.keyCase) {
        Collections.ShardKey.KeyCase.KEYWORD -> ShardKey.Name(key.keyword)
        Collections.ShardKey.KeyCase.NUMBER -> ShardKey.Num(key.number.toULong())
        Collections.ShardKey.KeyCase.KEY_NOT_SET, null -> null
    }

    fun searchParams(params: SearchParams?): Points.SearchParams? = params?.let {
        Points.SearchParams.newBuilder().apply {
            params.hnswEf?.let { hnswEf = it.toLong() }
            params.exact?.let { exact = it }
            params.indexedOnly?.let { indexedOnly = it }
            params.quantization?.let { quantization = quantizationSearchParams(it) }
            params.idf?.let { setIdf(Points.IdfParams.newBuilder().setCorpus(FilterMapping.toProto(it.corpus))) }
            params.acorn?.let { acorn = acorn(it) }
            params.maxSparseDims?.let { maxSparseDims = it.toLong() }
        }.build()
    }

    private fun acorn(params: AcornSearchParams): Points.AcornSearchParams =
        Points.AcornSearchParams.newBuilder().apply {
            enable = params.enable
            params.maxSelectivity?.let { maxSelectivity = it }
        }.build()

    private fun quantizationSearchParams(
        params: QuantizationSearchParams,
    ): Points.QuantizationSearchParams = Points.QuantizationSearchParams.newBuilder().apply {
        params.ignore?.let { ignore = it }
        params.rescore?.let { rescore = it }
        params.oversampling?.let { oversampling = it }
    }.build()

    fun direction(direction: Direction): Points.Direction = when (direction) {
        Direction.ASC -> Points.Direction.Asc
        Direction.DESC -> Points.Direction.Desc
    }

    fun orderBy(orderBy: OrderBy): Points.OrderBy = Points.OrderBy.newBuilder().apply {
        key = orderBy.key
        orderBy.direction?.let { direction = direction(it) }
        orderBy.startFrom?.let { startFrom = startFrom(it, orderBy.key) }
    }.build()

    fun scrollPoints(name: String, request: ScrollRequest, options: WireOptions): Points.ScrollPoints =
        Points.ScrollPoints.newBuilder().apply {
            collectionName = name
            limit = request.limit
            request.filter?.let { filter = FilterMapping.toProto(it) }
            request.offset?.let { offset = PointMapping.idToProto(it) }
            request.orderBy?.let { orderBy = RequestMapping.orderBy(it) }
            (shardKeySelector(request.shardKey) ?: options.shardKeys)?.let { shardKeySelector = it }
            options.consistency?.let { readConsistency = it }
            options.seconds?.let { timeout = it }
            withPayload(request.withPayload)?.let { withPayload = it }
            withVectors(request.withVector, request.withVectors)?.let { withVectors = it }
        }.build()

    fun pointVectors(vectors: PointVectors): Points.PointVectors = Points.PointVectors.newBuilder()
        .setId(PointMapping.idToProto(vectors.id))
        .setVectors(PointMapping.vectorsToProto(vectors.vector))
        .build()

    fun fieldType(schema: PayloadSchemaType): Points.FieldType = when (schema) {
        PayloadSchemaType.KEYWORD -> Points.FieldType.FieldTypeKeyword
        PayloadSchemaType.INTEGER -> Points.FieldType.FieldTypeInteger
        PayloadSchemaType.FLOAT -> Points.FieldType.FieldTypeFloat
        PayloadSchemaType.GEO -> Points.FieldType.FieldTypeGeo
        PayloadSchemaType.TEXT -> Points.FieldType.FieldTypeText
        PayloadSchemaType.BOOL -> Points.FieldType.FieldTypeBool
        PayloadSchemaType.DATETIME -> Points.FieldType.FieldTypeDatetime
        PayloadSchemaType.UUID -> Points.FieldType.FieldTypeUuid
    }

    fun memory(memory: Memory): Collections.Memory = when (memory) {
        Memory.COLD -> Collections.Memory.Cold
        Memory.CACHED -> Collections.Memory.Cached
        Memory.PINNED -> Collections.Memory.Pinned
        Memory.UNKNOWN -> refuseUnknown("Memory")
    }

    /**
     * An `UNKNOWN` only ever comes from reading a newer server, so there is nothing to write back. The
     * REST engine refuses it in the serializer with the same words.
     */
    fun refuseUnknown(type: String): Nothing = throw IllegalArgumentException(
        "$type.UNKNOWN stands for a value this client did not recognise in a response, so it cannot be sent",
    )

    /**
     * `start_from` is one field of an untyped JSON value in REST and a four-way oneof here, so the
     * type has to be decided from the value rather than passed along.
     *
     * Integral before floating point, and by the text: a value too large for `Long` still parses as a
     * `Double`, so testing that first would round the boundary the caller is resuming from and skip
     * whatever fell in the gap. The same reasoning as the payload mapping, for the same reason.
     */
    private fun startFrom(value: JsonPrimitive, key: String): Points.StartFrom =
        Points.StartFrom.newBuilder().apply {
            when {
                value.isString -> datetime = value.content
                value.booleanOrNull != null -> throw IllegalArgumentException(
                    "startFrom on '$key' is a boolean, and a scroll orders by a number or a datetime",
                )
                value.longOrNull != null -> integer = value.longOrNull!!
                else -> float = value.content.toDoubleOrNull() ?: throw IllegalArgumentException(
                    "startFrom on '$key' is ${value.content}, which is neither a number nor a datetime",
                )
            }
        }.build()
}
