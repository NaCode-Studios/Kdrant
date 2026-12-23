package dev.kdrant.payload

import dev.kdrant.dsl.ClauseBuilder
import dev.kdrant.dsl.filter
import dev.kdrant.model.GeoPoint
import dev.kdrant.model.WithPayload
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Instant

/** A typed key is another spelling of a string one, so each condition is held to the string it stands for. */
class TypedKeysTest {

    private enum class Size { S, M }

    private object Keys : PayloadKeys("") {
        val lang = StringKey("lang")
        val year = IntegerKey<Int>("year")
        val rating = DecimalKey("rating")
        val draft = BooleanKey("draft")
        val size = MatchKey<Size>("size") { JsonPrimitive(it.name.lowercase()) }
        val seen = DatetimeKey("seen")
        val place = GeoKey("place")
        val extra = PayloadKey("extra")
    }

    private class Inside(prefix: String) : PayloadKeys(prefix) {
        val name = StringKey(at("name"))
    }

    private fun assertSame(typed: ClauseBuilder.() -> Unit, byString: ClauseBuilder.() -> Unit) =
        assertEquals(filter { must(byString) }, filter { must(typed) })

    @Test
    fun everyTypedConditionIsTheOneItsStringWouldMake() {
        assertSame({ Keys.lang eq "it" }, { "lang" eq "it" })
        assertSame({ Keys.year eq 2024 }, { "year" eq 2024 })
        assertSame({ Keys.draft eq true }, { "draft" eq true })
        assertSame({ Keys.size eq Size.M }, { "size" eq "m" })
        assertSame({ matchAny(Keys.size, Size.S, Size.M) }, { matchAny("size", "s", "m") })
        assertSame({ matchAny(Keys.year, listOf(1, 2)) }, { matchAny("year", 1, 2) })
        assertSame({ matchExcept(Keys.lang, "it", "en") }, { matchExcept("lang", "it", "en") })
        assertSame({ matchText(Keys.lang, "a b") }, { matchText("lang", "a b") })
        assertSame({ matchTextAny(Keys.lang, "a b") }, { matchTextAny("lang", "a b") })
        assertSame({ matchPhrase(Keys.lang, "a b") }, { matchPhrase("lang", "a b") })
        assertSame({ matchPrefix(Keys.lang, "a") }, { matchPrefix("lang", "a") })
        assertSame({ matchSubstring(Keys.lang, "a") }, { matchSubstring("lang", "a") })
        assertSame(
            { Keys.year gt 1; Keys.year gte 2; Keys.rating lt 3; Keys.rating lte 4.5 },
            { "year" gt 1; "year" gte 2; "rating" lt 3; "rating" lte 4.5 },
        )
        assertSame({ Keys.year between 1..3; Keys.rating between 1.0..2.5 }, { range("year", gte = 1, lte = 3); "rating" between 1.0..2.5 })
        assertSame({ valuesCount(Keys.extra, gt = 1, gte = 2, lt = 3, lte = 4) }, { valuesCount("extra", 1, 2, 3, 4) })
        assertSame({ isEmpty(Keys.extra); isNull(Keys.year) }, { isEmpty("extra"); isNull("year") })
    }

    @Test
    fun aTimeAndAPlaceAreWrittenAsQdrantReadsThem() {
        val june = Instant.parse("2024-06-01T00:00:00Z")
        assertSame(
            { Keys.seen gt june; Keys.seen gte june; Keys.seen lt june; Keys.seen lte june },
            {
                datetimeRange("seen", gt = "2024-06-01T00:00:00Z")
                datetimeRange("seen", gte = "2024-06-01T00:00:00Z")
                datetimeRange("seen", lt = "2024-06-01T00:00:00Z")
                datetimeRange("seen", lte = "2024-06-01T00:00:00Z")
            },
        )
        val (a, b, c) = listOf(GeoPoint(0.0, 0.0), GeoPoint(1.0, 1.0), GeoPoint(0.0, 1.0))
        assertSame({ geoRadius(Keys.place, a, 5.0) }, { geoRadius("place", a, 5.0) })
        assertSame({ geoBoundingBox(Keys.place, c, b) }, { geoBoundingBox("place", c, b) })
        assertSame({ geoPolygon(Keys.place, listOf(a, b, c, a)) }, { geoPolygon("place", listOf(a, b, c, a)) })
    }

    @Test
    fun anObjectIsKeyedByWhereItStands() {
        val authors = Inside("authors[].")
        assertEquals("authors[].name", authors.name.path)
        assertEquals("authors", authors.path())
        assertEquals("author", Inside("author.").path())
        assertSame(
            { nested(authors) { must { Inside("").name eq "Ada" } } },
            { nested("authors") { must { "name" eq "Ada" } } },
        )
        assertEquals(emptyMap(), authors.indexes())
        assertEquals(WithPayload.include("lang", "year"), WithPayload.include(Keys.lang, Keys.year))
        assertEquals(WithPayload.exclude("lang"), WithPayload.exclude(Keys.lang))
    }

    @Test
    fun aNullIsStillNotAValueToMatch() {
        assertFailsWith<IllegalArgumentException> { filter { must { "lang" eq JsonNull } } }
    }
}
