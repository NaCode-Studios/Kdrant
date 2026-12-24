package dev.kdrant.payload

import dev.kdrant.model.PayloadIndexParams
import kotlinx.serialization.json.JsonPrimitive

/**
 * The keys of one [TypedPayload] class. The generated classes extend it, and its members are functions so that
 * a payload may have a property called `path` or `indexes`.
 *
 * @param prefix where the object is, with the separator that follows it, and empty at the root of a payload.
 */
public abstract class PayloadKeys(private val prefix: String) {

    /** The path of [name] inside this object. */
    protected fun at(name: String): String = prefix + name

    /** The key this object is stored under, and empty for the payload itself. */
    public fun path(): String = prefix.removeSuffix(".").removeSuffix("[]")

    /** The indexes declared with [Indexed], by the path each is created on. Objects inside this one included. */
    public open fun indexes(): Map<String, PayloadIndexParams> = emptyMap()
}

/**
 * The key of one property. By itself it offers what is asked of any value: whether it is there, whether it is
 * null, how many it holds. The subclasses add what their type can be compared with.
 *
 * A list is keyed by its elements, because that is how Qdrant reads one: a condition holds when one element
 * meets it.
 */
public open class PayloadKey(
    /** The path Qdrant knows the property by. Any function that takes a string key takes this. */
    public val path: String,
) {
    override fun equals(other: Any?): Boolean = other is PayloadKey && other.path == path

    override fun hashCode(): Int = path.hashCode()

    override fun toString(): String = path
}

/** A key whose values are compared for equality. [encode] writes one the way the payload holds it. */
public open class MatchKey<T : Any>(path: String, private val encode: (T) -> JsonPrimitive) : PayloadKey(path) {
    internal fun encoded(value: T): JsonPrimitive = encode(value)
}

/** A key whose values are ordered numbers. */
public sealed interface RangeKey {
    public val path: String
}

/** A key of whole numbers. */
public class IntegerKey<T : Number>(path: String) : MatchKey<T>(path, { JsonPrimitive(it) }), RangeKey

/** A key of numbers with a fraction. Qdrant refuses to match one exactly, so this offers ranges alone. */
public class DecimalKey(path: String) : PayloadKey(path), RangeKey

/** A key of strings, compared whole or by the words in them. */
public class StringKey(path: String) : MatchKey<String>(path, { JsonPrimitive(it) })

/** A key of `true` and `false`. */
public class BooleanKey(path: String) : MatchKey<Boolean>(path, { JsonPrimitive(it) })

/** A key of dates and times. */
public class DatetimeKey(path: String) : PayloadKey(path)

/** A key of [GeoPoint][dev.kdrant.model.GeoPoint]s. */
public class GeoKey(path: String) : PayloadKey(path)
