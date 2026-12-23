package dev.kdrant.transport.rest

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.prepareGet
import io.ktor.client.request.put
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.HttpStatement
import kotlin.time.Duration

/**
 * The verbs the REST engine uses, each with the time limit of the transport it belongs to.
 *
 * The limit is set request by request because a transport and its views share one [client], and a limit
 * set on that would be everybody's.
 *
 * @param limit how long a request may take, or `null` for the client's own request timeout.
 * @param socketTimeout the client's socket timeout, which would otherwise end a request that is allowed
 *   to take longer.
 */
internal class HttpCalls(
    private val client: HttpClient,
    private val limit: Duration?,
    private val socketTimeout: Duration?,
) {
    suspend fun get(path: String, block: HttpRequestBuilder.() -> Unit = {}): HttpResponse =
        client.get(path) { limited(block) }

    suspend fun post(path: String, block: HttpRequestBuilder.() -> Unit = {}): HttpResponse =
        client.post(path) { limited(block) }

    suspend fun put(path: String, block: HttpRequestBuilder.() -> Unit = {}): HttpResponse =
        client.put(path) { limited(block) }

    suspend fun patch(path: String, block: HttpRequestBuilder.() -> Unit = {}): HttpResponse =
        client.patch(path) { limited(block) }

    suspend fun delete(path: String, block: HttpRequestBuilder.() -> Unit = {}): HttpResponse =
        client.delete(path) { limited(block) }

    suspend fun prepareGet(path: String): HttpStatement = client.prepareGet(path) { limited {} }

    private fun HttpRequestBuilder.limited(block: HttpRequestBuilder.() -> Unit) {
        limit?.let { limit ->
            timeout {
                requestTimeoutMillis = limit.inWholeMilliseconds.coerceAtLeast(1)
                socketTimeout?.let { socketTimeoutMillis = maxOf(it, limit).inWholeMilliseconds }
            }
        }
        block()
    }
}
