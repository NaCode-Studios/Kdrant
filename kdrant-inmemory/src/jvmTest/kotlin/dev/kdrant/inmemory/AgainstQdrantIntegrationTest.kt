package dev.kdrant.inmemory

import dev.kdrant.QdrantClient
import dev.kdrant.dsl.SearchBuilder
import dev.kdrant.dsl.payloadOf
import dev.kdrant.model.Condition
import dev.kdrant.model.Distance
import dev.kdrant.model.FieldMatcher
import dev.kdrant.model.Filter
import dev.kdrant.model.GeoPoint
import dev.kdrant.model.MinShould
import dev.kdrant.model.PointId
import dev.kdrant.model.PointStruct
import dev.kdrant.model.ScoredPoint
import dev.kdrant.model.VectorData
import dev.kdrant.testkit.QdrantServer
import dev.kdrant.transport.rest.Kdrant
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import kotlin.math.abs
import kotlin.random.Random

/**
 * The same random requests asked of this transport and of a real server. The contract says what was thought of,
 * and this looks for what was not. The seed is fixed, so a difference found once is found again.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AgainstQdrantIntegrationTest {

    private lateinit var server: QdrantServer
    private lateinit var real: QdrantClient
    private val memory = KdrantInMemory()
    private val random = Random(20_261_223)

    @BeforeAll
    fun fillBoth() = runBlocking {
        server = QdrantServer.startOrSkip()
        real = Kdrant(server.host, server.restPort)
        val points = List(POINTS) { i -> PointStruct(PointId.num(i + 1L), vectors(), payload()) }
        for (client in listOf(real, memory)) {
            client.createCollection(NAME) {
                for (metric in Distance.entries.filter { it.name != "UNKNOWN" }) {
                    namedVector(metric.name) { size = SIZE.toLong(); distance = metric }
                }
                sparseVector("sparse")
            }
            client.upsert(NAME, points.asFlow(), wait = true)
        }
    }

    @AfterAll
    fun stop() {
        if (::real.isInitialized) real.close()
        if (::server.isInitialized) server.close()
    }

    @Test
    fun `a random filter selects the same points`() = runBlocking {
        var telling = 0
        val found = (1..FILTERS).mapNotNull {
            val wanted = filter(depth = 2)
            val expected = real.selected(wanted)
            if (expected.size in 1..<POINTS) telling++
            val actual = memory.selected(wanted)
            if (expected == actual) null else "$wanted\n  Qdrant    $expected\n  in memory $actual"
        }
        assertTrue(telling > FILTERS / 3, "only $telling filters selected some points and left others")
        assertTrue(found.isEmpty()) { "${found.size} of $FILTERS filters differ:\n" + found.take(5).joinToString("\n") }
    }

    @Test
    fun `a random search scores the same points the same`() = runBlocking {
        val found = (1..SEARCHES).mapNotNull {
            val search = search()
            val expected = real.search(NAME, configure = search)
            val actual = memory.search(NAME, configure = search)
            difference(expected, actual)?.let { why -> "search $it: $why" }
        }
        assertTrue(found.isEmpty()) { "${found.size} of $SEARCHES searches differ:\n" + found.take(5).joinToString("\n") }
    }

    /** Equal scores may come in either order, so a point is looked up by id unless it ties with the last one. */
    private fun difference(expected: List<ScoredPoint>, actual: List<ScoredPoint>): String? {
        if (expected.size != actual.size) return "${expected.size} hits from Qdrant and ${actual.size} in memory"
        val apart = expected.zip(actual).firstOrNull { (a, b) -> abs(a.score - b.score) > 1e-3 * (1 + abs(a.score)) }
        if (apart != null) return "scores ${expected.map { it.score }} from Qdrant and ${actual.map { it.score }} in memory"
        val last = expected.lastOrNull()?.score ?: return null
        val sure = { hits: List<ScoredPoint> -> hits.filter { abs(it.score - last) > 2e-3 * (1 + abs(last)) }.map { it.id }.toSet() }
        return if (sure(expected) == sure(actual)) null else "${sure(expected)} from Qdrant and ${sure(actual)} in memory"
    }

    private suspend fun QdrantClient.selected(wanted: Filter): List<PointId> =
        scroll(NAME, pageSize = POINTS) { filter(wanted) }.toList().map { it.id }

    // --- What is stored ---------------------------------------------------------------------------

    // Drawn from the whole range, so two points hardly ever tie and a fusion by place has one right answer.
    private fun dense() = List(SIZE) { random.nextFloat() * 4 - 2 }

    private fun sparse(): VectorData.Sparse {
        val indices = (0..9).shuffled(random).take(random.nextInt(1, 5)).sorted()
        return VectorData.Sparse(indices, indices.map { random.nextFloat() * 3 + 0.1f })
    }

    private fun vectors() = VectorData.Named(
        Distance.entries.filter { it.name != "UNKNOWN" }.associate { it.name to VectorData.Dense(dense()) } +
            if (random.nextInt(4) == 0) emptyMap() else mapOf("sparse" to sparse()),
    )

    private fun payload() = payloadOf(*KEYS.filter { random.nextInt(5) > 0 }.map { it to value(2) }.toTypedArray())

    private fun value(depth: Int): Any? = when (random.nextInt(if (depth == 0) 7 else 10)) {
        0 -> null
        1 -> random.nextInt(4)
        2 -> random.nextInt(8) / 2.0
        3 -> random.nextBoolean()
        4 -> TEXTS.random(random)
        5 -> TIMES.random(random)
        6 -> mapOf("lon" to random.nextInt(-10, 11), "lat" to random.nextInt(-10, 11))
        7 -> KEYS.filter { random.nextBoolean() }.associateWith { value(depth - 1) }
        else -> List(random.nextInt(4)) { value(depth - 1) }
    }

    // --- What is asked ----------------------------------------------------------------------------

    private fun filter(depth: Int): Filter {
        fun some(): List<Condition>? = if (random.nextInt(3) == 0) List(random.nextInt(1, 3)) { condition(depth) } else null
        val conditions = Filter(
            must = some(),
            should = some(),
            mustNot = some(),
            minShould = if (random.nextInt(6) == 0) MinShould(List(3) { condition(depth) }, minCount = 2) else null,
        )
        return if (conditions == Filter()) Filter(must = listOf(condition(depth))) else conditions
    }

    private fun condition(depth: Int): Condition = when (random.nextInt(if (depth == 0) 9 else 11)) {
        0 -> Condition.IsEmpty(path())
        1 -> Condition.IsNull(path())
        2 -> Condition.HasId(List(3) { PointId.num(random.nextLong(1, POINTS + 1L)) })
        3 -> Condition.HasVector("sparse")
        9 -> Condition.Sub(filter(depth - 1))
        10 -> Condition.Nested(KEYS.random(random), filter(depth - 1))
        else -> Condition.Field(path(), matcher())
    }

    private fun path(): String {
        val key = KEYS.random(random)
        return when (random.nextInt(8)) {
            0 -> "$key.${KEYS.random(random)}"
            1 -> "$key[]"
            2 -> "$key[].${KEYS.random(random)}"
            3 -> "$key[${random.nextInt(3)}]"
            4 -> "$key[0].${KEYS.random(random)}"
            else -> key
        }
    }

    private fun matcher(): FieldMatcher = when (random.nextInt(12)) {
        0 -> FieldMatcher.Match(listOf(JsonPrimitive(random.nextInt(4)), JsonPrimitive(true), JsonPrimitive("it")).random(random))
        1 -> FieldMatcher.MatchAny(List(2) { JsonPrimitive(TEXTS.random(random)) })
        2 -> FieldMatcher.MatchAny(List(2) { JsonPrimitive(random.nextInt(4)) })
        3 -> FieldMatcher.MatchExcept(List(2) { JsonPrimitive(TEXTS.random(random)) })
        4 -> FieldMatcher.MatchText(TEXTS.random(random))
        5 -> FieldMatcher.MatchTextAny(TEXTS.random(random))
        6 -> FieldMatcher.MatchPhrase(TEXTS.random(random))
        7 -> FieldMatcher.Range(gte = random.nextInt(3).toDouble(), lt = random.nextInt(2, 6).toDouble())
        8 -> FieldMatcher.DatetimeRange(gt = TIMES.random(random), lte = TIMES.random(random))
        9 -> FieldMatcher.ValuesCount(gte = random.nextInt(3), lt = random.nextInt(2, 5))
        10 -> FieldMatcher.GeoRadius(geo(), radius = random.nextInt(1, 12) * 111_000.0 + 7)
        else -> random.nextInt(-9, 9).let { west ->
            FieldMatcher.GeoBoundingBox(GeoPoint(lon = west + .5, lat = 7.5), GeoPoint(lon = west + 6.5, lat = -7.5))
        }
    }

    private fun geo() = GeoPoint(lon = random.nextInt(-10, 11) + .5, lat = random.nextInt(-10, 11) + .5)

    private fun search(): SearchBuilder.() -> Unit {
        val metrics = Distance.entries.filter { it.name != "UNKNOWN" }.map { it.name }
        val (wanted, weights) = if (random.nextBoolean()) filter(depth = 1) to null else null to listOf(2f, 1f)
        val first = metrics.random(random) to dense()
        val second = metrics.random(random) to dense()
        val words = sparse()
        val many = random.nextInt(1, 40)
        val skipped = random.nextInt(3)
        return when (random.nextInt(4)) {
            0 -> {
                {
                    query(first.second); using = first.first; wanted?.let(::filter); limit = many; offset = skipped; params { exact = true }
                }
            }
            1 -> { { querySparse(words.indices, words.values); using = "sparse"; wanted?.let(::filter); limit = many } }
            2 -> {
                {
                    prefetch { query(first.second); using = first.first; limit = 25; params { exact = true } }
                    query(second.second)
                    using = second.first
                    wanted?.let(::filter)
                    limit = many
                }
            }
            else -> {
                {
                    prefetch { query(first.second); using = first.first; limit = 25; params { exact = true } }
                    prefetch { querySparse(words.indices, words.values); using = "sparse"; limit = 20 }
                    if (many % 2 == 0) rrf(weights = weights) else dbsf()
                    wanted?.let(::filter)
                    limit = many
                }
            }
        }
    }

    private companion object {
        const val NAME = "both"
        const val POINTS = 200
        const val SIZE = 4
        const val FILTERS = 1_500
        const val SEARCHES = 600
        val KEYS = listOf("a", "b", "c")
        val TEXTS = listOf("it", "en it", "IT", "the quick brown fox", "quick-brown", "", "7")
        val TIMES = listOf("2024-06-01", "2024-06-01T10:00:00Z", "2024-06-01T10:00:00+02:00", "2024-06-02 09:30:00")
    }
}
