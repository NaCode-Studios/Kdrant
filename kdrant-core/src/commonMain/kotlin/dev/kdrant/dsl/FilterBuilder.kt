package dev.kdrant.dsl

import dev.kdrant.KdrantDsl
import dev.kdrant.model.Condition
import dev.kdrant.model.FieldMatcher
import dev.kdrant.model.Filter
import dev.kdrant.model.GeoPoint
import dev.kdrant.model.MinShould
import dev.kdrant.model.PointId
import dev.kdrant.payload.DatetimeKey
import dev.kdrant.payload.GeoKey
import dev.kdrant.payload.MatchKey
import dev.kdrant.payload.PayloadKey
import dev.kdrant.payload.PayloadKeys
import dev.kdrant.payload.RangeKey
import dev.kdrant.payload.StringKey
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Instant

/** Builds a [Filter] from the given clauses. */
public fun filter(configure: FilterBuilder.() -> Unit): Filter =
    FilterBuilder().apply(configure).build()

/**
 * True when this filter says nothing and so matches every point, at whatever depth it says it. A clause that
 * holds an empty sub-filter has a condition and still lets everything through, and `should` needs only one of
 * those to stop meaning anything.
 */
internal fun Filter.isEmptyFilter(): Boolean =
    must.orEmpty().all { it.isEmptyFilter() } &&
        (should.isNullOrEmpty() || should.any { it.isEmptyFilter() }) &&
        mustNot.isNullOrEmpty() &&
        (minShould == null || minShould.conditions.count { it.isEmptyFilter() } >= minShould.minCount)

private fun Condition.isEmptyFilter(): Boolean = this is Condition.Sub && filter.isEmptyFilter()

/** Refuses an empty filter where one decides which points a write may change: it would let through them all. */
internal fun Filter.requireConditions(what: String): Unit =
    require(!isEmptyFilter()) { "$what requires at least one condition; an empty filter would match every point" }

/** DSL for a [Filter]'s four clauses: [must], [should], [mustNot], [minShould]. */
@KdrantDsl
public class FilterBuilder {
    private var must: MutableList<Condition>? = null
    private var should: MutableList<Condition>? = null
    private var mustNot: MutableList<Condition>? = null
    private var minShould: MinShould? = null

    /** All listed conditions must match (AND). Repeatable — conditions accumulate. */
    public fun must(configure: ClauseBuilder.() -> Unit) {
        must = (must ?: mutableListOf()).apply { addAll(ClauseBuilder().apply(configure).build()) }
    }

    /** At least one listed condition must match (OR). Repeatable — conditions accumulate. */
    public fun should(configure: ClauseBuilder.() -> Unit) {
        should = (should ?: mutableListOf()).apply { addAll(ClauseBuilder().apply(configure).build()) }
    }

    /** No listed condition may match (NOR). Repeatable — conditions accumulate. */
    public fun mustNot(configure: ClauseBuilder.() -> Unit) {
        mustNot = (mustNot ?: mutableListOf()).apply { addAll(ClauseBuilder().apply(configure).build()) }
    }

    /** At least [minCount] of the listed conditions must match. May be set once per filter. */
    public fun minShould(minCount: Int, configure: ClauseBuilder.() -> Unit) {
        check(minShould == null) { "minShould can only be set once per filter" }
        minShould = MinShould(ClauseBuilder().apply(configure).build(), minCount)
    }

    internal fun build(): Filter = Filter(
        // Normalize empty clause lists to null: an empty block (`must { }`, or `must { if (cond) ... }`
        // with cond false at runtime) must never serialize to a match-all filter — on delete-by-filter
        // that would wipe the entire collection.
        must = must.takeUnless { it.isNullOrEmpty() },
        should = should.takeUnless { it.isNullOrEmpty() },
        mustNot = mustNot.takeUnless { it.isNullOrEmpty() },
        minShould = minShould?.takeIf { it.conditions.isNotEmpty() },
    )
}

/**
 * DSL for the conditions inside a filter clause. Offers both function-style
 * (`match("city", "London")`, `range("price", gte = 100.0)`) and infix-style
 * (`"city" eq "London"`, `"price" between 100.0..450.0`) entry points.
 */
@KdrantDsl
public class ClauseBuilder {
    private val conditions: MutableList<Condition> = mutableListOf()

    private fun add(condition: Condition) {
        conditions += condition
    }

    // --- Exact match ---------------------------------------------------------------------------

    /** Exact value match. [value] must be a String, Number or Boolean. */
    public fun match(key: String, value: Any) {
        add(Condition.Field(key, FieldMatcher.Match(scalar(value))))
    }

    /** Infix form of [match]. */
    public infix fun String.eq(value: Any): Unit = match(this, value)

    // --- Set membership ------------------------------------------------------------------------

    /** Value-in-set (`any`). Each value must be a String, Number or Boolean. */
    public fun matchAny(key: String, values: Collection<Any>) {
        require(values.isNotEmpty()) { "matchAny on '$key' needs at least one value" }
        add(Condition.Field(key, FieldMatcher.MatchAny(values.map(::scalar))))
    }

    /** Value-in-set (`any`). */
    public fun matchAny(key: String, vararg values: Any): Unit = matchAny(key, values.toList())

    /** Value-not-in-set (`except`). */
    public fun matchExcept(key: String, values: Collection<Any>) {
        require(values.isNotEmpty()) { "matchExcept on '$key' needs at least one value" }
        add(Condition.Field(key, FieldMatcher.MatchExcept(values.map(::scalar))))
    }

    /** Value-not-in-set (`except`). */
    public fun matchExcept(key: String, vararg values: Any): Unit = matchExcept(key, values.toList())

    // --- Full text -----------------------------------------------------------------------------

    /** Full-text match: all tokens present. */
    public fun matchText(key: String, text: String) {
        add(Condition.Field(key, FieldMatcher.MatchText(text)))
    }

    /** Full-text match: at least one token present. */
    public fun matchTextAny(key: String, text: String) {
        add(Condition.Field(key, FieldMatcher.MatchTextAny(text)))
    }

    /** Exact phrase match (order matters). */
    public fun matchPhrase(key: String, text: String) {
        add(Condition.Field(key, FieldMatcher.MatchPhrase(text)))
    }

    /**
     * Keyword prefix match. Byte-wise and case-sensitive, like exact keyword matching.
     *
     * A keyword index built with `prefixMatching = true` serves this from the index; without one the
     * condition is still correct and is checked point by point. Strict mode is the exception: with
     * `unindexedFilteringRetrieve` or `unindexedFilteringUpdate` off, a prefix condition on a field
     * with no prefix-enabled index is refused rather than run.
     */
    public fun matchPrefix(key: String, prefix: String) {
        require(prefix.isNotEmpty()) { "matchPrefix on '$key' needs a non-empty prefix" }
        add(Condition.Field(key, FieldMatcher.MatchPrefix(prefix)))
    }

    /**
     * Keyword substring match: the value contains [substring] somewhere. Byte-wise and case-sensitive,
     * like [matchPrefix], and unlike [matchText] it does not tokenize. Needs Qdrant 1.19.2.
     */
    public fun matchSubstring(key: String, substring: String) {
        require(substring.isNotEmpty()) { "matchSubstring on '$key' needs a non-empty substring" }
        add(Condition.Field(key, FieldMatcher.MatchSubstring(substring)))
    }

    // --- Numeric range -------------------------------------------------------------------------

    /** Numeric range condition; provide any subset of bounds. */
    public fun range(
        key: String,
        gt: Number? = null,
        gte: Number? = null,
        lt: Number? = null,
        lte: Number? = null,
    ) {
        require(gt != null || gte != null || lt != null || lte != null) {
            "range on '$key' needs at least one bound (gt/gte/lt/lte)"
        }
        add(
            Condition.Field(
                key,
                FieldMatcher.Range(gt?.toDouble(), gte?.toDouble(), lt?.toDouble(), lte?.toDouble()),
            ),
        )
    }

    public infix fun String.gt(value: Number): Unit = range(this, gt = value)
    public infix fun String.gte(value: Number): Unit = range(this, gte = value)
    public infix fun String.lt(value: Number): Unit = range(this, lt = value)
    public infix fun String.lte(value: Number): Unit = range(this, lte = value)

    /** Inclusive numeric range, e.g. `"price" between 100.0..450.0`. */
    public infix fun String.between(bounds: ClosedFloatingPointRange<Double>): Unit =
        range(this, gte = bounds.start, lte = bounds.endInclusive)

    // --- Datetime range (RFC 3339) -------------------------------------------------------------

    /** RFC 3339 datetime range condition; provide any subset of bounds. */
    public fun datetimeRange(
        key: String,
        gt: String? = null,
        gte: String? = null,
        lt: String? = null,
        lte: String? = null,
    ) {
        require(gt != null || gte != null || lt != null || lte != null) {
            "datetimeRange on '$key' needs at least one bound (gt/gte/lt/lte)"
        }
        add(Condition.Field(key, FieldMatcher.DatetimeRange(gt, gte, lt, lte)))
    }

    // --- Values count --------------------------------------------------------------------------

    /** Condition on the number of values in an array field. */
    public fun valuesCount(
        key: String,
        gt: Int? = null,
        gte: Int? = null,
        lt: Int? = null,
        lte: Int? = null,
    ) {
        require(gt != null || gte != null || lt != null || lte != null) {
            "valuesCount on '$key' needs at least one bound (gt/gte/lt/lte)"
        }
        add(Condition.Field(key, FieldMatcher.ValuesCount(gt, gte, lt, lte)))
    }

    // --- Geo -----------------------------------------------------------------------------------

    /** Points within the given bounding box. */
    public fun geoBoundingBox(key: String, topLeft: GeoPoint, bottomRight: GeoPoint) {
        add(Condition.Field(key, FieldMatcher.GeoBoundingBox(topLeft, bottomRight)))
    }

    /** Points within [radius] metres of [center]. */
    public fun geoRadius(key: String, center: GeoPoint, radius: Double) {
        add(Condition.Field(key, FieldMatcher.GeoRadius(center, radius)))
    }

    /** Points inside [exterior] and outside every ring in [interiors]. */
    public fun geoPolygon(
        key: String,
        exterior: List<GeoPoint>,
        interiors: List<List<GeoPoint>> = emptyList(),
    ) {
        add(Condition.Field(key, FieldMatcher.GeoPolygon(exterior, interiors)))
    }

    // --- Special conditions --------------------------------------------------------------------

    /** Field missing, null, or an empty array. */
    public fun isEmpty(key: String): Unit = add(Condition.IsEmpty(key))

    /** Field present but null. */
    public fun isNull(key: String): Unit = add(Condition.IsNull(key))

    /** Point id is one of [ids]. */
    public fun hasId(ids: List<PointId>) {
        require(ids.isNotEmpty()) { "hasId needs at least one id" }
        add(Condition.HasId(ids))
    }

    /** Point id is one of [ids]. */
    public fun hasId(vararg ids: PointId): Unit = hasId(ids.toList())

    /** The named vector is present (`""` for the anonymous vector). */
    public fun hasVector(name: String): Unit = add(Condition.HasVector(name))

    /** Select one of [total] deterministic point-id slices, for parallel scrolls or reproducible samples. */
    public fun slice(index: Int, total: Int) {
        require(total > 0) { "slice total must be > 0, was $total" }
        require(index in 0 until total) { "slice index must be in 0 until $total, was $index" }
        add(Condition.Slice(index, total))
    }

    /** Sub-filter evaluated per element of the array field [key]. */
    public fun nested(key: String, configure: FilterBuilder.() -> Unit): Unit =
        add(Condition.Nested(key, FilterBuilder().apply(configure).build()))

    /** A nested boolean sub-filter as a single condition (for grouping / de Morgan expressions). */
    public fun filter(configure: FilterBuilder.() -> Unit): Unit =
        add(Condition.Sub(FilterBuilder().apply(configure).build()))

    // --- Typed keys, as generated from a TypedPayload class ------------------------------------

    /** The value of the key is [value]. */
    public infix fun <T : Any> MatchKey<T>.eq(value: T): Unit = match(path, encoded(value))

    /** The value of [key] is one of [values]. */
    public fun <T : Any> matchAny(key: MatchKey<T>, values: Collection<T>): Unit =
        matchAny(key.path, values.map(key::encoded))

    /** The value of [key] is one of [values]. */
    public fun <T : Any> matchAny(key: MatchKey<T>, vararg values: T): Unit = matchAny(key, values.toList())

    /** [key] has a value that is none of [values]. */
    public fun <T : Any> matchExcept(key: MatchKey<T>, values: Collection<T>): Unit =
        matchExcept(key.path, values.map(key::encoded))

    /** [key] has a value that is none of [values]. */
    public fun <T : Any> matchExcept(key: MatchKey<T>, vararg values: T): Unit = matchExcept(key, values.toList())

    /** Full-text match: all tokens present. */
    public fun matchText(key: StringKey, text: String): Unit = matchText(key.path, text)

    /** Full-text match: at least one token present. */
    public fun matchTextAny(key: StringKey, text: String): Unit = matchTextAny(key.path, text)

    /** Exact phrase match (order matters). */
    public fun matchPhrase(key: StringKey, text: String): Unit = matchPhrase(key.path, text)

    /** Keyword prefix match. Byte-wise and case-sensitive. */
    public fun matchPrefix(key: StringKey, prefix: String): Unit = matchPrefix(key.path, prefix)

    /** Keyword substring match. Byte-wise and case-sensitive. Needs Qdrant 1.19.2. */
    public fun matchSubstring(key: StringKey, substring: String): Unit = matchSubstring(key.path, substring)

    public infix fun RangeKey.gt(value: Number): Unit = range(path, gt = value)
    public infix fun RangeKey.gte(value: Number): Unit = range(path, gte = value)
    public infix fun RangeKey.lt(value: Number): Unit = range(path, lt = value)
    public infix fun RangeKey.lte(value: Number): Unit = range(path, lte = value)

    /** Inclusive numeric range. */
    public infix fun <T> RangeKey.between(bounds: ClosedRange<T>): Unit where T : Number, T : Comparable<T> =
        range(path, gte = bounds.start, lte = bounds.endInclusive)

    public infix fun DatetimeKey.gt(value: Instant): Unit = datetimeRange(path, gt = value.toString())
    public infix fun DatetimeKey.gte(value: Instant): Unit = datetimeRange(path, gte = value.toString())
    public infix fun DatetimeKey.lt(value: Instant): Unit = datetimeRange(path, lt = value.toString())
    public infix fun DatetimeKey.lte(value: Instant): Unit = datetimeRange(path, lte = value.toString())

    /** Condition on the number of values under [key]. */
    public fun valuesCount(
        key: PayloadKey,
        gt: Int? = null,
        gte: Int? = null,
        lt: Int? = null,
        lte: Int? = null,
    ): Unit =
        valuesCount(key.path, gt, gte, lt, lte)

    /** Points within the given bounding box. */
    public fun geoBoundingBox(key: GeoKey, topLeft: GeoPoint, bottomRight: GeoPoint): Unit =
        geoBoundingBox(key.path, topLeft, bottomRight)

    /** Points within [radius] metres of [center]. */
    public fun geoRadius(key: GeoKey, center: GeoPoint, radius: Double): Unit = geoRadius(key.path, center, radius)

    /** Points inside [exterior] and outside every ring in [interiors]. */
    public fun geoPolygon(
        key: GeoKey,
        exterior: List<GeoPoint>,
        interiors: List<List<GeoPoint>> = emptyList(),
    ): Unit = geoPolygon(key.path, exterior, interiors)

    /** Field missing, null, or an empty array. */
    public fun isEmpty(key: PayloadKey): Unit = isEmpty(key.path)

    /** Field present but null. */
    public fun isNull(key: PayloadKey): Unit = isNull(key.path)

    /**
     * Sub-filter evaluated per element of a list of objects. The keys inside are those of the element's own
     * class, `nested(ArticleKeys.authors) { must { AuthorKeys.name eq "Ada"; AuthorKeys.age gte 30 } }`,
     * because each element is matched as if it were the payload.
     */
    public fun nested(keys: PayloadKeys, configure: FilterBuilder.() -> Unit): Unit = nested(keys.path(), configure)

    internal fun build(): List<Condition> = conditions.toList()
}

private fun scalar(value: Any): JsonPrimitive = when {
    // What a typed key encoded.
    value is JsonPrimitive && value !is JsonNull -> value
    value is String -> JsonPrimitive(value)
    value is Boolean -> JsonPrimitive(value)
    value is Number -> JsonPrimitive(value)
    else -> throw IllegalArgumentException(
        "match values must be String, Number or Boolean; got ${value::class.simpleName}: $value",
    )
}
