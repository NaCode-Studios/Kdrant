package dev.kdrant.benchmark

import dev.kdrant.QdrantClient
import dev.kdrant.dsl.CreateCollectionBuilder
import dev.kdrant.dsl.SearchBuilder
import dev.kdrant.measureRecall
import dev.kdrant.model.CollectionStatus
import dev.kdrant.model.Distance
import dev.kdrant.model.HnswConfig
import dev.kdrant.model.OptimizersConfig
import dev.kdrant.model.QuantizationConfig
import dev.kdrant.model.QuantizationSearchParams
import dev.kdrant.model.QueryInterface
import dev.kdrant.model.TurboQuantBitSize
import dev.kdrant.transport.rest.Kdrant
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.util.Locale
import java.util.Random

/**
 * What each index setting costs in answers, over the same points and the same queries.
 *
 * Not a JMH benchmark, because recall is not a time and does not move with the speed of the machine. It
 * does move a little from run to run, because Qdrant builds the graph on several threads.
 * `./gradlew :benchmarks:recallStudy` prints the table that `benchmarks/README.md` publishes.
 *
 * The points are made up and the way they are made up matters. Uniform random vectors have no
 * neighbourhoods to find, so every index looks bad over them and no embedding looks like them. These are
 * [CLUSTERS] clusters in [LATENT] dimensions, laid into [DIM] by a random projection with a little noise,
 * which is the shape embeddings have: many coordinates, few directions that matter. The queries are drawn
 * the same way and are not among the points.
 */
fun main(): Unit = runBlocking {
    val points = Embeddings(seed = 1)
    val vectors = List(POINTS) { points.next() }
    val queries = List(QUERIES) { QueryInterface.Vector(points.next()) }

    Kdrant(
        host = System.getenv("QDRANT_HOST") ?: "localhost",
        port = (System.getenv("QDRANT_PORT") ?: "6333").toInt(),
    ).use { client ->
        println("Qdrant ${client.serverVersion().version}, $POINTS points of $DIM dimensions, $QUERIES queries\n")
        println("| Index | Search | recall@$K | worst query |\n| --- | --- | --- | --- |")
        SETUPS.map { setup -> async { client.study(setup, vectors, queries) } }.awaitAll().flatten().forEach(::println)
    }
}

private class Setup(
    val name: String,
    val searches: List<Search>,
    val configure: CreateCollectionBuilder.() -> Unit,
)

private class Search(val name: String, val configure: SearchBuilder.() -> Unit)

private val asIs = Search("as it comes") {}

/** Rescoring on its own only reorders the hits already chosen. It needs more candidates than the limit to help. */
private fun oversampling(factor: Double) = Search("`rescore = true, oversampling = $factor`") {
    params { quantization = QuantizationSearchParams(rescore = true, oversampling = factor) }
}

private fun ef(value: Int) = Search("`hnswEf = $value`") { params { hnswEf = value } }

private val SETUPS = listOf(
    Setup("`m = 16`, the default", listOf(ef(16), asIs, ef(256))) {},
    Setup("`m = 4`", listOf(ef(16), asIs, ef(256))) { hnswConfig = HnswConfig(m = 4) },
    Setup("`m = 16`, scalar quantization", listOf(asIs, oversampling(2.0), oversampling(4.0))) {
        quantization = QuantizationConfig.Scalar()
    },
    Setup("`m = 16`, 4-bit turbo quantization", listOf(asIs, oversampling(2.0), oversampling(4.0))) {
        quantization = QuantizationConfig.Turbo(TurboQuantBitSize.BITS_4)
    },
    Setup("`m = 16`, binary quantization", listOf(asIs, oversampling(2.0), oversampling(4.0))) {
        quantization = QuantizationConfig.Binary()
    },
)

private suspend fun QdrantClient.study(
    setup: Setup,
    vectors: List<List<Float>>,
    queries: List<QueryInterface>,
): List<String> {
    val collection = "kdrant-recall-${SETUPS.indexOf(setup)}"
    runCatching { deleteCollection(collection) }
    createCollection(collection) {
        vector { size = DIM.toLong(); distance = Distance.COSINE }
        // One segment, so the table is about the setting and not about how many cores the server has: by
        // default Qdrant makes one per core and searches them all, which hides a poor graph.
        optimizers = OptimizersConfig(defaultSegmentNumber = 1, indexingThreshold = 1_000)
        setup.configure(this)
    }
    try {
        vectors.withIndex().chunked(1_000).forEach { batch ->
            upsert(collection, wait = true) { batch.forEach { (id, values) -> point(id.toLong()) { vector(values) } } }
        }
        awaitIndex(collection)
        return setup.searches.map { search ->
            val report = measureRecall(collection, queries, K, configure = search.configure)
            "| ${setup.name} | ${search.name} | ${percent(report.recall)} | ${percent(report.worst)} |"
        }
    } finally {
        deleteCollection(collection)
    }
}

/** An index still being built is not the one being measured. */
private suspend fun QdrantClient.awaitIndex(collection: String) {
    while (true) {
        val info = getCollection(collection)
        if (info.status == CollectionStatus.GREEN && (info.indexedVectorsCount ?: 0) >= POINTS) return
        delay(200)
    }
}

private fun percent(share: Double): String = String.format(Locale.ROOT, "%.1f%%", share * 100)

/** Draws vectors from one fixed set of clusters. The same seed gives the same ones, in the same order. */
private class Embeddings(seed: Long) {
    private val random = Random(seed)
    private val projection = List(LATENT) { gaussian(DIM, 1.0) }
    private val centres = List(CLUSTERS) { gaussian(LATENT, 1.0) }

    fun next(): List<Float> {
        val centre = centres[random.nextInt(CLUSTERS)]
        val latent = DoubleArray(LATENT) { centre[it] + random.nextGaussian() * SPREAD }
        return List(DIM) { d ->
            (latent.indices.sumOf { latent[it] * projection[it][d] } + random.nextGaussian() * NOISE).toFloat()
        }
    }

    private fun gaussian(size: Int, scale: Double) = DoubleArray(size) { random.nextGaussian() * scale }
}

private const val POINTS = 20_000
private const val QUERIES = 200
private const val K = 10
private const val DIM = 384
private const val LATENT = 32
private const val CLUSTERS = 200
private const val SPREAD = 0.6
private const val NOISE = 0.5
