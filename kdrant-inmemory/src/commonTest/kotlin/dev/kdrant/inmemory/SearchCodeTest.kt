package dev.kdrant.inmemory

import dev.kdrant.KdrantException
import dev.kdrant.QdrantClient
import dev.kdrant.model.Distance
import dev.kdrant.model.PayloadSchemaType
import dev.kdrant.model.PointId
import dev.kdrant.model.WithPayload
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** What the module is for: code that takes a client, tested with nothing running. */
class SearchCodeTest {

    /** Stands for the code of an application, which is given a client and does not know which. */
    private class Articles(private val qdrant: QdrantClient) {
        suspend fun prepare() {
            qdrant.createCollection("articles") { vector { size = 2; distance = Distance.COSINE } }
            qdrant.createPayloadIndex("articles", "year", PayloadSchemaType.INTEGER, wait = true)
        }

        suspend fun add(id: Long, title: String, year: Int, embedding: List<Float>) =
            qdrant.upsert("articles", wait = true) {
                point(id) { vector(embedding); payload("title" to title, "year" to year) }
            }

        suspend fun since(year: Int, embedding: List<Float>): List<String> =
            qdrant.search("articles") {
                query(embedding)
                filter { must { "year" gte year } }
                withPayload = WithPayload.All
            }.map { it.payload?.get("title")?.jsonPrimitive?.content.orEmpty() }

        suspend fun byYear(): List<PointId> =
            qdrant.scroll("articles", pageSize = 2) { orderBy("year") }.toList().map { it.id }
    }

    private suspend fun articles() = Articles(KdrantInMemory()).apply {
        prepare()
        add(1, "Vectors", 2024, listOf(1.0f, 0.0f))
        add(2, "Filters", 2022, listOf(0.9f, 0.1f))
        add(3, "Scrolls", 2026, listOf(0.0f, 1.0f))
    }

    @Test
    fun codeThatTakesAClientIsTestedWithNothingRunning() = runTest {
        val articles = articles()
        assertEquals(listOf("Vectors", "Scrolls"), articles.since(2023, listOf(1.0f, 0.0f)))
        assertEquals(listOf(2L, 1L, 3L).map(PointId::num), articles.byYear())
    }

    @Test
    fun eachClientStartsEmpty() = runTest {
        articles()
        assertEquals(emptyList(), KdrantInMemory().listCollections())
        assertFailsWith<KdrantException.CollectionNotFound> { KdrantInMemory().count("articles") }
    }

    @Test
    fun concurrentWritersLoseNothing() = runTest {
        val qdrant = KdrantInMemory()
        qdrant.createCollection("c") { vector { size = 1; distance = Distance.DOT } }
        (1..200).map { i -> async { qdrant.upsert("c", wait = true) { point(i.toLong()) { vector(1.0f) } } } }.awaitAll()
        assertEquals(200, qdrant.count("c"))
    }

    @Test
    fun aRefusalNamesWhatWasAskedFor() = runTest {
        val refused = assertFailsWith<NotInMemoryException> { KdrantInMemory().createSnapshot("c") }
        assertEquals("a snapshot", refused.feature)
    }
}
