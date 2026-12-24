package dev.kdrant.transport.rest

import dev.kdrant.QdrantClient
import dev.kdrant.kdrantConfig
import dev.kdrant.testkit.CoverageLedger
import dev.kdrant.testkit.requestScenarios
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/**
 * Contract tests: every request the REST engine builds is held against Qdrant's own OpenAPI document,
 * vendored under `src/jvmTest/resources` and pinned to the Qdrant the CI matrix runs against.
 *
 * Two directions. A field Kdrant sends that Qdrant does not have would be ignored by the server, and
 * the request would quietly mean something else. A field Qdrant has that Kdrant cannot send is a gap
 * nobody hears about until a user asks. Moving the pin turns both into a failing build.
 */
class QdrantContractTest {

    private class Sent(
        val name: String,
        val method: String,
        val path: String,
        val parameters: Set<String>,
        val body: String?,
        val form: Set<String>,
    )

    private val schema = OpenApiSchema(resource("/qdrant-openapi.json"))

    private val ledger = CoverageLedger(resource("/qdrant-openapi-excluded.txt"))

    /**
     * What each scenario really puts on the wire. The answer is one no operation can read, because what
     * happens after the request has left is not under test here.
     */
    private val sent: List<Sent> = buildList {
        var label = ""
        val engine = MockEngine { request ->
            add(
                Sent(
                    label,
                    request.method.value,
                    request.url.encodedPath,
                    request.url.parameters.names(),
                    (request.body as? TextContent)?.text,
                    request.body.formFields(),
                ),
            )
            respond("{}", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        QdrantClient(RestQdrantTransport(kdrantConfig("h", 6333) { maxRetries = 0 }, engine)).use { client ->
            requestScenarios.forEach { scenario ->
                label = scenario.name
                val before = size
                val outcome = runCatching { runBlocking { scenario.call(client) } }
                check(size > before) { "${scenario.name} sent nothing: ${outcome.exceptionOrNull()}" }
            }
        }
    }

    @TestFactory
    fun `every request body conforms to Qdrant's published schema`(): List<DynamicTest> =
        sent.filter { it.body != null }.map { request ->
            DynamicTest.dynamicTest("${request.name}: ${request.method} ${request.path}") {
                val bodySchema = checkNotNull(schema.requestBodySchema(request.method, request.path)) {
                    "${request.method} ${request.path} sends a body but the schema declares none"
                }
                val problems = schema.validate(Json.parseToJsonElement(request.body!!), bodySchema)
                assertTrue(problems.isEmpty()) {
                    "${request.method} ${request.path} does not match Qdrant's schema:\n" +
                        problems.joinToString("\n") { "  - $it" } +
                        "\n  body: ${request.body}"
                }
            }
        }

    @Test
    fun `everything Qdrant accepts is sent by a scenario or excluded with a reason`() {
        val exercised = sent.flatMapTo(mutableSetOf()) { request ->
            schema.exercised(
                request.method,
                request.path,
                request.parameters,
                request.body?.let(Json::parseToJsonElement),
                request.form,
            )
        }

        val problems = ledger.problems(accepts = schema.requestSurface(skipping = ledger.excluded), sent = exercised)

        assertEquals("", problems.joinToString("\n"))
    }

    @Test
    fun `the validator rejects a field Qdrant does not have`() {
        val bodySchema = schema.requestBodySchema("POST", "/collections/docs/points/scroll")!!

        val problems = schema.validate(Json.parseToJsonElement("""{"limit":1,"orderBy":"ts"}"""), bodySchema)

        assertTrue(problems.any { it.contains("orderBy") }, problems.toString())
    }

    @Test
    fun `the validator rejects an enum value Qdrant does not have`() {
        val bodySchema = schema.requestBodySchema("PUT", "/collections/docs/index")!!

        val problems = schema.validate(
            Json.parseToJsonElement("""{"field_name":"a","field_schema":"keywrod"}"""),
            bodySchema,
        )

        assertTrue(problems.isNotEmpty())
    }

    /** The names of a multipart form's parts, and nothing for any other body. */
    private suspend fun OutgoingContent.formFields(): Set<String> {
        if (this !is MultiPartFormDataContent) return emptySet()
        return Regex("form-data; name=\"?([^\";\\s]+)").findAll(toByteArray().decodeToString())
            .mapTo(mutableSetOf()) { it.groupValues[1] }
    }

    private fun resource(name: String): String =
        checkNotNull(javaClass.getResourceAsStream(name)) { "$name is missing from src/jvmTest/resources" }
            .bufferedReader()
            .readText()
}
