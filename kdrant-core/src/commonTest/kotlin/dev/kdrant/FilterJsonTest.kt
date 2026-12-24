@file:OptIn(InternalKdrantApi::class)

package dev.kdrant

import dev.kdrant.dsl.filter
import dev.kdrant.internal.InternalKdrantApi
import dev.kdrant.internal.KdrantJson
import dev.kdrant.model.Filter
import dev.kdrant.model.GeoPoint
import dev.kdrant.model.PointId
import dev.kdrant.model.filterFromJson
import kotlinx.serialization.SerializationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class FilterJsonTest {

    private val point = GeoPoint(lon = 9.0, lat = 45.0)
    private val ring = listOf(point, GeoPoint(lon = 10.0, lat = 45.0), GeoPoint(lon = 9.0, lat = 46.0), point)

    private val everything = filter {
        must {
            "lang" eq "it"
            "year" eq 2024
            "open" eq true
            matchAny("tag", "a", "b")
            matchExcept("tag", 1, 2)
            matchText("body", "one two")
            matchTextAny("body", "one two")
            matchPhrase("body", "one two")
            matchPrefix("sku", "AB")
            matchSubstring("sku", "-1")
            "score" between 1.5..2.5
            datetimeRange("at", gte = "2024-01-01T00:00:00Z")
            valuesCount("tag", gte = 2)
        }
        should {
            geoRadius("where", point, 1000.0)
            geoBoundingBox("where", topLeft = point, bottomRight = point)
            geoPolygon("where", exterior = ring, interiors = listOf(ring))
        }
        mustNot {
            isEmpty("a")
            isNull("b")
            hasId(PointId.num(1), PointId.uuid("550e8400-e29b-41d4-a716-446655440000"))
            hasVector("title")
            slice(1, 4)
            nested("authors") { must { "name" eq "Ada" } }
            filter { must { "x" lt 1 } }
        }
        minShould(1) { "lang" eq "it"; "lang" eq "en" }
    }

    @Test
    fun whatTheClientWritesItReadsBack() {
        val json = KdrantJson.encodeToString(Filter.serializer(), everything)
        assertEquals(json, KdrantJson.encodeToString(Filter.serializer(), filterFromJson(json)))
    }

    @Test
    fun aClauseMayBeItsOnlyCondition() {
        assertEquals(
            filterFromJson("""{"must":[{"key":"lang","match":{"value":"it"}}]}"""),
            filterFromJson("""{"must":{"key":"lang","match":{"value":"it"}}}"""),
        )
    }

    /** Each of these read leniently is a filter that lets more through than its author wrote. */
    @Test
    fun aNameItDoesNotKnowIsAnErrorThatSaysWhich() {
        val mistakes = mapOf(
            """{"mustnot":[{"key":"a","match":{"value":1}}]}""" to "mustnot",
            """{"must":[{"key":"a","matches":{"value":1}}]}""" to "matches",
            """{"must":[{"key":"a","match":{"values":[1]}}]}""" to "values",
            """{"must":[{"key":"a","range":{"from":1}}]}""" to "from",
            """{"must":[{"is_missing":{"key":"a"}}]}""" to "is_missing",
            """{"must":[{"key":"a"}]}""" to "nothing",
            """{"must":[{"key":"a","match":{"value":1},"range":{"gt":1}}]}""" to "match, range",
            """{"must":[{"key":"a","match":{"value":null}}]}""" to "null",
            """{"must":[{"nested":{"key":"a","filters":{}}}]}""" to "filters",
            """{"must":["a"]}""" to "a condition",
            """[]""" to "a filter",
        )
        mistakes.forEach { (json, named) ->
            val error = assertFailsWith<SerializationException>(json) { filterFromJson(json) }
            assertTrue(named in error.message.orEmpty(), "$json: ${error.message}")
        }
    }
}
