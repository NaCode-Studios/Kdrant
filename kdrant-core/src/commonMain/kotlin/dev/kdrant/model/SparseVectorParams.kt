package dev.kdrant.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Config for a named sparse vector under [CreateCollectionRequest.sparseVectors]. */
@Serializable
public data class SparseVectorParams(
    /** Query-time value modification (e.g. [Modifier.IDF] for BM25-style scoring). */
    @SerialName("modifier")
    public val modifier: Modifier? = null,
)

/** Query-time modification applied to sparse-vector values. */
@Serializable(with = ModifierSerializer::class)
public enum class Modifier {
    NONE,

    /** Inverse document frequency, from collection statistics (BM25-style scoring). */
    IDF,

    /** A modifier this client version does not recognise. Only ever read, never sent. */
    UNKNOWN,
}

internal object ModifierSerializer : OpenEnumSerializer<Modifier>(
    name = "Modifier",
    unknown = Modifier.UNKNOWN,
    wire = mapOf(
        Modifier.NONE to "none",
        Modifier.IDF to "idf",
    ),
)

/** Config enabling multi-vector (late-interaction / ColBERT) storage on a dense vector. */
@Serializable
public data class MultiVectorConfig(
    @SerialName("comparator")
    public val comparator: MultiVectorComparator,
)

/** How multi-vectors are compared. */
@Serializable(with = MultiVectorComparatorSerializer::class)
public enum class MultiVectorComparator {
    MAX_SIM,

    /** A comparator this client version does not recognise. Only ever read, never sent. */
    UNKNOWN,
}

internal object MultiVectorComparatorSerializer : OpenEnumSerializer<MultiVectorComparator>(
    name = "MultiVectorComparator",
    unknown = MultiVectorComparator.UNKNOWN,
    wire = mapOf(
        MultiVectorComparator.MAX_SIM to "max_sim",
    ),
)
