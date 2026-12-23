package dev.kdrant.ksp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** The processor and the compiler over real source, because what matters is what stops compiling. */
class TypedPayloadProcessorTest {

    @TempDir
    lateinit var directory: File

    private fun build(source: String): Build = build(directory, source.trimIndent())

    private fun compiled(source: String): Build = build(source).also { build ->
        assertTrue(build.errors.isEmpty()) { build.errors.joinToString("\n") + "\n\n" + build.generated }
    }

    @Test
    fun `a renamed property stops the filters that used it from compiling`() {
        fun article(property: String) = """
            @Serializable @TypedPayload public data class Article(val title: String, @Indexed val $property: Int)
            public val recent: Filter = filter { must { ArticleKeys.year gte 2024 } }
        """
        assertEquals(emptyList<String>(), build(article("year")).errors)

        val renamed = build(File(directory, "renamed"), article("publishedIn").trimIndent())
        assertEquals(1, renamed.errors.size) { renamed.errors.joinToString("\n") }
        assertTrue("Unresolved reference 'year'" in renamed.errors.single()) { renamed.errors.single() }
    }

    @Test
    fun `a condition the type cannot meet does not compile`() {
        val conditions = listOf(
            "title gte 3", "year eq \"2024\"", "rating eq 4.5", "draft gt 1", "status eq \"live\"", "place eq 1", "extra eq 1",
        )
        val build = build(
            """
            public enum class Status { LIVE, OLD }
            @Serializable @TypedPayload public data class Article(
                val title: String, val year: Int, val rating: Double, val draft: Boolean, val status: Status,
                val place: GeoPoint, val extra: Map<String, Int>,
            )
            """.trimIndent() + conditions.withIndex().joinToString("") { (i, condition) ->
                "\npublic val f$i: Filter = filter { must { ArticleKeys.$condition } }"
            },
        )
        val accepted = conditions.filter { condition -> build.errors.none { "ArticleKeys.$condition" in it } }
        assertEquals(emptyList<String>(), accepted) { build.errors.joinToString("\n") }
    }

    /** The names are not a convention of this processor: they are whatever the serializer writes. */
    @Test
    fun `each property is keyed by the name and the shape it is stored under`() {
        val build = compiled(EVERY_SHAPE)

        // Everything stored has a key, but for the private property that has none.
        assertEquals(build.call("stored").replace(", secret", ""), build.call("keyed"))
        assertEquals(
            """
            lang {"type":"keyword","is_tenant":true}
            published_year {"type":"integer","is_principal":true}
            rating {"type":"float"}
            draft {"type":"bool"}
            status {"type":"keyword"}
            place {"type":"geo"}
            body {"type":"text","phrase_matching":true}
            owner {"type":"uuid","is_tenant":true}
            seen {"type":"datetime"}
            author.name {"type":"keyword"}
            editors[].name {"type":"keyword"}
            """.trimIndent(),
            build.call("indexes"),
        )
        assertEquals(
            """{"must":[{"key":"status","match":{"value":"on-line"}},{"key":"status","match":{"any":["in","OLD"]}},""" +
                """{"key":"\"a.b\"","match":{"value":7}},{"key":"author.age","range":{"gte":30.0}},""" +
                """{"key":"editors[].name","match":{"value":"Bo"}},{"key":"isbn","match":{"value":"1"}},""" +
                """{"key":"tags","match":{"value":"t"}},{"is_empty":{"key":"counts"}},""" +
                """{"nested":{"key":"editors","filter":{"must":[{"key":"name","match":{"value":"Bo"}}]}}}]}""",
            build.call("conditions"),
        )
    }

    @Test
    fun `a class that holds itself has keys at any depth and indexes at the first`() {
        val build = compiled(
            """
            @Serializable @TypedPayload public data class Comment(
                @Indexed val by: String, val replies: List<Comment> = emptyList(), val on: Page? = null,
            )
            @Serializable @TypedPayload public data class Page(@Indexed val url: String, val comments: List<Comment>)
            public object Outer { @Serializable @TypedPayload internal data class Inner(val name: String) }
            public fun deep(): String = CommentKeys.replies.replies.by.path + " " + CommentKeys.indexes().keys +
                " " + PageKeys.indexes().keys + " " + OuterInnerKeys.name
            """,
        )
        assertEquals("replies[].replies[].by [by] [url]", build.call("deep").substringBeforeLast(' '))
        assertTrue("internal open class OuterInnerKeys" in build.generated) { build.generated }
    }

    @Test
    fun `what cannot be keyed or indexed is refused by name`() {
        val build = build(
            """
            @TypedPayload public interface Shape
            @TypedPayload public class Boxed<T>(public val value: T)
            @TypedPayload private class Hidden(val value: Int)
            @TypedPayload public class Wrong(
                @Indexed public val map: Map<String, Int>,
                @Indexed(tenant = true) public val count: Int,
                @Indexed(principal = true) public val name: String,
            )
            """,
        )
        val expected = listOf("not one", "type parameters", "public or internal", "which index", "tenant = true", "principal = true")
        assertEquals(expected.size, build.errors.size) { build.errors.joinToString("\n") }
        expected.forEach { reason -> assertTrue(build.errors.any { reason in it }) { "$reason: ${build.errors}" } }
    }
}

private val EVERY_SHAPE = """
@Serializable public enum class Status { @SerialName("on-line") LIVE, `in`, OLD }
@JvmInline @Serializable public value class Isbn(public val digits: String)
public typealias Pages = Int
@Serializable @TypedPayload public data class Author(@Indexed val name: String, val age: Int? = null)

@Serializable @TypedPayload
public data class Article(
    @Indexed(tenant = true) val lang: String,
    @Indexed(principal = true) @SerialName("published_year") val year: Pages?,
    @Indexed val rating: Float,
    @Indexed val draft: Boolean,
    @Indexed val status: Status,
    @Indexed val place: GeoPoint,
    @Indexed(type = IndexType.TEXT) val body: String,
    @Indexed(type = IndexType.UUID, tenant = true) val owner: String,
    @Indexed(type = IndexType.DATETIME) val seen: String,
    val isbn: Isbn,
    val tags: Set<String>,
    val grid: List<List<Int>>,
    val counts: Map<String, Int>,
    val author: Author,
    val editors: List<Author>?,
    @SerialName("a.b") val dotted: Long,
    @SerialName("\${'$'}price") val price: Double,
    // Names the generated class has to live with.
    val path: String, val indexes: Int, val prefix: String, val size: Int, val keys: String, val at: String, val dev: String, val shop: Int,
    val `when`: String, val `two words`: Int,
    private val secret: String = "s",
    @Transient val cached: Int = 0,
) {
    val computed: String get() = lang
    public companion object {
        // Its own keys, before they exist.
        public fun italian(): Filter = filter { must { ArticleKeys.lang eq "it" } }
    }
}

private val article = Article(
    "it", 2024, 4.5f, true, Status.LIVE, GeoPoint(9.0, 45.0), "b", "o", "2024-06-01T00:00:00Z", Isbn("1"),
    setOf("t"), listOf(listOf(1)), mapOf("c" to 1), Author("Ada", 36), listOf(Author("Bo", 30)), 1L, 2.0,
    "p", 1, "x", 1, "k", "a", "d", 1, "w", 1, "hidden",
)

public fun stored(): String = kdrantJson.encodeToJsonElement(Article.serializer(), article).jsonObject.keys
    .sorted().joinToString()

public fun keyed(): String = with(ArticleKeys) {
    listOf(
        lang.path, year.path, rating.path, draft.path, status.path, place.path, body.path, owner.path,
        seen.path, isbn.path, tags.path, grid.path, counts.path, author.path(), editors.path(), dotted.path,
        price.path, path.path, indexes.path, prefix.path, size.path, keys.path, at.path, dev.path, shop.path, `when`.path, `two words`.path,
    )
}.map { it.removeSurrounding("\"") }.sorted().joinToString()

public fun indexes(): String = ArticleKeys.indexes().entries.joinToString("\n") {
    it.key + " " + kdrantJson.encodeToString(it.value)
}

public fun conditions(): String = kdrantJson.encodeToString(filter {
    must {
        ArticleKeys.status eq Status.LIVE
        matchAny(ArticleKeys.status, Status.`in`, Status.OLD)
        ArticleKeys.dotted eq 7L
        ArticleKeys.author.age gte 30
        ArticleKeys.editors.name eq "Bo"
        ArticleKeys.isbn eq "1"
        ArticleKeys.tags eq "t"
        isEmpty(ArticleKeys.counts)
        nested(ArticleKeys.editors) { must { AuthorKeys.name eq "Bo" } }
    }
})
"""
