package dev.kdrant.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive

/**
 * One section of a response that the rest of the response does not depend on.
 *
 * `getCollection` is how an operator finds out what a collection is, and it is called most when the
 * server is newer than the client. A section in a shape this version cannot read becomes `null`, which
 * its property documents, instead of taking the status and the point count down with it.
 */
internal abstract class LenientSerializer<T : Any>(private val inner: KSerializer<T>) : KSerializer<T?> {

    override val descriptor: SerialDescriptor = inner.nullable.descriptor

    override fun serialize(encoder: Encoder, value: T?) {
        inner.nullable.serialize(encoder, value)
    }

    override fun deserialize(decoder: Decoder): T? {
        val json = decoder as? JsonDecoder ?: return inner.nullable.deserialize(decoder)
        val element = json.decodeJsonElement()
        return try {
            json.json.decodeFromJsonElement(inner.nullable, element)
        } catch (_: IllegalArgumentException) {
            // SerializationException is one, and so is a `require` a model runs on its own fields.
            null
        }
    }
}

/**
 * An `Int` whose counterpart on the server is a `usize`.
 *
 * Thresholds are set to very large numbers to mean "never", and one written by another client can be
 * past what an `Int` holds. It reads back as [Int.MAX_VALUE], which means the same thing, rather than
 * failing the response or wrapping round to a negative.
 */
internal object SaturatingIntSerializer : KSerializer<Int> {

    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("dev.kdrant.model.SaturatingInt", PrimitiveKind.INT)

    override fun serialize(encoder: Encoder, value: Int) {
        encoder.encodeInt(value)
    }

    override fun deserialize(decoder: Decoder): Int {
        val json = decoder as? JsonDecoder ?: return decoder.decodeInt()
        val primitive = json.decodeJsonElement() as? JsonPrimitive
            ?: throw SerializationException("expected an integer, got an object or array")
        val value = primitive.content.toULongOrNull()
            ?: return primitive.content.toIntOrNull()
                ?: throw SerializationException("expected an integer, got ${primitive.content}")
        return if (value > Int.MAX_VALUE.toULong()) Int.MAX_VALUE else value.toInt()
    }
}

internal object LenientHnswConfigSerializer : LenientSerializer<HnswConfig>(HnswConfig.serializer())

internal object LenientOptimizersConfigSerializer :
    LenientSerializer<OptimizersConfig>(OptimizersConfig.serializer())

internal object LenientWalConfigSerializer : LenientSerializer<WalConfig>(WalConfig.serializer())

internal object LenientQuantizationConfigSerializer :
    LenientSerializer<QuantizationConfig>(QuantizationConfig.serializer())

internal object LenientStrictModeConfigSerializer :
    LenientSerializer<StrictModeConfig>(StrictModeConfig.serializer())

internal object LenientPayloadIndexParamsSerializer :
    LenientSerializer<PayloadIndexParams>(PayloadIndexParams.serializer())

internal object LenientOptimizerStatusSerializer :
    LenientSerializer<OptimizerStatus>(OptimizerStatus.serializer())
