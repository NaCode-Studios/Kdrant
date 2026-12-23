package dev.kdrant.model

import dev.kdrant.kdrantJson
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject

/**
 * How Qdrant turns a text into a BM25 sparse vector with its built-in `qdrant/bm25` model.
 *
 * Unlike every other model named in an [InferenceInput], this one runs inside Qdrant itself and needs no
 * inference provider. The same options have to be used for the stored documents and for the queries: a
 * query stemmed in one language does not match documents stemmed in another.
 *
 * It is the alternative to [TextScoring.BM25] for a collection that has to fuse keywords with dense
 * vectors on a server older than 1.20, or that needs the weights stored as a vector of their own.
 */
@Serializable
public data class Bm25Options(
    /** Term frequency saturation. The server's default is 1.2. */
    @SerialName("k")
    public val k: Double? = null,

    /** Document length normalization, from 0 (none) to 1 (full). The server's default is 0.75. */
    @SerialName("b")
    public val b: Double? = null,

    /** Expected average document length, in tokens. The server's default is 256. */
    @SerialName("avg_len")
    public val avgLen: Double? = null,

    @SerialName("tokenizer")
    public val tokenizer: Tokenizer? = null,

    /** Language whose stopwords and stemmer are used, such as `english`, which is the server's default. */
    @SerialName("language")
    public val language: String? = null,

    /** Lowercase the text first. The server's default is true. */
    @SerialName("lowercase")
    public val lowercase: Boolean? = null,

    /** Fold accented characters to ASCII. The server's default is false. */
    @SerialName("ascii_folding")
    public val asciiFolding: Boolean? = null,

    /** Words to drop, instead of the list for [language]. */
    @SerialName("stopwords")
    public val stopwords: Stopwords? = null,

    /** Stemmer to use, instead of the one for [language]. */
    @SerialName("stemmer")
    public val stemmer: StemmingAlgorithm? = null,

    /** Drop tokens shorter than this. */
    @SerialName("min_token_len")
    public val minTokenLen: Int? = null,

    /** Drop tokens longer than this. */
    @SerialName("max_token_len")
    public val maxTokenLen: Int? = null,
) {
    /** These options in the form an [InferenceInput] carries, or `null` when every one is left to the server. */
    internal fun asOptions(): Map<String, JsonElement>? =
        kdrantJson.encodeToJsonElement(serializer(), this).jsonObject.takeIf { it.isNotEmpty() }

    public companion object {
        /** Name of the model that reads these options. */
        public const val MODEL: String = "qdrant/bm25"
    }
}
