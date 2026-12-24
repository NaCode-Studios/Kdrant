package dev.kdrant.model

import kotlinx.serialization.Serializable

/** Vector distance metric. Wire values match Qdrant exactly. */
@Serializable(with = DistanceSerializer::class)
public enum class Distance {
    COSINE,

    DOT,

    EUCLID,

    MANHATTAN,

    /** A metric this client version does not recognise. Only ever read, never sent. */
    UNKNOWN,
}

internal object DistanceSerializer : OpenEnumSerializer<Distance>(
    name = "Distance",
    unknown = Distance.UNKNOWN,
    wire = mapOf(
        Distance.COSINE to "Cosine",
        Distance.DOT to "Dot",
        Distance.EUCLID to "Euclid",
        Distance.MANHATTAN to "Manhattan",
    ),
)
