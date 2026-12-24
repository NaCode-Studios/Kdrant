@file:Suppress("LongMethod") // Lists of scenarios. There is no logic in them to take apart.

package dev.kdrant.testkit

import dev.kdrant.dsl.FilterBuilder
import dev.kdrant.dsl.SearchBuilder
import dev.kdrant.dsl.filter
import dev.kdrant.dsl.payloadOf
import dev.kdrant.model.Direction
import dev.kdrant.model.Expression
import dev.kdrant.model.GeoPoint
import dev.kdrant.model.InferenceInput
import dev.kdrant.model.PointId
import dev.kdrant.model.QuantizationSearchParams
import dev.kdrant.model.QueryInterface
import dev.kdrant.model.RecommendStrategy
import dev.kdrant.model.ShardKey
import dev.kdrant.model.WithLookup
import dev.kdrant.model.WithPayload
import dev.kdrant.model.WithVector
import kotlinx.serialization.json.JsonPrimitive

private val here = GeoPoint(lon = 9.0, lat = 45.0)
private val square = listOf(here, GeoPoint(9.0, 46.0), GeoPoint(10.0, 46.0), here)

/** Every kind of query, and everything a search can be told besides the query. */
internal fun MutableList<RequestScenario>.searches() {
    query("fusion by rank") { twoPrefetches(); rrf(k = 60, weights = listOf(2f, 1f)) }
    query("fusion by rank, plain") { twoPrefetches(); rrf() }
    query("fusion by score") { twoPrefetches(); dbsf() }
    query("weighted fusion by score") { twoPrefetches(); dbsf(listOf(2f, 1f)); withPrefetchScores = true }
    query("order") { orderBy("year", Direction.DESC) }
    query("sample") { sample() }
    query("text") { queryText("what to look for", field = "body", k = 1.2f, b = 0.75f) }
    query("bm25 vector") { queryBm25("what to look for", everyBm25Option); using = "bm25" }
    query("multivector") { queryMulti(listOf(listOf(0.1f), listOf(0.2f))) }
    query("image") {
        query(QueryInterface.Inference(InferenceInput.Image(JsonPrimitive("https://example.com/a"), "a/model")))
    }
    query("object") { query(QueryInterface.Inference(InferenceInput.Custom(payloadOf("a" to 1), "a/model"))) }
    RecommendStrategy.entries.forEach { choice ->
        query("recommend by $choice") {
            recommend { positive(PointId.num(1)); negative(listOf(0.1f)); strategy = choice }
            lookupFrom("other", vector = "title", shardKey = ShardKey.of("acme"))
        }
    }
    query("discover") {
        discover {
            target(PointId.num(1))
            context(QueryInterface.ById(PointId.num(2)), QueryInterface.ById(PointId.num(3)))
        }
    }
    query("context") {
        context { pair(QueryInterface.ById(PointId.num(2)), QueryInterface.ById(PointId.num(3))) }
    }
    query("prefetch within a prefetch") {
        prefetch {
            prefetch { query(0.1f); limit = 100; using = "small" }
            query(0.1f, 0.2f)
            using = "large"
            limit = 50
            scoreThreshold = 0.2
            filter { must { "lang" eq "en" } }
            params { hnswEf = 64 }
            lookupFrom("other", vector = "title", shardKey = ShardKey.of("acme"))
        }
        rrf()
    }
    query("search parameters") {
        query(0.1f)
        withVectors("title")
        params {
            indexedOnly = true
            maxSparseDims = 32
            quantization = QuantizationSearchParams(ignore = false, rescore = true, oversampling = 2.0)
            acorn(maxSelectivity = 0.4)
        }
    }
    query("every matcher") { sample(); filter { everyMatcher() } }
    query("every function") { twoPrefetches(); formula(everyFunction()) }
    scenario("searchWithEveryOption") { c -> c.withOptions(everyOption).search("docs") { query(0.1f) } }
    scenario("searchBatchWithEveryOption") { c ->
        c.withOptions(everyOption).searchBatch("docs") { search { query(0.1f) } }
    }
    scenario("searchBatchOutcomes") { c -> c.searchBatchOutcomes("docs") { search { query(0.1f) } } }
    groupsAndMatrix()
}

private fun MutableList<RequestScenario>.query(name: String, configure: SearchBuilder.() -> Unit) {
    scenario("query by $name") { c -> c.search("docs", configure) }
}

private fun SearchBuilder.twoPrefetches() {
    prefetch { query(listOf(0.1f)); limit = 50 }
    prefetch { querySparse(listOf(1), listOf(0.5f)); using = "bm25"; limit = 50 }
}

private fun FilterBuilder.everyMatcher() {
    must {
        "count" eq 3
        "open" eq true
        matchAny("year", 2025, 2026)
        matchExcept("lang", "xx")
        matchExcept("year", 1999)
        matchTextAny("body", "vector search")
        matchPhrase("body", "vector search")
        matchPrefix("sku", "AB-")
        matchSubstring("sku", "42")
        range("price", gt = 1.0, gte = 1.5, lt = 9.0, lte = 8.5)
        datetimeRange(
            "at",
            gt = "2026-01-01T00:00:00Z",
            gte = "2026-01-02T00:00:00Z",
            lt = "2026-12-31T00:00:00Z",
            lte = "2026-12-30T00:00:00Z",
        )
        valuesCount("tags", gt = 1, gte = 2, lt = 9, lte = 8)
        geoBoundingBox("home", topLeft = GeoPoint(9.0, 46.0), bottomRight = GeoPoint(10.0, 45.0))
        geoPolygon("home", exterior = square, interiors = listOf(square))
        isNull("draft")
        hasVector("title")
        filter { should { "a" eq 1 } }
    }
}

private fun everyFunction(): Expression = Expression.sum(
    Expression.Abs(Expression.key("a")),
    Expression.Neg(Expression.key("a")),
    Expression.Exp(Expression.key("a")),
    Expression.Ln(Expression.key("a")),
    Expression.Log10(Expression.key("a")),
    Expression.condition(filter { must { "lang" eq "en" } }),
    Expression.linDecay(Expression.key("a"), target = Expression.of(1), scale = 10.0, midpoint = 0.5),
    Expression.gaussDecay(
        Expression.DatetimeKey("at"),
        target = Expression.Datetime("2026-01-01T00:00:00Z"),
        scale = 86_400.0,
        midpoint = 0.5,
    ),
)

private fun MutableList<RequestScenario>.groupsAndMatrix() {
    scenario("searchGroupsWithEveryOption") { c ->
        c.withOptions(everyOption).searchGroups(
            "docs",
            groupBy = "doc_id",
            withLookup = WithLookup("documents", WithPayload.include("title"), WithVector.include("title")),
        ) {
            prefetch { query(0.1f); limit = 50 }
            query(0.1f, 0.2f)
            using = "title"
            scoreThreshold = 0.5
            withPayload = WithPayload.All
            withVectors("title")
            filter { must { "lang" eq "en" } }
            params { hnswEf = 64 }
            lookupFrom("other")
        }
    }
    scenario("searchMatrixPairsWithEveryOption") { c ->
        c.withOptions(everyOption).searchMatrixPairs("docs") { using = "title" }
    }
    scenario("searchMatrixOffsetsWithEveryOption") { c ->
        c.withOptions(everyOption).searchMatrixOffsets("docs") { using = "title" }
    }
}
