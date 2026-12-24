@file:OptIn(InternalKdrantApi::class)

package dev.kdrant.model

import dev.kdrant.internal.InternalKdrantApi
import dev.kdrant.internal.KdrantJson
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * Reads a filter written as the JSON Qdrant's own API takes, for one that is kept in a file or typed at a
 * prompt.
 *
 * Anything it does not recognise is an error naming it, where the rest of this client reads past what a
 * newer server added. A misspelt clause that was skipped would leave a filter that matches more than its
 * author asked for, and in a delete that is the difference that matters.
 *
 * @throws SerializationException when [json] is not a filter.
 */
public fun filterFromJson(json: String): Filter = filter(KdrantJson.parseToJsonElement(json).asObject("a filter"))

private val CLAUSES = setOf("must", "should", "must_not", "min_should")
private val BOUNDS = setOf("gt", "gte", "lt", "lte")

private fun filter(json: JsonObject): Filter {
    json.allowOnly(CLAUSES, "a filter")
    return Filter(
        must = json["must"]?.conditions(),
        should = json["should"]?.conditions(),
        mustNot = json["must_not"]?.conditions(),
        minShould = json["min_should"]?.asObject("min_should")?.let {
            it.allowOnly(setOf("conditions", "min_count"), "min_should")
            MinShould(it.required("conditions").conditions(), it.wholeNumber("min_count"))
        },
    )
}

/** Qdrant takes a clause as a list of conditions, or as the only one it has. */
private fun JsonElement.conditions(): List<Condition> = when (this) {
    is JsonArray -> map { condition(it.asObject("a condition")) }
    else -> listOf(condition(asObject("a condition")))
}

private fun condition(json: JsonObject): Condition {
    if ("key" in json) return fieldCondition(json)
    if (json.isNotEmpty() && CLAUSES.containsAll(json.keys)) return Condition.Sub(filter(json))
    val (name, value) = json.only("a condition")
    return when (name) {
        "is_empty" -> Condition.IsEmpty(value.asObject(name).text("key"))
        "is_null" -> Condition.IsNull(value.asObject(name).text("key"))
        "has_id" -> Condition.HasId(value.asArray(name).map { read(PointId.serializer(), it) })
        "has_vector" -> Condition.HasVector(json.text(name))
        "slice" -> value.asObject(name).let { Condition.Slice(it.wholeNumber("index"), it.wholeNumber("total")) }
        "nested" -> value.asObject(name).let {
            it.allowOnly(setOf("key", "filter"), name)
            Condition.Nested(it.text("key"), filter(it.required("filter").asObject("filter")))
        }
        else -> unknown("condition", name)
    }
}

private fun fieldCondition(json: JsonObject): Condition {
    val key = json.text("key")
    val (name, value) = JsonObject(json - "key").only("the condition on '$key'")
    val body = value.asObject(name)
    val matcher = when (name) {
        "match" -> match(body)
        "range" -> range(body)
        "values_count" -> body.allowOnly(BOUNDS, name).let { read(FieldMatcher.ValuesCount.serializer(), body) }
        "geo_radius" -> body.allowOnly(setOf("center", "radius"), name).let {
            read(FieldMatcher.GeoRadius.serializer(), body)
        }
        "geo_bounding_box" -> body.allowOnly(setOf("top_left", "bottom_right"), name).let {
            read(FieldMatcher.GeoBoundingBox.serializer(), body)
        }
        "geo_polygon" -> body.allowOnly(setOf("exterior", "interiors"), name).let {
            FieldMatcher.GeoPolygon(
                exterior = ring(body.required("exterior")),
                interiors = body["interiors"]?.asArray("interiors")?.map(::ring).orEmpty(),
            )
        }
        else -> unknown("matcher on '$key'", name)
    }
    return Condition.Field(key, matcher)
}

private fun match(json: JsonObject): FieldMatcher {
    val (name, value) = json.only("match")
    return when (name) {
        "value" -> FieldMatcher.Match(value.asValue(name))
        "any" -> FieldMatcher.MatchAny(value.asArray(name).map { it.asValue(name) })
        "except" -> FieldMatcher.MatchExcept(value.asArray(name).map { it.asValue(name) })
        "text" -> FieldMatcher.MatchText(json.text(name))
        "text_any" -> FieldMatcher.MatchTextAny(json.text(name))
        "phrase" -> FieldMatcher.MatchPhrase(json.text(name))
        "prefix" -> FieldMatcher.MatchPrefix(json.text(name))
        "substring" -> FieldMatcher.MatchSubstring(json.text(name))
        else -> unknown("match", name)
    }
}

/** Numbers and dates share one name on the wire, and the type of the bounds tells them apart. */
private fun range(json: JsonObject): FieldMatcher {
    json.allowOnly(BOUNDS, "range")
    return if (json.values.any { it is JsonPrimitive && it.isString }) {
        read(FieldMatcher.DatetimeRange.serializer(), json)
    } else {
        read(FieldMatcher.Range.serializer(), json)
    }
}

private fun ring(json: JsonElement): List<GeoPoint> =
    json.asObject("a ring").required("points").asArray("points").map { read(GeoPoint.serializer(), it) }

private fun <T> read(type: DeserializationStrategy<T>, json: JsonElement): T =
    KdrantJson.decodeFromJsonElement(type, json)

private fun unknown(what: String, name: String): Nothing =
    throw SerializationException("'$name' is not a $what this client knows")

private fun JsonObject.allowOnly(names: Set<String>, what: String) {
    val extra = keys - names
    if (extra.isNotEmpty()) {
        throw SerializationException("$what has ${names.joinToString()}, and not ${extra.joinToString()}")
    }
}

private fun JsonObject.only(what: String): Pair<String, JsonElement> =
    entries.singleOrNull()?.let { it.key to it.value }
        ?: throw SerializationException(
            "$what has to say exactly one thing, and this one says ${keys.joinToString().ifEmpty { "nothing" }}",
        )

private fun JsonObject.required(name: String): JsonElement =
    this[name] ?: throw SerializationException("'$name' is missing from $this")

private fun JsonObject.text(name: String): String = (required(name) as? JsonPrimitive)?.takeIf { it.isString }?.content
    ?: throw SerializationException("'$name' has to be a string, was ${this[name]}")

private fun JsonObject.wholeNumber(name: String): Int = (required(name) as? JsonPrimitive)?.intOrNull
    ?: throw SerializationException("'$name' has to be a whole number, was ${this[name]}")

private fun JsonElement.asObject(name: String): JsonObject =
    this as? JsonObject ?: throw SerializationException("$name has to be a JSON object, was $this")

private fun JsonElement.asArray(name: String): JsonArray =
    this as? JsonArray ?: throw SerializationException("'$name' has to be an array, was $this")

private fun JsonElement.asValue(name: String): JsonPrimitive = (this as? JsonPrimitive)?.takeUnless { it is JsonNull }
    ?: throw SerializationException("'$name' takes strings, numbers and booleans, was $this")
