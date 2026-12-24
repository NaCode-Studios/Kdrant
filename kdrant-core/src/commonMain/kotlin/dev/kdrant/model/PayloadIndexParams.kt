package dev.kdrant.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** How a text index splits a value into the tokens a `matchText` filter is matched against. */
@Serializable(with = TokenizerSerializer::class)
public enum class Tokenizer {
    /** Every prefix of every word, so a partial word matches. Largest index. */
    PREFIX,

    /** Split on whitespace only, keeping punctuation attached to the token. */
    WHITESPACE,

    /** Split on whitespace and punctuation. The usual choice for prose. */
    WORD,

    /** Word-splitting that also handles scripts without spaces, such as Chinese and Japanese. */
    MULTILINGUAL,

    /** Split identifiers into their parts as well, for source code. Qdrant 1.20 and later. */
    CODE,

    /** A tokenizer this client version does not recognise. Only ever read, never sent. */
    UNKNOWN,
}

internal object TokenizerSerializer : OpenEnumSerializer<Tokenizer>(
    name = "Tokenizer",
    unknown = Tokenizer.UNKNOWN,
    wire = mapOf(
        Tokenizer.PREFIX to "prefix",
        Tokenizer.WHITESPACE to "whitespace",
        Tokenizer.WORD to "word",
        Tokenizer.MULTILINGUAL to "multilingual",
        Tokenizer.CODE to "code",
    ),
)

/**
 * The parameters Qdrant accepts beside the index type, one shape per type.
 *
 * [PayloadSchemaType] names the kind of index; this names how it is built. Two of the choices decide
 * whether a query works at all rather than how fast it is: a `matchPhrase` filter matches nothing
 * unless the text index was created with [Text.phraseMatching], and an index built without
 * [Keyword.isTenant] leaves a multi-tenant collection's points scattered across the disk rather than
 * grouped per tenant. The rest are cost: `onDisk` is the difference between an index that has to fit
 * in RAM and one that does not.
 *
 * Build one with the DSL rather than by hand:
 *
 * ```kotlin
 * qdrant.createPayloadIndex("docs", "body") {
 *     text { tokenizer = Tokenizer.WORD; phraseMatching = true }
 * }
 * ```
 *
 * `getCollection` returns the same type, in [PayloadIndexInfo.params], so what an index was built with
 * can be compared with what the code asks for.
 */
@Serializable
public sealed interface PayloadIndexParams {

    /** Whether Qdrant keeps this index on disk instead of in RAM. `null` leaves the server's default. */
    public val onDisk: Boolean?

    /** Memory placement of the index. Overrides [onDisk] when both are set. */
    public val memory: Memory?

    /**
     * Whether Qdrant builds the extra HNSW links for this field, which is what makes a filtered search
     * over it read one tenant's or one category's points instead of walking the collection and
     * discarding. It needs `payloadM` above zero on the HNSW config to do anything, so a caller who sets
     * one without the other has asked for half of a multi-tenant layout.
     *
     * `null` leaves the server's default, which is on.
     */
    public val enableHnsw: Boolean?

    /**
     * Index every object of this array as an entry of its own: `offers` for the field `offers[].price`.
     *
     * Without it an array is flattened, and two conditions on two fields of an element can be met by two
     * different elements. With it, a condition matches a point only when one element satisfies it. That
     * holds for every filter on the field, not only for a `nested` one. Qdrant 1.20 and later, which reads
     * it back as `offers[]`.
     */
    public val nested: String?

    /**
     * A keyword index: exact matches on a string or a list of strings.
     *
     * @property isTenant tells Qdrant this field identifies a tenant, which makes it colocate one
     *   tenant's points on disk. The layout, not the filter, is what makes a multi-tenant collection
     *   fast; a filter on a non-tenant keyword field still reads the whole collection's pages.
     */
    @Serializable
    @SerialName("keyword")
    public data class Keyword(
        @SerialName("is_tenant") public val isTenant: Boolean? = null,
        @SerialName("on_disk") override val onDisk: Boolean? = null,
        /** Serves `match.prefix` from this index. `null` leaves the server's default (off). */
        @SerialName("prefix") public val prefix: Boolean? = null,
        @SerialName("memory") override val memory: Memory? = null,
        @SerialName("enable_hnsw") override val enableHnsw: Boolean? = null,
        @SerialName("nested") override val nested: String? = null,
    ) : PayloadIndexParams

    /**
     * An integer index.
     *
     * @property lookup answer equality lookups. Defaults to true on the server.
     * @property range answer range filters. Defaults to true on the server. Turning off the half you
     *   do not use is what makes the index smaller.
     * @property isPrincipal tells Qdrant to organize the collection's storage by this key, for a field
     *   that appears in the majority of filtered requests.
     */
    @Serializable
    @SerialName("integer")
    public data class Integer(
        @SerialName("lookup") public val lookup: Boolean? = null,
        @SerialName("range") public val range: Boolean? = null,
        @SerialName("is_principal") public val isPrincipal: Boolean? = null,
        @SerialName("on_disk") override val onDisk: Boolean? = null,
        @SerialName("memory") override val memory: Memory? = null,
        @SerialName("enable_hnsw") override val enableHnsw: Boolean? = null,
        @SerialName("nested") override val nested: String? = null,
    ) : PayloadIndexParams

    /** A float index. See [Integer.isPrincipal] for what `isPrincipal` decides. */
    @Serializable
    @SerialName("float")
    public data class Float(
        @SerialName("is_principal") public val isPrincipal: Boolean? = null,
        @SerialName("on_disk") override val onDisk: Boolean? = null,
        @SerialName("memory") override val memory: Memory? = null,
        @SerialName("enable_hnsw") override val enableHnsw: Boolean? = null,
        @SerialName("nested") override val nested: String? = null,
    ) : PayloadIndexParams

    /** A geo index, for `geoRadius`, `geoBoundingBox` and `geoPolygon` filters. */
    @Serializable
    @SerialName("geo")
    public data class Geo(
        @SerialName("on_disk") override val onDisk: Boolean? = null,
        @SerialName("memory") override val memory: Memory? = null,
        @SerialName("enable_hnsw") override val enableHnsw: Boolean? = null,
        @SerialName("nested") override val nested: String? = null,
    ) : PayloadIndexParams

    /**
     * A full-text index, for `matchText`, `matchTextAny` and `matchPhrase`.
     *
     * @property tokenizer how a value is split into tokens; the server's default is [Tokenizer.WORD].
     * @property minTokenLen tokens shorter than this are dropped.
     * @property maxTokenLen tokens longer than this are dropped.
     * @property lowercase lowercase every token, making matching case-insensitive. Defaults to true.
     * @property phraseMatching store token positions so `matchPhrase` can require them adjacent and in
     *   order. Defaults to false, and a `matchPhrase` filter against an index without it is accepted
     *   by the server and matches nothing.
     */
    @Serializable
    @SerialName("text")
    public data class Text(
        @SerialName("tokenizer") public val tokenizer: Tokenizer? = null,
        @SerialName("min_token_len")
        @Serializable(with = SaturatingIntSerializer::class)
        public val minTokenLen: Int? = null,
        @SerialName("max_token_len")
        @Serializable(with = SaturatingIntSerializer::class)
        public val maxTokenLen: Int? = null,
        @SerialName("lowercase") public val lowercase: Boolean? = null,
        @SerialName("phrase_matching") public val phraseMatching: Boolean? = null,
        /** Fold accented characters to ASCII, so "ação" and "acao" are the same token. */
        @SerialName("ascii_folding") public val asciiFolding: Boolean? = null,
        /** How tokens are reduced to a stem. The server's default is no stemming. */
        @SerialName("stemmer")
        @Serializable(with = LenientStemmingAlgorithmSerializer::class)
        public val stemmer: StemmingAlgorithm? = null,
        @SerialName("on_disk") override val onDisk: Boolean? = null,
        @SerialName("memory") override val memory: Memory? = null,
        @SerialName("enable_hnsw") override val enableHnsw: Boolean? = null,
        /** Words to leave out of the index. The server's default is to index every word. */
        @SerialName("stopwords")
        @Serializable(with = LenientStopwordsSerializer::class)
        public val stopwords: Stopwords? = null,
        /** Rank matches as well as finding them, which `queryText` needs. Qdrant 1.20 and later. */
        @SerialName("scoring")
        @Serializable(with = LenientTextScoringSerializer::class)
        public val scoring: TextScoring? = null,
        @SerialName("nested") override val nested: String? = null,
    ) : PayloadIndexParams

    /** A boolean index. */
    @Serializable
    @SerialName("bool")
    public data class Bool(
        @SerialName("on_disk") override val onDisk: Boolean? = null,
        @SerialName("memory") override val memory: Memory? = null,
        @SerialName("enable_hnsw") override val enableHnsw: Boolean? = null,
        @SerialName("nested") override val nested: String? = null,
    ) : PayloadIndexParams

    /** A datetime index, for `datetimeRange` filters. See [Integer.isPrincipal]. */
    @Serializable
    @SerialName("datetime")
    public data class Datetime(
        @SerialName("is_principal") public val isPrincipal: Boolean? = null,
        @SerialName("on_disk") override val onDisk: Boolean? = null,
        @SerialName("memory") override val memory: Memory? = null,
        @SerialName("enable_hnsw") override val enableHnsw: Boolean? = null,
        @SerialName("nested") override val nested: String? = null,
    ) : PayloadIndexParams

    /** A UUID index. See [Keyword.isTenant] for what `isTenant` decides. */
    @Serializable
    @SerialName("uuid")
    public data class Uuid(
        @SerialName("is_tenant") public val isTenant: Boolean? = null,
        @SerialName("on_disk") override val onDisk: Boolean? = null,
        @SerialName("memory") override val memory: Memory? = null,
        @SerialName("enable_hnsw") override val enableHnsw: Boolean? = null,
        @SerialName("nested") override val nested: String? = null,
    ) : PayloadIndexParams
}
