package dev.kdrant

import dev.kdrant.dsl.FilterBuilder
import dev.kdrant.model.CollectionInfo
import dev.kdrant.model.Condition
import dev.kdrant.model.FieldMatcher
import dev.kdrant.model.Filter
import dev.kdrant.model.PayloadIndexInfo
import dev.kdrant.model.PayloadIndexParams
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull

/**
 * A condition of a filter that no payload index of the collection can answer.
 *
 * Qdrant answers it all the same, and correctly, by reading the payload of every point the search looks
 * at. That is why nobody notices: the query is fast over ten thousand points and it is the incident over
 * ten million. [indexGaps] finds these before that.
 */
public data class IndexGap(
    /** The field, written the way an index on it would name it: `authors[].name` inside a nested condition. */
    public val key: String,

    /** What the filter does with the field, such as `match`, `range` or `prefix match`. */
    public val condition: String,

    /** The type of the index the field does have, or `null` when it has none. */
    public val index: String?,

    /**
     * The indexes that would answer the condition. Any one of them is enough, and each can be passed to
     * `createPayloadIndex` as it is. Empty for a substring match, which reads every value of the field
     * whatever index there is.
     */
    public val needs: List<PayloadIndexParams>,
) {
    /** The whole diagnosis in one sentence, for a test failure or a log line. */
    override fun toString(): String {
        val have = if (index == null) "has no index" else "has a $index index, which cannot answer it"
        val want = when {
            needs.isEmpty() -> "No index can."
            needs.size == ANY_INDEX.size -> "Any index would."
            else -> "It needs ${needs.joinToString(" or ") { it.label() }}."
        }
        return "'$key' is filtered by $condition and $have. $want"
    }
}

/**
 * The conditions of [filter] that this collection's payload indexes cannot answer: the ones on a field with
 * no index, and the ones on a field whose index is of the wrong kind. A keyword index does not answer a
 * range, and an integer index created for lookups does not either.
 *
 * Reads nothing but the [CollectionInfo.payloadSchema] already here. An index of a type this version does
 * not know is taken to answer whatever is asked of it.
 */
public fun CollectionInfo.indexGaps(filter: Filter): List<IndexGap> =
    filter.demands(prefix = "").filterNot { demand ->
        val index = payloadSchema[demand.key]
        index != null && (index.schemaType == null || demand.needs.any { index.answers(it) })
    }.map { IndexGap(it.key, it.condition, payloadSchema[it.key]?.dataType, it.needs) }.distinct()

/**
 * Fetches [collection] and names every condition of the filter its payload indexes cannot answer. See
 * [IndexGap].
 *
 * Made to be called from a test, over the filters an application really sends:
 *
 * ```kotlin
 * assertEquals(emptyList(), qdrant.indexGaps("docs") { must { "lang" eq "en"; "year" gte 2020 } })
 * ```
 *
 * No search does this on its own. Checking costs a request, and the mistake is made once, where the filter
 * is written.
 */
public suspend fun QdrantClient.indexGaps(
    collection: String,
    filter: FilterBuilder.() -> Unit,
): List<IndexGap> = getCollection(collection).indexGaps(FilterBuilder().apply(filter).build())

private class Demand(val key: String, val condition: String, val needs: List<PayloadIndexParams>)

private val ANY_INDEX: List<PayloadIndexParams> = listOf(
    PayloadIndexParams.Keyword(),
    PayloadIndexParams.Integer(),
    PayloadIndexParams.Float(),
    PayloadIndexParams.Bool(),
    PayloadIndexParams.Datetime(),
    PayloadIndexParams.Uuid(),
    PayloadIndexParams.Geo(),
    PayloadIndexParams.Text(),
)

private fun Filter.demands(prefix: String): List<Demand> =
    (must.orEmpty() + should.orEmpty() + mustNot.orEmpty() + minShould?.conditions.orEmpty())
        .flatMap { it.demands(prefix) }

private fun Condition.demands(prefix: String): List<Demand> = when (this) {
    is Condition.Field -> listOf(matcher.demand(prefix + key))
    is Condition.IsEmpty -> listOf(Demand(prefix + key, "is_empty", ANY_INDEX))
    is Condition.IsNull -> listOf(Demand(prefix + key, "is_null", ANY_INDEX))
    // The server looks for the index under the path of the array's elements, however the key was written.
    is Condition.Nested -> filter.demands("$prefix${key.removeSuffix("[]")}[].")
    is Condition.Sub -> filter.demands(prefix)
    is Condition.HasId, is Condition.HasVector, is Condition.Slice -> emptyList()
}

private fun FieldMatcher.demand(key: String): Demand = when (this) {
    is FieldMatcher.Match -> Demand(key, "match", equalityIndexes(listOf(value)))
    is FieldMatcher.MatchAny -> Demand(key, "match any", equalityIndexes(values))
    is FieldMatcher.MatchExcept -> Demand(key, "match except", equalityIndexes(values))
    is FieldMatcher.MatchText -> Demand(key, "text match", listOf(PayloadIndexParams.Text()))
    is FieldMatcher.MatchTextAny -> Demand(key, "text match", listOf(PayloadIndexParams.Text()))
    is FieldMatcher.MatchPhrase ->
        Demand(key, "phrase match", listOf(PayloadIndexParams.Text(phraseMatching = true)))
    is FieldMatcher.MatchPrefix -> Demand(key, "prefix match", listOf(PayloadIndexParams.Keyword(prefix = true)))
    is FieldMatcher.MatchSubstring -> Demand(key, "substring match", emptyList())
    is FieldMatcher.Range ->
        Demand(key, "range", listOf(PayloadIndexParams.Integer(range = true), PayloadIndexParams.Float()))
    is FieldMatcher.DatetimeRange -> Demand(key, "datetime range", listOf(PayloadIndexParams.Datetime()))
    is FieldMatcher.ValuesCount -> Demand(key, "values_count", ANY_INDEX)
    is FieldMatcher.GeoBoundingBox -> Demand(key, "geo bounding box", listOf(PayloadIndexParams.Geo()))
    is FieldMatcher.GeoRadius -> Demand(key, "geo radius", listOf(PayloadIndexParams.Geo()))
    is FieldMatcher.GeoPolygon -> Demand(key, "geo polygon", listOf(PayloadIndexParams.Geo()))
}

/** What answers equality depends on the values: a UUID can be served as a keyword or as a UUID. */
private fun equalityIndexes(values: List<JsonPrimitive>): List<PayloadIndexParams> = when {
    values.all { it.isString } -> buildList {
        add(PayloadIndexParams.Keyword())
        if (values.isNotEmpty() && values.all { UUID.matches(it.content) }) add(PayloadIndexParams.Uuid())
    }
    values.all { !it.isString && it.booleanOrNull != null } -> listOf(PayloadIndexParams.Bool())
    values.all { !it.isString && it.longOrNull != null } -> listOf(PayloadIndexParams.Integer(lookup = true))
    else -> emptyList()
}

private val UUID = Regex("[0-9a-fA-F]{8}(-?)[0-9a-fA-F]{4}\\1[0-9a-fA-F]{4}\\1[0-9a-fA-F]{4}\\1[0-9a-fA-F]{12}")

/**
 * Whether an index does what [need] asks. An index built from its type alone has no parameters to read, and
 * then the server's defaults hold: both halves of an integer index, neither prefixes nor phrases.
 */
private fun PayloadIndexInfo.answers(need: PayloadIndexParams): Boolean = when (need) {
    is PayloadIndexParams.Keyword ->
        dataType == "keyword" && (need.prefix != true || (params as? PayloadIndexParams.Keyword)?.prefix == true)
    is PayloadIndexParams.Integer -> {
        val built = params as? PayloadIndexParams.Integer
        dataType == "integer" &&
            (need.lookup != true || built?.lookup != false) &&
            (need.range != true || built?.range != false)
    }
    is PayloadIndexParams.Text ->
        dataType == "text" &&
            (need.phraseMatching != true || (params as? PayloadIndexParams.Text)?.phraseMatching == true)
    is PayloadIndexParams.Float -> dataType == "float"
    is PayloadIndexParams.Geo -> dataType == "geo"
    is PayloadIndexParams.Bool -> dataType == "bool"
    is PayloadIndexParams.Datetime -> dataType == "datetime"
    is PayloadIndexParams.Uuid -> dataType == "uuid"
}

private fun PayloadIndexParams.label(): String = when (this) {
    is PayloadIndexParams.Keyword -> if (prefix == true) "a keyword index with prefix matching" else "a keyword index"
    is PayloadIndexParams.Integer -> when {
        range == true -> "an integer index that serves ranges"
        lookup == true -> "an integer index that serves lookups"
        else -> "an integer index"
    }
    is PayloadIndexParams.Text ->
        if (phraseMatching == true) "a text index with phrase matching" else "a text index"
    is PayloadIndexParams.Float -> "a float index"
    is PayloadIndexParams.Geo -> "a geo index"
    is PayloadIndexParams.Bool -> "a bool index"
    is PayloadIndexParams.Datetime -> "a datetime index"
    is PayloadIndexParams.Uuid -> "a uuid index"
}
