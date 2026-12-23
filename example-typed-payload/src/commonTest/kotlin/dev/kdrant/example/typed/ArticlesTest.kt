package dev.kdrant.example.typed

import dev.kdrant.inmemory.KdrantInMemory
import dev.kdrant.model.Direction
import dev.kdrant.model.WithPayload
import dev.kdrant.payload.exclude
import dev.kdrant.payload.facet
import dev.kdrant.payload.orderBy
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class ArticlesTest {

    private val june = Instant.parse("2026-06-01T00:00:00Z")
    private val ada = Author("Ada", "IT")

    private fun article(title: String, published: String, authors: List<Author>, status: Status = Status.LIVE) =
        Article(title, "acme", Instant.parse(published), status, "the body of $title", authors)

    @Test
    fun aSearchNamesPropertiesAndFindsWhatTheClassStored() = runTest {
        val qdrant = KdrantInMemory()
        val articles = Articles(qdrant).apply { prepare() }
        articles.add(1, article("Old", "2025-01-01T00:00:00Z", listOf(ada)), listOf(1f, 0f))
        articles.add(2, article("New", "2026-07-01T10:00:00Z", listOf(ada, Author("Bo", "FR"))), listOf(1f, 0f))
        articles.add(3, article("Draft", "2026-07-02T00:00:00Z", listOf(ada), Status.DRAFT), listOf(1f, 0f))

        suspend fun titles(name: String, country: String) =
            articles.by(name, country, customer = "acme", since = june, embedding = listOf(1f, 0f)).map { it.payload?.title }
        assertEquals(listOf<String?>("New"), titles("Ada", "IT"))
        assertEquals(emptyList(), titles("Ada", "FR"))

        assertEquals(ArticleKeys.indexes().keys, qdrant.getCollection("articles").payloadSchema.keys)
        assertEquals(listOf(3L, 1L), qdrant.facet("articles", ArticleKeys.authors.name).map { it.count })
        val newest = qdrant.scroll("articles") {
            orderBy(ArticleKeys.publishedAt, Direction.DESC)
            withPayload = WithPayload.exclude(ArticleKeys.body)
        }.toList().first()
        assertEquals(setOf("title", "customer", "published_at", "status", "authors"), newest.payload?.keys)
    }
}
