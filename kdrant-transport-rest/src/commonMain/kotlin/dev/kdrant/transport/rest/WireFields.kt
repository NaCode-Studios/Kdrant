@file:OptIn(InternalKdrantApi::class)

package dev.kdrant.transport.rest

import dev.kdrant.internal.InternalKdrantApi
import dev.kdrant.internal.KdrantJson
import dev.kdrant.model.Filter
import dev.kdrant.model.ReadConsistency
import dev.kdrant.model.ShardKey
import dev.kdrant.model.ShardKeySelector
import dev.kdrant.model.UpdateMode
import dev.kdrant.model.UpsertCondition
import dev.kdrant.model.WithVector
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.content.TextContent
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** A read consistency as the query parameter Qdrant takes: a number of replicas, or a word. */
internal fun ReadConsistency.wire(): String = when (this) {
    is ReadConsistency.Factor -> replicas.toString()
    ReadConsistency.Majority -> "majority"
    ReadConsistency.Quorum -> "quorum"
    ReadConsistency.All -> "all"
}

private fun UpdateMode.wire(): String = when (this) {
    UpdateMode.UPSERT -> "upsert"
    UpdateMode.INSERT_ONLY -> "insert_only"
    UpdateMode.UPDATE_ONLY -> "update_only"
}

/** One key, a list of keys, or a key with the one to use while it is not there yet. */
internal fun shardKeySelectorJson(selector: ShardKeySelector): JsonElement = when (selector) {
    is ShardKeySelector.Keys ->
        selector.keys.singleOrNull()?.let(::shardKeyJson) ?: JsonArray(selector.keys.map(::shardKeyJson))
    is ShardKeySelector.WithFallback -> buildJsonObject {
        put("target", shardKeyJson(selector.target))
        put("fallback", shardKeyJson(selector.fallback))
    }
}

private fun shardKeyJson(key: ShardKey): JsonElement = KdrantJson.encodeToJsonElement(ShardKey.serializer(), key)

/** Adds what an upsert is allowed to touch, and nothing when it may touch everything. */
internal fun JsonObjectBuilder.putCondition(condition: UpsertCondition?) {
    condition?.mode?.let { put("update_mode", it.wire()) }
    condition?.filter?.let { put("update_filter", KdrantJson.encodeToJsonElement(Filter.serializer(), it)) }
}

/**
 * The fields of an upsert body that follow its points, starting with a comma, or nothing at all. The
 * body is put together from points that are already text, so its end has to be text as well.
 */
internal fun upsertSuffix(condition: UpsertCondition?, shardKey: JsonElement?): String {
    val fields = buildJsonObject {
        putCondition(condition)
        shardKey?.let { put("shard_key", it) }
    }
    return if (fields.isEmpty()) "" else "," + fields.toString().removeSurrounding("{", "}")
}

/** The body fields a request model does not serialize itself: vectors by name, and a shard selector. */
internal fun wireExtras(withVectors: WithVector?, shardKey: JsonElement?): Map<String, JsonElement> = buildMap {
    withVectors?.let { put("with_vector", KdrantJson.encodeToJsonElement(WithVector.serializer(), it)) }
    shardKey?.let { put("shard_key", it) }
}

/**
 * Sends [request] itself when there is nothing to add to it, which keeps a query vector going straight from
 * its array to the body, and its JSON with [extras] otherwise.
 */
internal inline fun <reified T : Any> HttpRequestBuilder.setRequest(request: T, extras: Map<String, JsonElement>) {
    if (extras.isEmpty()) setJson(request) else setJson(jsonWith(request, extras))
}

internal inline fun <reified T : Any> jsonWith(request: T, extras: Map<String, JsonElement>): JsonObject =
    JsonObject(KdrantJson.encodeToJsonElement(request).jsonObject + extras)

/**
 * Writes [body] as JSON.
 *
 * Ktor has a plugin for this, and it is left out for what it brings: Ktor's serialization modules depend on
 * its OpenAPI schema, which brings a YAML parser. The compiler also picks the serializer here, from [T], where
 * the plugin looks it up at run time.
 */
internal inline fun <reified T : Any> HttpRequestBuilder.setJson(body: T) =
    setBody(TextContent(KdrantJson.encodeToString(body), ContentType.Application.Json))

/** Reads the answer as a [T]. */
internal suspend inline fun <reified T> HttpResponse.json(): T = KdrantJson.decodeFromString(bodyAsText())
