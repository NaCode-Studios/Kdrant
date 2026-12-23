package dev.kdrant.cli

import dev.kdrant.QdrantClient
import dev.kdrant.dsl.BatchSearchBuilder
import dev.kdrant.model.CollectionInfo
import dev.kdrant.model.PayloadIndexInfo
import dev.kdrant.model.PointId
import dev.kdrant.model.ScoredPoint
import dev.kdrant.transport.rest.Kdrant
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The two commands whose exit code is the answer, and what they print next to it. */
class ChecksTest {

    private val out = mutableListOf<String>()
    private val err = mutableListOf<String>()
    private val files = mutableMapOf<String, String>()

    @Test
    fun `a filter with an index behind every condition passes`() = runTest {
        assertEquals(0, kdrant("check-filter", "docs", """{"must":[{"key":"lang","match":{"value":"en"}}]}"""))
        assertEquals(listOf("every condition has an index that answers it"), out)
    }

    @Test
    fun `a filter with a gap fails and names it`() = runTest {
        files["filter.json"] = """{"must":[{"key":"year","range":{"gte":2020}}]}"""

        assertEquals(1, kdrant("check-filter", "docs", "--file", "filter.json"))
        assertTrue(out.single().startsWith("'year' is filtered by range and has no index."), out.single())
    }

    @Test
    fun `a filter that is not one is the caller's mistake and not a gap`() = runTest {
        assertEquals(2, kdrant("check-filter", "docs", """{"mustnt":[]}"""))
        assertTrue("mustnt" in err.single(), err.single())
        assertEquals(2, kdrant("check-filter", "docs", "--file", "nowhere.json"))
        assertTrue("nowhere.json" in err.last(), err.last())
    }

    /** The first query keeps both of its true neighbours and the second keeps one. */
    @Test
    fun `recall below the minimum fails`() = runTest {
        files["queries.json"] = "[[1.0, 0.0], [0.0, 1.0]]"
        val asked = arrayOf("recall", "docs", "--k", "2", "--queries", "queries.json")

        assertEquals(0, kdrant(*asked, "--min", "0.75"))
        assertEquals("recall@2\t0.75", out.first())
        assertTrue("worst query\t0.5" in out, "$out")
        assertEquals(1, kdrant(*asked, "--min", "0.8"))
    }

    @Test
    fun `a file of queries that holds something else says what it should hold`() = runTest {
        files["queries.json"] = """{"vectors":[]}"""
        assertEquals(2, kdrant("recall", "docs", "--queries", "queries.json"))
        assertTrue("array of vectors" in err.single(), err.single())
    }

    private suspend fun kdrant(vararg argv: String): Int = run(
        argv = argv.toList(),
        files = object : Files {
            override fun read(path: String): String? = files[path]
            override fun writeText(path: String, text: String) = error("not written to here")
            override fun delete(path: String) = error("nothing is deleted here")
            override suspend fun write(path: String, body: suspend ((ByteArray) -> Unit) -> Unit) = error("not written to here")
        },
        environment = { null },
        out = { out += it },
        err = { err += it },
        connect = { FakeClient(Kdrant(host = "127.0.0.1", port = 1)) },
    )

    /** Answers the two calls these commands make. Anything else reaches a port nothing listens on. */
    private class FakeClient(real: QdrantClient) : QdrantClient by real {
        private var calls = 0

        override suspend fun getCollection(name: String): CollectionInfo =
            CollectionInfo(payloadSchema = mapOf("lang" to PayloadIndexInfo(dataType = "keyword")))

        /** The search through the index comes first and the exact one second. */
        override suspend fun searchBatch(
            name: String,
            configure: BatchSearchBuilder.() -> Unit,
        ): List<List<ScoredPoint>> =
            if (calls++ == 0) listOf(hits(1, 2), hits(3, 9)) else listOf(hits(2, 1), hits(3, 4))

        private fun hits(vararg ids: Long): List<ScoredPoint> =
            ids.map { ScoredPoint(id = PointId.num(it), score = 1.0f) }
    }
}
