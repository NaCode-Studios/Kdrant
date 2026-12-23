package dev.kdrant.migrate

import dev.kdrant.kdrantJson
import dev.kdrant.model.CreateCollectionRequest
import dev.kdrant.model.PayloadIndexParams
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * What a collection is supposed to be, for [planCollection] to hold against what it is.
 *
 * A declaration only speaks for what it contains. A setting it leaves out is neither compared nor
 * changed, so describing the three settings that matter to an application is enough.
 *
 * @property config the settings a collection can be created with.
 * @property payloadIndexes the payload indexes it should have, by field.
 */
public class CollectionDeclaration(
    public val config: CreateCollectionRequest,
    public val payloadIndexes: Map<String, PayloadIndexParams> = emptyMap(),
) {
    public companion object {

        /**
         * Reads the JSON body Qdrant's own `PUT /collections/{name}` takes, plus one field it does not
         * have: `payload_indexes`, which maps a field to the schema `PUT /collections/{name}/index` takes.
         *
         * ```json
         * {
         *   "vectors": { "size": 768, "distance": "Cosine" },
         *   "hnsw_config": { "m": 32 },
         *   "payload_indexes": { "lang": "keyword", "price": { "type": "float", "on_disk": true } }
         * }
         * ```
         *
         * @throws IllegalArgumentException if [json] is not one, or has a setting this version of Kdrant
         *   does not know. A misspelt setting that was skipped would read as one that is in place.
         */
        public fun fromJson(json: String): CollectionDeclaration {
            val source = read { spelledOut.parseToJsonElement(json) } as? JsonObject
                ?: throw IllegalArgumentException("a declaration is a JSON object")
            val body = JsonObject(source - PAYLOAD_INDEXES)
            val config = decode(CreateCollectionRequest.serializer(), body, "")

            val declared = source[PAYLOAD_INDEXES] ?: JsonObject(emptyMap())
            require(declared is JsonObject) { "$PAYLOAD_INDEXES maps a field to its index, was $declared" }
            return CollectionDeclaration(config, declared.mapValues { (field, schema) -> index(field, schema) })
        }

        /** The word for a type stands for that type with nothing else set, as it does for Qdrant. */
        private fun index(field: String, schema: JsonElement): PayloadIndexParams {
            val body = if (schema is JsonPrimitive) buildJsonObject { put("type", schema) } else schema
            return decode(PayloadIndexParams.serializer(), body, "$PAYLOAD_INDEXES.$field.")
        }

        private fun <T> decode(serializer: KSerializer<T>, body: JsonElement, path: String): T = read {
            val value = spelledOut.decodeFromJsonElement(serializer, body)
            requireKept(body, spelledOut.encodeToJsonElement(serializer, value), path)
            value
        }

        private fun <T> read(decode: () -> T): T = try {
            decode()
        } catch (e: SerializationException) {
            throw IllegalArgumentException("not a collection declaration: ${e.message}", e)
        }

        /**
         * The models skip what they do not know, because a response from a newer server needs that. Here it
         * would hide a typo, so everything in [source] has to come back out of the model that read it.
         */
        private fun requireKept(source: JsonElement, kept: JsonElement?, path: String) {
            when (source) {
                JsonNull -> Unit
                is JsonObject -> source.forEach { (key, value) ->
                    val found = (kept as? JsonObject)?.get(key)
                    require(found != null || value is JsonNull) {
                        "not a collection declaration: $path$key is $value, which this version of Kdrant does not know"
                    }
                    requireKept(value, found, "$path$key.")
                }
                is JsonArray, is JsonPrimitive -> Unit
            }
        }

        private const val PAYLOAD_INDEXES = "payload_indexes"

        private val spelledOut = Json(kdrantJson) { encodeDefaults = true }
    }
}
