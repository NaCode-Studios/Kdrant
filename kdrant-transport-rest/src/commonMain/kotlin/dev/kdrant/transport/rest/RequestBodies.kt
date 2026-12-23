package dev.kdrant.transport.rest

import dev.kdrant.model.AliasOperation
import dev.kdrant.model.Filter
import dev.kdrant.model.PayloadIndexParams
import dev.kdrant.model.PayloadSchemaType
import dev.kdrant.model.PointId
import dev.kdrant.model.PointVectors
import dev.kdrant.model.SearchRequest
import dev.kdrant.model.SnapshotPriority
import dev.kdrant.model.WithPayload
import dev.kdrant.model.WithVector
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** Body for `POST /collections/{name}/points/count`. */
@Serializable
internal data class CountRequest(
    @SerialName("filter") val filter: Filter? = null,
    @SerialName("exact") val exact: Boolean? = null,
    @SerialName("shard_key") val shardKey: JsonElement? = null,
)

/** Body for `POST /collections/{name}/points` (retrieve by id). */
@Serializable
internal data class PointRequest(
    @SerialName("ids") val ids: List<PointId>,
    @SerialName("with_payload") val withPayload: WithPayload? = null,
    @SerialName("with_vector") val withVector: WithVector? = null,
    @SerialName("shard_key") val shardKey: JsonElement? = null,
)

/** Body for `POST /collections/{name}/points/query/batch`. */
@Serializable
internal data class BatchQueryRequest(
    @SerialName("searches") val searches: List<SearchRequest>,
    @SerialName("on_error") val onError: String? = null,
)

/** Body for `PUT /collections/{name}/index` (create a payload field index). */
@Serializable
internal data class CreateFieldIndexRequest(
    @SerialName("field_name") val fieldName: String,
    @SerialName("field_schema") val fieldSchema: PayloadSchemaType? = null,
)

/**
 * Body for `PUT /collections/{name}/index` when the caller chose the index parameters.
 *
 * A separate class rather than a union field on [CreateFieldIndexRequest]: Qdrant's `field_schema` is
 * `anyOf(PayloadSchemaType, PayloadSchemaParams)`, a bare string in one case and an object carrying its
 * own `type` discriminator in the other, and modelling that as one Kotlin property would need a custom
 * serializer to express what two data classes express for free.
 */
@Serializable
internal data class CreateFieldIndexParamsRequest(
    @SerialName("field_name") val fieldName: String,
    @SerialName("field_schema") val fieldSchema: PayloadIndexParams,
)

/** Body for `PUT /collections/{name}/points/vectors` (update point vectors). */
@Serializable
internal data class UpdateVectorsRequest(
    @SerialName("points") val points: List<PointVectors>,
    @SerialName("shard_key") val shardKey: JsonElement? = null,
    @SerialName("update_filter") val updateFilter: Filter? = null,
)

/** Body for `POST /collections/aliases` (atomic alias changes). */
@Serializable
internal data class ChangeAliasesRequest(
    @SerialName("actions") val actions: List<AliasOperation>,
)

/** Body for `POST /collections/{name}/facet`. */
@Serializable
internal data class FacetRequest(
    @SerialName("key") val key: String,
    @SerialName("limit") val limit: Int? = null,
    @SerialName("filter") val filter: Filter? = null,
    @SerialName("exact") val exact: Boolean? = null,
    @SerialName("shard_key") val shardKey: JsonElement? = null,
)

/** Body for `PUT /collections/{name}/snapshots/recover`. */
@Serializable
internal data class SnapshotRecoverRequest(
    @SerialName("location") val location: String,
    @SerialName("priority") val priority: SnapshotPriority? = null,
    @SerialName("checksum") val checksum: String? = null,
    @SerialName("api_key") val apiKey: String? = null,
)
