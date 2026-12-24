package dev.kdrant.cli

import dev.kdrant.QdrantClient
import dev.kdrant.kdrantJson
import dev.kdrant.model.CollectionInfo
import dev.kdrant.model.UpdateCollectionRequest
import dev.kdrant.transport.rest.Kdrant
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What `plan` and `apply` print, and that neither ends in 0 while a difference is left. */
class DeclarationsTest {

    private val out = mutableListOf<String>()
    private val err = mutableListOf<String>()
    private val files = mutableMapOf<String, String>()

    /** What the server does with an update: the settings in it, or nothing at all when it is too old. */
    private var m = 16
    private var keepsUpdates = true

    @Test
    fun `plan passes when the collection is what the file says`() = runTest {
        files["docs.json"] = """{"vectors":{"size":4,"distance":"Dot"},"hnsw_config":{"m":16}}"""
        assertEquals(0, kdrant("plan", "docs", "docs.json"))
        assertEquals(listOf("payload_indexes.lang is not in the file, and is left alone", MATCHES), out)
    }

    @Test
    fun `plan fails on a difference and changes nothing`() = runTest {
        files["docs.json"] = """{"hnsw_config":{"m":32}}"""
        assertEquals(1, kdrant("plan", "docs", "docs.json"))
        assertEquals("hnsw_config.m: 16 -> 32", out.first())
        assertEquals(16, m)
    }

    @Test
    fun `apply changes what it can and fails on what it refuses`() = runTest {
        files["docs.json"] = """{"vectors":{"size":8,"distance":"Dot"},"hnsw_config":{"m":32}}"""
        assertEquals(1, kdrant("apply", "docs", "docs.json"))
        assertEquals("changed hnsw_config.m: 16 -> 32", out.first())
        assertTrue(out[1].startsWith("vectors.size: 4 -> 8, refused: "), "$out")
        assertEquals(32, m)
    }

    /** An old Qdrant answers `ok` to a setting it has never heard of. */
    @Test
    fun `apply fails when the server says yes and does nothing`() = runTest {
        keepsUpdates = false
        files["docs.json"] = """{"hnsw_config":{"m":32}}"""
        assertEquals(1, kdrant("apply", "docs", "docs.json"))
        assertTrue("not kept" in out.first(), "$out")
    }

    @Test
    fun `a file that is not a declaration is the caller's mistake`() = runTest {
        files["docs.json"] = """{"hnsw":{"m":32}}"""
        assertEquals(2, kdrant("plan", "docs", "docs.json"))
        assertTrue("hnsw" in err.single(), err.single())
        assertEquals(2, kdrant("plan", "docs", "nowhere.json"))
        assertEquals(2, kdrant("apply", "docs"))
    }

    private suspend fun kdrant(vararg argv: String): Int {
        out.clear()
        return run(argv.toList(), FakeFiles(), { null }, out::add, err::add) { Server() }
    }

    private inner class FakeFiles : Files {
        override fun read(path: String): String? = files[path]
        override fun writeText(path: String, text: String) = error("not written to here")
        override fun delete(path: String) = error("nothing is deleted here")
        override suspend fun write(path: String, body: suspend ((ByteArray) -> Unit) -> Unit) =
            error("not written to here")
    }

    private inner class Server : QdrantClient by Kdrant(host = "localhost") {
        override suspend fun collectionExists(name: String): Boolean = true

        override suspend fun getCollection(name: String): CollectionInfo = kdrantJson.decodeFromString(
            """{"status":"green","config":{"params":{"vectors":{"size":4,"distance":"Dot"}},"hnsw_config":{"m":$m}},
               "payload_schema":{"lang":{"data_type":"keyword","points":0}}}""",
        )

        override suspend fun updateCollection(name: String, request: UpdateCollectionRequest) {
            if (keepsUpdates) request.hnswConfig?.m?.let { m = it }
        }
    }

    private companion object {
        const val MATCHES = "docs is what the file declares"
    }
}
