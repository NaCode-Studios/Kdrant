package dev.kdrant.transport.grpc

import com.google.protobuf.Descriptors.Descriptor
import com.google.protobuf.Descriptors.EnumValueDescriptor
import com.google.protobuf.Descriptors.FieldDescriptor
import com.google.protobuf.Message
import dev.kdrant.QdrantClient
import dev.kdrant.kdrantConfig
import dev.kdrant.testkit.CoverageLedger
import dev.kdrant.testkit.requestScenarios
import io.grpc.CallOptions
import io.grpc.ClientCall
import io.grpc.ManagedChannel
import io.grpc.Metadata
import io.grpc.MethodDescriptor
import io.grpc.Status
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import qdrant.CollectionsGrpc
import qdrant.PointsGrpc
import qdrant.SnapshotsGrpc
import java.util.concurrent.TimeUnit

/**
 * The gRPC half of the coverage gate: every rpc, request field and enum value in the vendored proto
 * definitions is either sent by one of the shared scenarios or excluded with a reason.
 *
 * A mapping can drop a field without failing anything, because an unset proto field is a valid message.
 * That is how two engines that share a model come to mean different things by it.
 */
class GrpcCoverageTest {

    private val ledger = CoverageLedger(
        checkNotNull(javaClass.getResourceAsStream("/qdrant-proto-excluded.txt")) {
            "qdrant-proto-excluded.txt is missing from src/test/resources"
        }.bufferedReader().readText(),
    )

    private val methods: List<MethodDescriptor<*, *>> =
        listOf(PointsGrpc.getServiceDescriptor(), CollectionsGrpc.getServiceDescriptor(), SnapshotsGrpc.getServiceDescriptor())
            .flatMap { it.methods }

    @Test
    fun `everything Qdrant accepts is sent by a scenario or excluded with a reason`() {
        val problems = ledger.problems(accepts = surface(), sent = exercised())

        assertEquals("", problems.joinToString("\n"))
    }

    private fun surface(): Set<String> = buildSet {
        val visited = mutableSetOf<Descriptor>()
        methods.forEach { method ->
            val key = method.key()
            add(key)
            if (key !in ledger.excluded) collect(method.requestType(), visited, this)
        }
    }

    private fun collect(type: Descriptor, visited: MutableSet<Descriptor>, into: MutableSet<String>) {
        if (type.file.`package` != "qdrant" || !visited.add(type)) return
        type.fields.filterNot { it.options.deprecated }.forEach { field ->
            if (!type.options.mapEntry) into += field.key()
            when (field.javaType) {
                FieldDescriptor.JavaType.MESSAGE -> collect(field.messageType, visited, into)
                FieldDescriptor.JavaType.ENUM ->
                    field.enumType.values.filterNot { it.options.deprecated }.forEach { into += it.key() }
                else -> Unit
            }
        }
    }

    private fun exercised(): Set<String> = buildSet {
        val channel = RecordingChannel { method, message ->
            add(method.key())
            exercise(message, this)
        }
        val transport = GrpcQdrantTransport(
            config = kdrantConfig("localhost", 6334) { maxRetries = 0 },
            channel = channel,
            upsertBatchSize = 64,
        )
        QdrantClient(transport).use { client ->
            requestScenarios.forEach { scenario ->
                val before = channel.calls
                val failure = runCatching { runBlocking { scenario.call(client) } }.exceptionOrNull()
                check(channel.calls > before || failure is UnsupportedOperationException) {
                    "${scenario.name} sent nothing over gRPC and did not say it is REST only: $failure"
                }
            }
        }
    }

    private fun exercise(message: Message, into: MutableSet<String>) {
        val type = message.descriptorForType
        // `allFields` leaves out an enum field without presence that holds its zero value, and zero is a
        // real choice for some of them: the smallest compression ratio is one.
        val zeroes = type.fields.filter {
            it.javaType == FieldDescriptor.JavaType.ENUM && !it.isRepeated && !it.hasPresence()
        }.associateWith { message.getField(it) }
        (zeroes + message.allFields).forEach { (field, value) ->
            if (!type.options.mapEntry) into += field.key()
            val items = if (field.isRepeated) value as List<*> else listOf(value)
            items.filterIsInstance<EnumValueDescriptor>().forEach { into += it.key() }
            items.filterIsInstance<Message>()
                .filter { it.descriptorForType.file.`package` == "qdrant" }
                .forEach { exercise(it, into) }
        }
    }

    private fun MethodDescriptor<*, *>.key(): String = fullMethodName.removePrefix("qdrant.")
    private fun FieldDescriptor.key(): String = fullName.removePrefix("qdrant.")
    private fun EnumValueDescriptor.key(): String = "${type.fullName.removePrefix("qdrant.")}=$name"

    private fun MethodDescriptor<*, *>.requestType(): Descriptor =
        ((requestMarshaller as MethodDescriptor.PrototypeMarshaller<*>).messagePrototype as Message).descriptorForType

    /** Hands every outgoing message to [record] and answers each call with an empty response. */
    private class RecordingChannel(
        private val record: (MethodDescriptor<*, *>, Message) -> Unit,
    ) : ManagedChannel() {
        var calls: Int = 0
            private set

        override fun <Q : Any, A : Any> newCall(method: MethodDescriptor<Q, A>, options: CallOptions): ClientCall<Q, A> =
            object : ClientCall<Q, A>() {
                private lateinit var listener: Listener<A>

                override fun start(responseListener: Listener<A>, headers: Metadata) {
                    listener = responseListener
                }

                override fun sendMessage(message: Q) {
                    calls++
                    // The version call belongs to a service whose definition is not vendored, so it has
                    // no message to look into.
                    if (message is Message) record(method, message)
                }

                override fun halfClose() {
                    listener.onHeaders(Metadata())
                    listener.onMessage(method.parseResponse(ByteArray(0).inputStream()))
                    listener.onClose(Status.OK, Metadata())
                }

                override fun request(numMessages: Int) = Unit
                override fun cancel(message: String?, cause: Throwable?) = Unit
            }

        override fun authority(): String = "recording"
        override fun shutdown(): ManagedChannel = this
        override fun shutdownNow(): ManagedChannel = this
        override fun isShutdown(): Boolean = true
        override fun isTerminated(): Boolean = true
        override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
    }
}
