package dev.kdrant.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * What one search of a batch came to, when a failure is allowed to be its own.
 *
 * An empty list of hits means nothing matched. A search that could not run is [Failed], so the two are
 * never the same value.
 */
public sealed interface SearchOutcome {

    /** The search ran. [points] is empty when nothing matched. */
    public data class Hits(public val points: List<ScoredPoint>) : SearchOutcome

    /** The search could not run, and the others in the batch did. */
    public data class Failed(public val error: SearchError) : SearchOutcome
}

/** Why one search of a batch failed. */
@Serializable
public data class SearchError(
    @SerialName("code")
    public val code: SearchErrorCode,

    /** The server's own description. */
    @SerialName("message")
    public val message: String,

    /** The point that was missing, when [code] is [SearchErrorCode.POINT_NOT_FOUND]. */
    @SerialName("point_id")
    public val pointId: PointId? = null,
)

/** Kind of failure behind a [SearchError]. */
@Serializable(with = SearchErrorCodeSerializer::class)
public enum class SearchErrorCode {
    /** The search was by the vector of a point that does not exist. */
    POINT_NOT_FOUND,

    /** Something else the search names does not exist. */
    NOT_FOUND,

    /** The search is malformed, such as a vector of the wrong size. */
    BAD_REQUEST,

    OTHER,

    /** A code this client version does not recognise. */
    UNKNOWN,
}

internal object SearchErrorCodeSerializer : OpenEnumSerializer<SearchErrorCode>(
    name = "SearchErrorCode",
    unknown = SearchErrorCode.UNKNOWN,
    wire = mapOf(
        SearchErrorCode.POINT_NOT_FOUND to "point_not_found",
        SearchErrorCode.NOT_FOUND to "not_found",
        SearchErrorCode.BAD_REQUEST to "bad_request",
        SearchErrorCode.OTHER to "other",
    ),
)
