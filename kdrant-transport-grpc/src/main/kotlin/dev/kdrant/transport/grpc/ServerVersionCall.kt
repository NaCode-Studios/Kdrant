package dev.kdrant.transport.grpc

import com.google.protobuf.CodedInputStream
import com.google.protobuf.WireFormat
import dev.kdrant.model.ServerVersion
import io.grpc.CallOptions
import io.grpc.Channel
import io.grpc.MethodDescriptor
import io.grpc.kotlin.ClientCalls
import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * `qdrant.Qdrant/HealthCheck`, the only call of a service whose definition is not vendored.
 *
 * `qdrant.proto` imports every one of Qdrant's internal services, so taking it whole would compile the
 * stubs for how its nodes talk to each other, and taking part of it would mean editing a vendored file.
 * The call sends nothing and gets three strings back, which is little enough to read by hand.
 */
internal object ServerVersionCall {

    private val method: MethodDescriptor<Unit, ServerVersion> =
        MethodDescriptor.newBuilder(EmptyRequest, VersionReply)
            .setType(MethodDescriptor.MethodType.UNARY)
            .setFullMethodName(MethodDescriptor.generateFullMethodName("qdrant.Qdrant", "HealthCheck"))
            .setSafe(true)
            .setIdempotent(true)
            .build()

    suspend fun execute(channel: Channel, options: CallOptions): ServerVersion =
        ClientCalls.unaryRpc(channel, method, Unit, options)

    private object EmptyRequest : MethodDescriptor.Marshaller<Unit> {
        override fun stream(value: Unit): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun parse(stream: InputStream): Unit = Unit
    }

    private object VersionReply : MethodDescriptor.Marshaller<ServerVersion> {
        override fun stream(value: ServerVersion): InputStream =
            throw UnsupportedOperationException("a server version is only ever received")

        override fun parse(stream: InputStream): ServerVersion {
            val input = CodedInputStream.newInstance(stream)
            var title = ""
            var version = ""
            var commit: String? = null
            while (true) {
                val tag = input.readTag()
                when (WireFormat.getTagFieldNumber(tag)) {
                    END_OF_MESSAGE -> return ServerVersion(title, version, commit)
                    TITLE -> title = input.readStringRequireUtf8()
                    VERSION -> version = input.readStringRequireUtf8()
                    COMMIT -> commit = input.readStringRequireUtf8()
                    else -> input.skipField(tag)
                }
            }
        }
    }

    private const val END_OF_MESSAGE = 0
    private const val TITLE = 1
    private const val VERSION = 2
    private const val COMMIT = 3
}
