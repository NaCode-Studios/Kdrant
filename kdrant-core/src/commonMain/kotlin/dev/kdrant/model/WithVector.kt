package dev.kdrant.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Which stored vectors come back with a point.
 *
 * On a collection with several named vectors, [Include] is what keeps a response that needs one of them
 * from carrying all of them, and vectors are most of what a response weighs.
 */
@Serializable(with = WithVectorSerializer::class)
public sealed interface WithVector {

    /** Return every vector of the point. */
    public data object All : WithVector

    /** Return no vector. */
    public data object None : WithVector

    /** Return only the vectors with these names. */
    public data class Include(public val names: List<String>) : WithVector {
        init {
            require(names.isNotEmpty()) { "name at least one vector, or use WithVector.None" }
        }
    }

    public companion object {
        public fun include(vararg names: String): WithVector = Include(names.toList())
    }
}

internal object WithVectorSerializer : KSerializer<WithVector> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("dev.kdrant.model.WithVector")

    override fun serialize(encoder: Encoder, value: WithVector) {
        val json = encoder as? JsonEncoder
            ?: throw SerializationException("WithVector can only be serialized to JSON")
        json.encodeJsonElement(
            when (value) {
                WithVector.All -> JsonPrimitive(true)
                WithVector.None -> JsonPrimitive(false)
                is WithVector.Include -> JsonArray(value.names.map(::JsonPrimitive))
            },
        )
    }

    override fun deserialize(decoder: Decoder): WithVector {
        val json = decoder as? JsonDecoder
            ?: throw SerializationException("WithVector can only be deserialized from JSON")
        return when (val element = json.decodeJsonElement()) {
            is JsonArray -> WithVector.Include(element.map { it.jsonPrimitive.content })
            is JsonPrimitive -> when (element.booleanOrNull) {
                true -> WithVector.All
                false -> WithVector.None
                null -> throw SerializationException("Invalid with_vector primitive: $element")
            }
            is JsonObject -> throw SerializationException("Invalid with_vector object: $element")
        }
    }
}
