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
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Words a full-text index leaves out, taken from Qdrant's lists for [languages], from [custom], or both.
 *
 * A word left out of the index cannot be searched for, and a phrase that contains one no longer has it to
 * match against, so this is a decision about the corpus rather than a saving to switch on everywhere.
 */
@Serializable(with = StopwordsSerializer::class)
public data class Stopwords(
    public val languages: List<StopwordLanguage> = emptyList(),
    public val custom: List<String> = emptyList(),
) {
    init {
        require(languages.isNotEmpty() || custom.isNotEmpty()) {
            "Stopwords needs a language or a custom word; leave the setting out to index every word"
        }
    }

    public companion object {
        /** Qdrant's lists for the given languages, and nothing else. */
        public fun of(vararg languages: StopwordLanguage): Stopwords = Stopwords(languages.toList())
    }
}

/** Languages Qdrant has a list of stopwords for. */
@Serializable
public enum class StopwordLanguage {
    ARABIC,
    AZERBAIJANI,
    BASQUE,
    BENGALI,
    CATALAN,
    CHINESE,
    DANISH,
    DUTCH,
    ENGLISH,
    FINNISH,
    FRENCH,
    GERMAN,
    GREEK,
    HEBREW,
    HINGLISH,
    HUNGARIAN,
    INDONESIAN,
    ITALIAN,
    JAPANESE,
    KAZAKH,
    NEPALI,
    NORWEGIAN,
    PORTUGUESE,
    ROMANIAN,
    RUSSIAN,
    SLOVENE,
    SPANISH,
    SWEDISH,
    TAJIK,
    TURKISH,
    ;

    /** Qdrant spells these lowercase. */
    internal val wire: String get() = name.lowercase()
}

/** Writes the long form, and reads it or the bare language name Qdrant also accepts. */
internal object StopwordsSerializer : KSerializer<Stopwords> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("dev.kdrant.model.Stopwords")

    override fun serialize(encoder: Encoder, value: Stopwords) {
        val json = encoder as? JsonEncoder
            ?: throw SerializationException("Stopwords can only be serialized to JSON")
        json.encodeJsonElement(
            JsonObject(
                buildMap {
                    if (value.languages.isNotEmpty()) {
                        put(LANGUAGES, JsonArray(value.languages.map { JsonPrimitive(it.wire) }))
                    }
                    if (value.custom.isNotEmpty()) put(CUSTOM, JsonArray(value.custom.map(::JsonPrimitive)))
                },
            ),
        )
    }

    override fun deserialize(decoder: Decoder): Stopwords {
        val json = decoder as? JsonDecoder
            ?: throw SerializationException("Stopwords can only be deserialized from JSON")
        return when (val element = json.decodeJsonElement()) {
            is JsonPrimitive -> Stopwords(listOf(language(element)))
            is JsonObject -> Stopwords(
                languages = (element[LANGUAGES] as? JsonArray).orEmpty().map(::language),
                custom = (element[CUSTOM] as? JsonArray).orEmpty().map { it.jsonPrimitive.content },
            )
            is JsonArray -> throw SerializationException("expected a language or a set of stopwords")
        }
    }

    private fun language(element: JsonElement): StopwordLanguage {
        val name = element.jsonPrimitive.content
        return StopwordLanguage.entries.firstOrNull { it.wire == name }
            ?: throw SerializationException("unknown stopword language: $name")
    }

    private const val LANGUAGES = "languages"
    private const val CUSTOM = "custom"
}

/** Stopwords this version cannot name read back as none. */
internal object LenientStopwordsSerializer : LenientSerializer<Stopwords>(StopwordsSerializer)

/**
 * How a full-text index ranks the points that match, on top of deciding which ones do.
 *
 * Qdrant 1.20 and later. With it, `queryText` searches the field by keyword and orders the hits by
 * relevance, with no sparse vector and no embedding model.
 */
@Serializable(with = TextScoringSerializer::class)
public enum class TextScoring {
    /** BM25. The index also records the length of each document, which the formula normalizes by. */
    BM25,

    /** A method this client version does not recognise. Only ever read, never sent. */
    UNKNOWN,
}

/** Writes `{"type":"bm25"}`, and reads it or the `true` Qdrant accepts for the same thing. */
internal object TextScoringSerializer : KSerializer<TextScoring> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("dev.kdrant.model.TextScoring")

    override fun serialize(encoder: Encoder, value: TextScoring) {
        val json = encoder as? JsonEncoder
            ?: throw SerializationException("TextScoring can only be serialized to JSON")
        if (value == TextScoring.UNKNOWN) {
            throw SerializationException(
                "TextScoring.UNKNOWN stands for a value this client did not recognise in a response, so it " +
                    "cannot be sent",
            )
        }
        json.encodeJsonElement(JsonObject(mapOf("type" to JsonPrimitive(BM25))))
    }

    override fun deserialize(decoder: Decoder): TextScoring {
        val json = decoder as? JsonDecoder
            ?: throw SerializationException("TextScoring can only be deserialized from JSON")
        val element = json.decodeJsonElement()
        return when {
            element is JsonPrimitive && element.booleanOrNull == true -> TextScoring.BM25
            element is JsonObject ->
                if (element["type"]?.jsonPrimitive?.content == BM25) TextScoring.BM25 else TextScoring.UNKNOWN
            // `false`, which says there is none.
            else -> throw SerializationException("text scoring is off")
        }
    }

    private const val BM25 = "bm25"
}

internal object LenientTextScoringSerializer : LenientSerializer<TextScoring>(TextScoringSerializer)
