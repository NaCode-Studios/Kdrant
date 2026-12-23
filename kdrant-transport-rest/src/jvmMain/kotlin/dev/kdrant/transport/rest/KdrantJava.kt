package dev.kdrant.transport.rest

import dev.kdrant.KdrantConfigBuilder
import dev.kdrant.QdrantClient
import java.util.function.Consumer

/**
 * Opens a client from Java, which has no way to call [Kdrant]: one of its parameters is a
 * `kotlin.time.Duration`, and that puts a hyphen in the name the function is compiled under.
 *
 * It opens a client and does nothing else. The calls themselves are the same `suspend` functions, reached
 * through `future` or `runBlocking` from kotlinx-coroutines. From Kotlin, use [Kdrant].
 */
public object KdrantJava {

    /**
     * A client for the Qdrant at [host] and REST [port].
     *
     * [configure] sets what [KdrantConfigBuilder] has setters for, such as the API key and TLS. The timeouts
     * and the retry delays are durations as well, so a Java caller cannot set those either: open the client
     * from a Kotlin function when the defaults do not fit.
     */
    @JvmStatic
    @JvmOverloads
    public fun connect(
        host: String,
        port: Int = 6333,
        configure: Consumer<KdrantConfigBuilder> = Consumer {},
    ): QdrantClient = Kdrant(host, port) { configure.accept(this) }
}
