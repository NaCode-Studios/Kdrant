package dev.kdrant.inmemory

import dev.kdrant.model.PointId

/**
 * Thrown for what the in-memory transport does not do. Not a [dev.kdrant.KdrantException], for the reason the
 * gRPC engine gives for its own refusals: nothing failed on the wire, and no retry or fallback will help. Code
 * that needs [feature] needs a Qdrant to be tested against.
 */
public class NotInMemoryException(
    /** What was asked for, such as `a snapshot` or `strict mode`. */
    public val feature: String,
) : UnsupportedOperationException(
    "kdrant-inmemory does not do $feature. It answers what the shared client contract covers and refuses the " +
        "rest: test this against a Qdrant.",
)

/** Becomes a [dev.kdrant.KdrantException] on its way out, or one failed search of a batch. */
internal class NoSuchPoint(val id: PointId) : RuntimeException("No point with id ${id.text()} found")

private fun PointId.text(): String = when (this) {
    is PointId.Num -> value.toString()
    is PointId.Uuid -> value
}
