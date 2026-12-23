package dev.kdrant

import dev.kdrant.model.ReadConsistency
import dev.kdrant.model.RequestOptions
import dev.kdrant.model.ShardKey
import dev.kdrant.model.ShardKeySelector
import dev.kdrant.model.WriteOrdering
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class RequestOptionsTest {

    @Test
    fun aTimeoutIsRoundedUpToTheWholeSecondsQdrantCounts() {
        assertEquals(1, RequestOptions(timeout = 1.milliseconds).timeoutSeconds)
        assertEquals(2, RequestOptions(timeout = 2.seconds).timeoutSeconds)
        assertEquals(3, RequestOptions(timeout = 2_001.milliseconds).timeoutSeconds)
        assertNull(RequestOptions().timeoutSeconds)
    }

    @Test
    fun aViewOfAViewKeepsWhatTheSecondDoesNotSet() {
        val key = ShardKeySelector.of(ShardKey.of("eu"))
        val outer = RequestOptions(consistency = ReadConsistency.All, shardKey = key)

        val both = outer + RequestOptions(consistency = ReadConsistency.Majority, ordering = WriteOrdering.STRONG)

        assertEquals(RequestOptions(null, ReadConsistency.Majority, WriteOrdering.STRONG, key), both)
    }

    @Test
    fun valuesThatMeanNothingAreRefused() {
        assertFailsWith<IllegalArgumentException> { RequestOptions(timeout = 0.seconds) }
        assertFailsWith<IllegalArgumentException> { ReadConsistency.Factor(0) }
        assertFailsWith<IllegalArgumentException> { ShardKeySelector.of() }
    }
}
