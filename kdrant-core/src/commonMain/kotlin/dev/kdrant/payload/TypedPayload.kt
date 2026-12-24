package dev.kdrant.payload

/**
 * Generates the payload keys of a class, so a filter names a property instead of repeating a string.
 *
 * ```kotlin
 * @Serializable
 * @TypedPayload
 * data class Article(
 *     val title: String,
 *     @Indexed(tenant = true) val lang: String,
 *     @Indexed val year: Int,
 * )
 *
 * qdrant.createPayloadIndexes("articles", ArticleKeys)
 * qdrant.search("articles") {
 *     query(embedding)
 *     filter { must { ArticleKeys.lang eq "it"; ArticleKeys.year gte 2024 } }
 * }
 * ```
 *
 * The keys are written by `kdrant-ksp`, a KSP processor, into `ArticleKeys` in the package of the class. A
 * property that is renamed or removed takes its key with it, and every filter that used it stops compiling. So
 * does a condition its type cannot meet, such as a range over a `String`.
 *
 * Each key is named as kotlinx.serialization names the property, `@SerialName` included. Properties that are
 * private, computed or `@Transient` get none. The string keys stay, and mix with these in one filter: a payload
 * nobody declared is as good a payload as any.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.BINARY)
public annotation class TypedPayload

/**
 * Declares a payload index on a property of a [TypedPayload] class. `createPayloadIndexes` creates it.
 *
 * What the annotation cannot say, such as a stemmer or a memory tier, is said by replacing the entry:
 * `ArticleKeys.indexes() + (ArticleKeys.title.path to PayloadIndexParams.Text(...))`.
 *
 * @property type the type of the index, when the type of the property leaves a choice.
 * @property tenant the field says which tenant a point belongs to. See
 *   [PayloadIndexParams.Keyword.isTenant][dev.kdrant.model.PayloadIndexParams.Keyword.isTenant].
 * @property principal most requests filter by this field. See
 *   [PayloadIndexParams.Integer.isPrincipal][dev.kdrant.model.PayloadIndexParams.Integer.isPrincipal].
 */
@Target(AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.BINARY)
public annotation class Indexed(
    public val type: IndexType = IndexType.BY_PROPERTY,
    public val tenant: Boolean = false,
    public val principal: Boolean = false,
)

/** Which index a property gets, and with it which conditions its key offers. */
public enum class IndexType {
    /** Follows the property: keyword for a `String` or an enum, integer for an `Int`, geo for a `GeoPoint`. */
    BY_PROPERTY,

    /** Whole strings, for a property serialized to one by a serializer of its own. */
    KEYWORD,

    /** The words of a `String`, with their positions, so that `matchPhrase` finds something. */
    TEXT,

    /** A `String` that always holds a UUID, in less memory than a keyword. */
    UUID,

    /** A `String` that holds an RFC 3339 date and time. Its key offers ranges of time. */
    DATETIME,
}
