package dev.kdrant.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * An enum whose list of values belongs to the server.
 *
 * Qdrant adds a storage type or a memory tier in a minor release, and a collection created with it is
 * then read by every client that lists collections, including the ones built before it existed. Decoding
 * such a value to [unknown] keeps the rest of the response, which is what the caller asked for.
 *
 * The tolerance is one way. [unknown] names nothing the server would recognise, so writing it back is
 * refused here rather than sent as a word Qdrant rejects or, worse, accepts as something else.
 */
internal abstract class OpenEnumSerializer<T : Enum<T>>(
    private val name: String,
    private val unknown: T,
    private val wire: Map<T, String>,
) : KSerializer<T> {
    private val byWire = wire.entries.associate { (value, text) -> text to value }

    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("dev.kdrant.model.$name", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: T) {
        encoder.encodeString(
            wire[value] ?: throw SerializationException(
                "$name.$value stands for a value this client did not recognise in a response, so it cannot be sent",
            ),
        )
    }

    override fun deserialize(decoder: Decoder): T = byWire[decoder.decodeString()] ?: unknown
}
