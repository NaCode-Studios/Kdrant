@file:OptIn(InternalKdrantApi::class)

package dev.kdrant

import dev.kdrant.internal.InternalKdrantApi
import dev.kdrant.internal.KdrantJson
import dev.kdrant.model.AcornSearchParams
import dev.kdrant.model.OptimizationStatus
import dev.kdrant.model.PointId
import dev.kdrant.model.SearchError
import dev.kdrant.model.SearchErrorCode
import dev.kdrant.model.WithVector
import kotlinx.serialization.encodeToString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Values whose JSON is not the plain object their class suggests. */
class WireShapeTest {

    /** Left out, `enable` means false to the server, and the search silently runs without ACORN. */
    @Test
    fun askingForAcornSaysSo() {
        assertEquals("""{"enable":true}""", KdrantJson.encodeToString(AcornSearchParams()))
        assertEquals("""{"enable":false}""", KdrantJson.encodeToString(AcornSearchParams(enable = false)))
    }

    @Test
    fun withVectorIsABooleanOrAListOfNames() {
        val shapes = mapOf(
            WithVector.All to "true",
            WithVector.None to "false",
            WithVector.include("title", "body") to """["title","body"]""",
        )
        shapes.forEach { (value, wire) ->
            assertEquals(wire, KdrantJson.encodeToString(value))
            assertEquals(value, KdrantJson.decodeFromString(wire))
        }
        assertFailsWith<IllegalArgumentException> { WithVector.Include(emptyList()) }
    }

    @Test
    fun aFailedSearchSaysWhichPointWasMissing() {
        val missing = KdrantJson.decodeFromString<SearchError>(
            """{"code":"point_not_found","message":"No point with id 7 found","point_id":7}""",
        )
        assertEquals(
            SearchError(SearchErrorCode.POINT_NOT_FOUND, "No point with id 7 found", PointId.num(7)),
            missing,
        )

        val newer = KdrantJson.decodeFromString<SearchError>("""{"code":"too_busy","message":"later"}""")
        assertEquals(SearchError(SearchErrorCode.UNKNOWN, "later"), newer)
    }

    @Test
    fun anOptimizationIsAWordOrAReason() {
        val shapes = mapOf(
            "\"optimizing\"" to OptimizationStatus.Running,
            "\"done\"" to OptimizationStatus.Done,
            """{"cancelled":"collection changed"}""" to OptimizationStatus.Cancelled("collection changed"),
            """{"error":"disk full"}""" to OptimizationStatus.Failed("disk full"),
        )
        shapes.forEach { (wire, value) ->
            assertEquals(value, KdrantJson.decodeFromString(wire))
            assertEquals(wire, KdrantJson.encodeToString(value))
        }
        assertEquals(
            OptimizationStatus.Unknown("\"paused\""),
            KdrantJson.decodeFromString<OptimizationStatus>("\"paused\""),
        )
    }
}
