package dev.kdrant

import dev.kdrant.dsl.SearchBuilder
import dev.kdrant.model.Payload
import dev.kdrant.model.PointId
import dev.kdrant.model.Record
import dev.kdrant.model.ScoredPoint
import dev.kdrant.model.WithPayload
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement

/**
 * The default [Json] Kdrant uses to decode point payloads.
 *
 * - `ignoreUnknownKeys = true`: decoding a payload into your own type silently ignores fields you
 *   did not model.
 * - `encodeDefaults = false` + `explicitNulls = false`: never emit `null`/default fields, matching how
 *   Qdrant distinguishes an absent field from an explicit `null`.
 *
 * Used as the default by [payloadAs] and [searchAs]; pass your own [Json] to either to override it.
 */
public val kdrantJson: Json = Json {
    encodeDefaults = false
    explicitNulls = false
    ignoreUnknownKeys = true
}

/** A typed search hit: a point [id], its similarity [score], and the decoded [payload]. */
public data class Hit<T>(
    public val id: PointId,
    public val score: Float,
    public val payload: T?,
)

/**
 * Decode this hit's payload into [T] with [json], or return `null` if the hit carries no payload.
 *
 * ```kotlin
 * @Serializable data class Article(val title: String, val lang: String)
 * val article: Article? = hit.payloadAs<Article>()
 * ```
 */
public inline fun <reified T> ScoredPoint.payloadAs(json: Json = kdrantJson): T? =
    payload?.let { json.decodeFromJsonElement<T>(it) }

/** Decode this record's payload into [T] with [json], or return `null` if it carries no payload. */
public inline fun <reified T> Record.payloadAs(json: Json = kdrantJson): T? =
    payload?.let { json.decodeFromJsonElement<T>(it) }

/**
 * What [payloadFrom] encodes with: [kdrantJson], and the fields that hold their default value as well. Left
 * out, as they are when a payload is read back, they would be missing from the point and no filter on them
 * would match it.
 */
@PublishedApi
internal val payloadJson: Json = Json(kdrantJson) { encodeDefaults = true }

/**
 * The payload that stores [value], a `@Serializable` object, and that [payloadAs] reads back.
 *
 * ```kotlin
 * qdrant.upsert("articles") {
 *     point(1) { vector(embedding); payload(payloadFrom(Article(title = "Coroutines", lang = "en"))) }
 * }
 * ```
 *
 * A field that is `null` is left out, which is how Qdrant tells a value that is absent.
 *
 * @param json the [Json] to encode with. The default writes the fields that hold their default value too, so
 *   that a filter finds them.
 */
public inline fun <reified T> payloadFrom(value: T, json: Json = payloadJson): Payload {
    val element = json.encodeToJsonElement(value)
    require(element is JsonObject) { "a payload is an object with named fields, and this value encodes to $element" }
    return element
}

/**
 * Like [QdrantClient.search], but decodes each hit's payload into [T] — the typical RAG read path.
 *
 * ```kotlin
 * val hits: List<Hit<Article>> = qdrant.searchAs<Article>("articles") {
 *     query(queryVector)
 *     limit = 5
 * }
 * ```
 *
 * The whole payload comes back unless [configure] sets `withPayload`, where a plain search returns none.
 *
 * @param json the [Json] used to decode payloads (defaults to [kdrantJson]).
 */
public suspend inline fun <reified T> QdrantClient.searchAs(
    name: String,
    json: Json = kdrantJson,
    noinline configure: SearchBuilder.() -> Unit,
): List<Hit<T>> =
    search(name) {
        withPayload = WithPayload.All
        configure()
    }.map { Hit(it.id, it.score, it.payloadAs<T>(json)) }
