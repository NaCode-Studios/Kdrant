package dev.kdrant.model

import kotlinx.serialization.Serializable

/** Storage datatype for vector elements. Defaults to [FLOAT32] server-side when omitted. */
@Serializable(with = VectorDatatypeSerializer::class)
public enum class VectorDatatype {
    FLOAT32,

    UINT8,

    FLOAT16,

    /** TurboQuant 4-bit primary storage. Qdrant stores no original float vector. */
    TURBO4,

    /** TurboQuant 8-bit primary storage. Qdrant 1.20 and later. */
    TURBO8,

    /** TurboQuant 16-bit primary storage. Qdrant 1.20 and later. */
    TURBO16,

    /** A datatype this client version does not recognise. Only ever read, never sent. */
    UNKNOWN,
}

internal object VectorDatatypeSerializer : OpenEnumSerializer<VectorDatatype>(
    name = "VectorDatatype",
    unknown = VectorDatatype.UNKNOWN,
    wire = mapOf(
        VectorDatatype.FLOAT32 to "float32",
        VectorDatatype.UINT8 to "uint8",
        VectorDatatype.FLOAT16 to "float16",
        VectorDatatype.TURBO4 to "turbo4",
        VectorDatatype.TURBO8 to "turbo8",
        VectorDatatype.TURBO16 to "turbo16",
    ),
)
