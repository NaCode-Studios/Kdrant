package dev.kdrant.example.android

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.widget.TextView
import dev.kdrant.KdrantException
import dev.kdrant.QdrantClient
import dev.kdrant.TrustAnchors
import dev.kdrant.model.Distance
import dev.kdrant.payloadFrom
import dev.kdrant.searchAs
import dev.kdrant.transport.rest.Kdrant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/**
 * Runs Kdrant on Android, in a build that R8 has shrunk, and says how it went on one line of the log.
 *
 * What R8 breaks, it breaks at run time and in the release build only, so an application that merely compiles
 * proves nothing. This one writes and reads back a class of its own, which is where a serializer looked up by
 * reflection would be missing, and does it over plain HTTP and over TLS with a certificate the device does
 * not know.
 *
 * Android rebuilds an activity whenever the device changes its theme, its font size or its language, and an
 * emulator that has just started does it by itself. So the probe belongs to the process and runs once, and
 * the activity only shows how it went.
 */
class ProbeActivity : Activity() {

    private val screenScope = CoroutineScope(Dispatchers.IO)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val screen = TextView(this).also(::setContentView)

        val outcome = running ?: start().also { running = it }
        screenScope.launch {
            val text = outcome.await().fold({ "Kdrant answered" }, { it.toString() })
            runOnUiThread { screen.text = text }
        }
    }

    override fun onDestroy() {
        screenScope.cancel()
        super.onDestroy()
    }

    private fun start(): Deferred<Result<Unit>> {
        // 10.0.2.2 is the machine the emulator runs on.
        val host = intent.getStringExtra("host") ?: "10.0.2.2"
        val port = intent.getIntExtra("port", 6333)
        val tlsPort = intent.getIntExtra("tlsPort", 0)
        val certificate = intent.getStringExtra("certificate")
        val pin = intent.getStringExtra("pin")

        return processScope.async {
            val outcome = runCatching {
                Kdrant(host, port).use { probe(it) }
                if (certificate != null && pin != null) {
                    val decisions = listOf(
                        TrustAnchors.Pem(String(android.util.Base64.decode(certificate, android.util.Base64.DEFAULT))),
                        TrustAnchors.Pinned(setOf(pin)),
                    )
                    decisions.forEach { decision -> secured(host, tlsPort, decision).use { probe(it) } }
                    refused { secured(host, tlsPort, TrustAnchors.System).use { it.listCollections() } }
                }
            }
            outcome.onSuccess { Log.i(TAG, "KDRANT_ANDROID=ok tls=${certificate != null}") }
            outcome.onFailure { Log.e(TAG, "KDRANT_ANDROID=failed", it) }
            outcome
        }
    }

    private fun secured(host: String, port: Int, decision: TrustAnchors) = Kdrant(host, port) {
        useTls = true
        trustAnchors = decision
        maxRetries = 0
    }

    private suspend fun refused(call: suspend () -> Unit) {
        try {
            call()
        } catch (_: KdrantException) {
            return
        }
        error("a certificate the device does not know was accepted")
    }

    private companion object {
        const val TAG = "kdrant"
        val processScope = CoroutineScope(Dispatchers.IO)

        // Read and written in onCreate only, which Android calls on the main thread.
        var running: Deferred<Result<Unit>>? = null
    }
}

@Serializable
private data class Article(val title: String, val lang: String)

private suspend fun probe(qdrant: QdrantClient) {
    val collection = "android-probe"
    if (qdrant.collectionExists(collection)) qdrant.deleteCollection(collection)
    try {
        qdrant.count(collection)
        error("a collection that is not there was counted")
    } catch (_: KdrantException.CollectionNotFound) {
        // The error came back typed, which is what a caller branches on.
    }

    qdrant.createCollection(collection) { vector { size = 4; distance = Distance.COSINE } }
    qdrant.upsert(collection, wait = true) {
        point(1) { vector(1f, 0f, 0f, 0f); payload(payloadFrom(Article("Coroutines", "en"))) }
        point(2) { vector(0f, 1f, 0f, 0f); payload(payloadFrom(Article("Coroutine", "it"))) }
    }
    val hits = qdrant.searchAs<Article>(collection) {
        query(0.6f, 0.8f, 0f, 0f)
        filter { must { "lang" eq "en" } }
        limit = 5
    }
    check(hits.map { it.payload } == listOf(Article("Coroutines", "en"))) { "the filtered search returned $hits" }
    qdrant.deleteCollection(collection)
}
