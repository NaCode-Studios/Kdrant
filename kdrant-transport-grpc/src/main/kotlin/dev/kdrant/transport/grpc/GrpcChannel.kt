package dev.kdrant.transport.grpc

import dev.kdrant.KdrantConfig
import dev.kdrant.internal.InternalKdrantApi
import dev.kdrant.internal.trustManagerFor
import io.grpc.CallOptions
import io.grpc.Channel
import io.grpc.ChannelCredentials
import io.grpc.ClientCall
import io.grpc.ClientInterceptor
import io.grpc.ForwardingClientCall
import io.grpc.Grpc
import io.grpc.InsecureChannelCredentials
import io.grpc.ManagedChannel
import io.grpc.Metadata
import io.grpc.MethodDescriptor
import io.grpc.TlsChannelCredentials
import java.util.concurrent.TimeUnit

/**
 * Builds the gRPC channel a [KdrantConfig] describes.
 *
 * Qdrant serves gRPC on **6334**, not on the REST port, so a config carried over from the REST engine
 * needs its port changed. That is deliberate rather than corrected here: silently rewriting a port the
 * caller set is how a client ends up talking to something nobody meant it to.
 */
internal fun managedChannel(config: KdrantConfig): ManagedChannel {
    val builder = Grpc.newChannelBuilderForAddress(config.host, config.port, credentials(config))
    config.connectTimeout?.let { builder.keepAliveTimeout(it.inWholeMilliseconds, TimeUnit.MILLISECONDS) }
    config.apiKey?.let { builder.intercept(ApiKeyInterceptor(it)) }
    config.bearerToken?.let { builder.intercept(BearerTokenInterceptor(it)) }
    return builder.build()
}

/** What the REST engine would trust for the same [config], and TLS itself only when it asks for it. */
@OptIn(InternalKdrantApi::class)
private fun credentials(config: KdrantConfig): ChannelCredentials {
    if (!config.useTls) return InsecureChannelCredentials.create()
    val trustManager = trustManagerFor(config.trustAnchors) ?: return TlsChannelCredentials.create()
    return TlsChannelCredentials.newBuilder().trustManager(trustManager).build()
}

/**
 * Sends the API key as `api-key` metadata on every call, the same header name the REST engine uses.
 *
 * It is attached per call rather than per channel because gRPC metadata is per call: a channel-level
 * default would have to be copied into each one anyway, and doing it here means there is exactly one
 * place that decides whether a request carries credentials.
 */
internal class ApiKeyInterceptor(private val apiKey: String) : ClientInterceptor {

    override fun <Q : Any, S : Any> interceptCall(
        method: MethodDescriptor<Q, S>,
        callOptions: CallOptions,
        next: Channel,
    ): ClientCall<Q, S> = object : ForwardingClientCall.SimpleForwardingClientCall<Q, S>(
        next.newCall(method, callOptions),
    ) {
        override fun start(responseListener: Listener<S>, headers: Metadata) {
            headers.put(API_KEY, apiKey)
            super.start(responseListener, headers)
        }
    }

    internal companion object {
        val API_KEY: Metadata.Key<String> = Metadata.Key.of("api-key", Metadata.ASCII_STRING_MARSHALLER)
    }
}

/**
 * Sends a Qdrant JWT as `authorization: Bearer …` metadata, the same header the REST engine sends it
 * in. The credential belongs to the config rather than to the wire, so both engines read it from the
 * same field and a caller can move a scoped token between them unchanged.
 */
internal class BearerTokenInterceptor(token: String) : ClientInterceptor {

    private val value = "Bearer $token"

    override fun <Q : Any, S : Any> interceptCall(
        method: MethodDescriptor<Q, S>,
        callOptions: CallOptions,
        next: Channel,
    ): ClientCall<Q, S> = object : ForwardingClientCall.SimpleForwardingClientCall<Q, S>(
        next.newCall(method, callOptions),
    ) {
        override fun start(responseListener: Listener<S>, headers: Metadata) {
            headers.put(AUTHORIZATION, value)
            super.start(responseListener, headers)
        }
    }

    internal companion object {
        val AUTHORIZATION: Metadata.Key<String> =
            Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER)
    }
}
