package dev.kdrant.inmemory

import dev.kdrant.KdrantException
import dev.kdrant.model.Condition
import dev.kdrant.model.FieldMatcher
import dev.kdrant.model.Filter
import dev.kdrant.model.GeoPoint
import dev.kdrant.model.PointId
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * Whether a point is one the filter asks for. Reads payloads the way Qdrant does on a field with no index,
 * so a number written `7.0` is not the integer 7 and the words of a text are matched one array element at a
 * time.
 */
internal fun Filter.holds(point: StoredPoint?, payload: JsonObject): Boolean {
    fun Condition.holds() = holds(point, payload)
    val needed = minShould?.minCount ?: 0
    if (minShould != null && needed < 1) throw KdrantException.InvalidRequest("min_count must be greater than 0")
    return must.orEmpty().all { it.holds() } &&
        mustNot.orEmpty().none { it.holds() } &&
        (should.isNullOrEmpty() || should.orEmpty().any { it.holds() }) &&
        minShould?.conditions.orEmpty().count { it.holds() } >= needed
}

/** [point] is null inside a nested condition, where Qdrant finds nothing by id, by vector or by slice. */
private fun Condition.holds(point: StoredPoint?, payload: JsonObject): Boolean = when (this) {
    is Condition.Field -> matcher.holds(payload, parsePath(key))
    is Condition.IsEmpty -> payload.at(parsePath(key)).all { it.size() == 0 }
    is Condition.IsNull -> payload.valuesAt(parsePath(key)).any { it is JsonNull }
    is Condition.HasId -> point != null && ids.any { it.canonical() == point.id }
    is Condition.HasVector -> point != null && name in point.vectors
    is Condition.Slice -> point != null && point.id.hash().mod(total) == index
    is Condition.Nested -> {
        val path = parsePath(key)
        val elements = if (path.last() === Step.Each) path else path + Step.Each
        payload.at(elements).any { it is JsonObject && filter.holds(point = null, payload = it) }
    }
    is Condition.Sub -> filter.holds(point, payload)
}

private fun FieldMatcher.holds(payload: JsonObject, path: List<Step>): Boolean {
    if (this is FieldMatcher.ValuesCount) {
        return payload.at(path).ifEmpty { listOf(JsonNull) }.any { value ->
            val size = value.size()
            size.within(gt, gte, lt, lte)
        }
    }
    return payload.valuesAt(path).any(test())
}

private fun FieldMatcher.test(): (JsonElement) -> Boolean = when (this) {
    is FieldMatcher.Match -> listOf(value).equalTo().let { wanted -> { it.scalar() in wanted } }
    is FieldMatcher.MatchAny -> values.equalTo().let { wanted -> { it.scalar() in wanted } }
    is FieldMatcher.MatchExcept -> values.equalTo().let { barred -> { it !is JsonNull && it.scalar() !in barred } }
    is FieldMatcher.MatchText -> wordTest(text) { words, wanted -> words.containsAll(wanted) }
    is FieldMatcher.MatchTextAny -> wordTest(text) { words, wanted -> words.any(wanted::contains) }
    is FieldMatcher.MatchPhrase -> wordTest(text) { words, wanted -> words.windowed(wanted.size).any { it == wanted } }
    is FieldMatcher.MatchPrefix -> { value -> value.text { it.startsWith(prefix) } }
    is FieldMatcher.MatchSubstring -> { value -> value.text { substring in it } }
    is FieldMatcher.Range -> { value -> value.number()?.within(gt, gte, lt, lte) ?: false }
    is FieldMatcher.DatetimeRange -> datetimeTest()
    is FieldMatcher.GeoBoundingBox -> geoTest { contains(it) }
    is FieldMatcher.GeoRadius -> geoTest { center.metresTo(it) <= radius }
    is FieldMatcher.GeoPolygon ->
        geoTest { exterior.surrounds(it) && interiors.none { hole -> hole.surrounds(it) } }
    is FieldMatcher.ValuesCount -> error("counted before the values are read")
}

/** A query with no word in it finds nothing. */
private fun wordTest(
    query: String,
    matches: (words: List<String>, wanted: List<String>) -> Boolean,
): (JsonElement) -> Boolean {
    val wanted = query.words()
    return { value -> value.text { wanted.isNotEmpty() && matches(it.words(), wanted) } }
}

private fun geoTest(matches: (GeoPoint) -> Boolean): (JsonElement) -> Boolean =
    { value -> value.geo()?.let(matches) ?: false }

private fun FieldMatcher.DatetimeRange.datetimeTest(): (JsonElement) -> Boolean {
    fun bound(text: String?) =
        text?.let { micros(it) ?: throw KdrantException.InvalidRequest("'$it' is not a datetime") }
    val (above, from) = bound(gt) to bound(gte)
    val (below, to) = bound(lt) to bound(lte)
    return { value -> value.text { text -> micros(text)?.within(above, from, below, to) ?: false } }
}

private fun <T : Comparable<T>> T.within(gt: T?, gte: T?, lt: T?, lte: T?): Boolean =
    (gt == null || this > gt) &&
        (gte == null || this >= gte) &&
        (lt == null || this < lt) &&
        (lte == null || this <= lte)

/** How many values a field holds, as `values_count` and `is_empty` see it. */
private fun JsonElement.size(): Int = when (this) {
    is JsonNull -> 0
    is JsonArray -> size
    else -> 1
}

// --- Values --------------------------------------------------------------------------------------

private val INTEGER = Regex("-?\\d+")

/** A string, a boolean or an integer, which is what Qdrant compares for equality. Null for anything else. */
internal fun JsonElement.scalar(): Any? = when {
    this !is JsonPrimitive || this is JsonNull -> null
    isString -> content
    content == "true" || content == "false" -> content == "true"
    INTEGER.matches(content) -> content.toLongOrNull()
    else -> null
}

internal fun JsonElement.number(): Double? =
    (this as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.content?.toDoubleOrNull()

private fun List<JsonPrimitive>.equalTo(): Set<Any> = mapTo(mutableSetOf()) {
    it.scalar() ?: throw KdrantException.InvalidRequest("a match compares text, integers and booleans, not $it")
}

private inline fun JsonElement.text(test: (String) -> Boolean): Boolean =
    this is JsonPrimitive && isString && test(content)

private fun String.words(): List<String> =
    lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

private val DATETIME = Regex("""(\d{4}-\d{2}-\d{2})(?:[T ](\d{2}:\d{2})(:\d{2}(?:\.\d+)?)?)?\s*(Z|[+-]\d{2}:?\d{2})?""")

/** Microseconds since 1970, in any of the forms Qdrant reads: a date alone, no seconds, no offset. */
@OptIn(ExperimentalTime::class)
internal fun micros(text: String): Long? {
    val parts = DATETIME.matchEntire(text)?.groupValues ?: return null
    fun part(group: Int, default: String) = parts[group].ifEmpty { default }
    val full = "${parts[1]}T${part(2, "00:00")}${part(3, ":00")}${part(4, "Z")}"
    return Instant.parseOrNull(full)?.let { it.epochSeconds * 1_000_000 + it.nanosecondsOfSecond / 1_000 }
}

// --- Geography -----------------------------------------------------------------------------------

private const val EARTH_RADIUS_METRES = 6_371_008.8

private fun JsonElement.geo(): GeoPoint? = (this as? JsonObject)?.let {
    GeoPoint(lon = it["lon"]?.number() ?: return null, lat = it["lat"]?.number() ?: return null)
}

private fun GeoPoint.metresTo(other: GeoPoint): Double {
    fun Double.radians() = this * PI / 180
    val vertical = sin((other.lat - lat).radians() / 2)
    val horizontal = sin((other.lon - lon).radians() / 2)
    val a = vertical * vertical + cos(lat.radians()) * cos(other.lat.radians()) * horizontal * horizontal
    return 2 * EARTH_RADIUS_METRES * asin(sqrt(a))
}

/** A box whose left edge is east of its right one goes across the date line. */
private fun FieldMatcher.GeoBoundingBox.contains(point: GeoPoint): Boolean {
    val (left, right) = topLeft.lon to bottomRight.lon
    val across = if (left <= right) point.lon > left && point.lon < right else point.lon > left || point.lon < right
    return across && point.lat < topLeft.lat && point.lat > bottomRight.lat
}

private fun List<GeoPoint>.surrounds(point: GeoPoint): Boolean = zipWithNext().count { (a, b) ->
    (a.lat > point.lat) != (b.lat > point.lat) &&
        point.lon < (b.lon - a.lon) * (point.lat - a.lat) / (b.lat - a.lat) + a.lon
} % 2 == 1

// --- Ids -----------------------------------------------------------------------------------------

private val UUID = Regex("([0-9a-f]{8})-?([0-9a-f]{4})-?([0-9a-f]{4})-?([0-9a-f]{4})-?([0-9a-f]{12})")

/** One spelling per id, so a UUID written in capitals or without dashes is the point it was written for. */
internal fun PointId.canonical(): PointId = when (this) {
    is PointId.Num -> this
    is PointId.Uuid -> {
        val parts = UUID.matchEntire(value.lowercase())
            ?: throw KdrantException.InvalidRequest("'$value' is not a UUID, so it is not a point id")
        PointId.Uuid(parts.groupValues.drop(1).joinToString("-"))
    }
}

/** Numbers first, then UUIDs: the order a scroll goes in. */
internal val ID_ORDER: Comparator<PointId> = Comparator { a, b ->
    when {
        a is PointId.Num && b is PointId.Num -> a.value.compareTo(b.value)
        a is PointId.Uuid && b is PointId.Uuid -> a.value.compareTo(b.value)
        else -> if (a is PointId.Num) -1 else 1
    }
}

/** Spreads neighbouring ids over the slices. Not Qdrant's own hash, so a slice holds other points there. */
private fun PointId.hash(): Int {
    val text = when (this) {
        is PointId.Num -> value.toString()
        is PointId.Uuid -> value
    }
    return text.fold(17) { hash, char -> (hash xor char.code) * 16_777_619 }.let { it xor (it ushr 15) }
}
