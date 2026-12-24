package dev.kdrant.internal

/**
 * Whether a "not found" answer is about something other than the collection.
 *
 * Qdrant answers a missing collection, a missing point and a missing snapshot with the same status, and the
 * request names the collection in all three. Only the text says which it was, and it matters: the recovery
 * from a missing collection is to create it. An answer that does not say, from a proxy or an unknown path, is
 * left to mean the collection.
 */
@InternalKdrantApi
public fun namesSomethingElseMissing(message: String?): Boolean {
    val what = message?.substringAfter("Not found: ", missingDelimiterValue = "").orEmpty()
    return what.isNotEmpty() && !what.startsWith("Collection", ignoreCase = true)
}
