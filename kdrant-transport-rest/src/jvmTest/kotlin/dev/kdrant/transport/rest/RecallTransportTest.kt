@file:OptIn(InternalKdrantApi::class)

package dev.kdrant.transport.rest

import dev.kdrant.QdrantClient
import dev.kdrant.internal.InternalKdrantApi
import dev.kdrant.internal.KdrantJson
import dev.kdrant.kdrantConfig
import dev.kdrant.measureRecall
import dev.kdrant.model.QuantizationSearchParams
import dev.kdrant.model.QueryInterface
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** What the two halves of a recall measurement send, and what their answers come to. */
class RecallTransportTest {

    private val headers = headersOf(HttpHeaders.ContentType, "application/json")
    private val queries = listOf(
        QueryInterface.Vector(listOf(1f, 0f)),
        QueryInterface.Vector(listOf(0f, 1f)),
        QueryInterface.Vector(listOf(1f, 1f)),
    )

    @Test
    fun `the exact half reads every vector as it was stored and keeps the rest of the search`() {
        val sent = mutableListOf<JsonObject>()
        measure(sent, List(2) { answer(listOf(1, 2), listOf(3, 4), listOf(5, 6)) }) {
            params {
                hnswEf = 64
                indexedOnly = true
                quantization = QuantizationSearchParams(rescore = false)
            }
            using = "title"
            filter { must { "lang" eq "it" } }
        }

        val (indexed, exact) = sent.map { it.getValue("searches").jsonArray.first().jsonObject }
        assertEquals("""{"hnsw_ef":64,"indexed_only":true,"quantization":{"rescore":false}}""", "${indexed["params"]}")
        assertEquals("""{"hnsw_ef":64,"exact":true,"quantization":{"ignore":true}}""", "${exact["params"]}")
        assertEquals(indexed - "params", exact - "params")
        assertEquals("2", "${exact["limit"]}")
    }

    @Test
    fun `recall is the share of the true neighbours found and a query with none is not counted`() {
        val report = measure(
            mutableListOf(),
            listOf(
                answer(listOf(1, 2), listOf(9, 3), emptyList()),
                answer(listOf(2, 1), listOf(3, 4), emptyList()),
            ),
        )
        assertEquals(0.75, report.recall)
        assertEquals(0.5, report.worst)
        assertEquals(2, report.queries)
    }

    @Test
    fun `an empty collection has no recall to report`() {
        assertThrows(IllegalStateException::class.java) {
            measure(mutableListOf(), List(2) { answer(emptyList(), emptyList(), emptyList()) })
        }
    }

    private fun measure(
        sent: MutableList<JsonObject>,
        answers: List<String>,
        configure: dev.kdrant.dsl.SearchBuilder.() -> Unit = {},
    ) = QdrantClient(
        RestQdrantTransport(
            kdrantConfig("h", 6333) {},
            MockEngine { request ->
                sent += KdrantJson.parseToJsonElement((request.body as TextContent).text).jsonObject
                respond(answers[sent.size - 1], HttpStatusCode.OK, headers)
            },
        ),
    ).use { client -> runBlocking { client.measureRecall("docs", queries, k = 2, configure = configure) } }

    private fun answer(vararg hits: List<Int>): String = hits.joinToString(",", """{"result":[""", "]}") { ids ->
        ids.joinToString(",", """{"points":[""", "]}") { """{"id":$it,"score":1.0}""" }
    }
}
