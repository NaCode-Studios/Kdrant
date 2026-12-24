package dev.kdrant.cli

import dev.kdrant.QdrantClient
import dev.kdrant.RecallReport
import dev.kdrant.indexGaps
import dev.kdrant.measureRecall
import dev.kdrant.model.QueryInterface
import dev.kdrant.model.filterFromJson
import dev.kdrant.sampleQueries
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * The commands whose exit code is an answer: a filter no index serves and a recall below the one asked for
 * both end in 1, so either can sit in a deploy script or a scheduled job and stop it.
 */
internal object Checks {

    /** Names every condition of a filter that no payload index of the collection can answer. */
    suspend fun filter(client: QdrantClient, arguments: Arguments, files: Files, out: (String) -> Unit): Int {
        val collection = arguments.require(1, "a collection name: kdrant check-filter <collection> '<filter as JSON>'")
        val json = arguments.option("file")?.let { read(files, it) }
            ?: arguments.require(2, "a filter as JSON, or --file FILE")
        val gaps = client.getCollection(collection).indexGaps(filterFromJson(json))
        if (gaps.isEmpty()) {
            out("every condition has an index that answers it")
            return 0
        }
        gaps.forEach { out(it.toString()) }
        return 1
    }

    /** Measures how much of the exact answer the index finds, over sampled points or the queries of a file. */
    suspend fun recall(client: QdrantClient, arguments: Arguments, files: Files, out: (String) -> Unit): Int {
        val collection = arguments.require(1, "a collection name: kdrant recall <collection>")
        val queries = arguments.option("queries")?.let { vectors(read(files, it), it) }
            ?: client.sampleQueries(collection, arguments.intOption("sample") ?: DEFAULT_SAMPLE)
        val vector = arguments.option("using")
        val ef = arguments.intOption("ef")
        val minimum = arguments.doubleOption("min")
        if (queries.isEmpty()) fail("$collection has no points to sample")

        val report = client.measureRecall(collection, queries, k = arguments.intOption("k") ?: DEFAULT_K) {
            using = vector
            ef?.let { params { hnswEf = it } }
        }
        describe(report).forEach(out)
        return if (minimum != null && report.recall < minimum) {
            out("below the $minimum asked for")
            1
        } else {
            0
        }
    }

    private fun describe(report: RecallReport): List<String> = listOf(
        "recall@${report.k}\t${report.recall}",
        "worst query\t${report.worst}",
        "queries\t${report.queries}",
        "indexed\t${report.indexedTime}",
        "exact\t${report.exactTime}",
    )

    private fun vectors(json: String, path: String): List<QueryInterface> = try {
        Json.decodeFromString(ListSerializer(ListSerializer(Float.serializer())), json).map {
            QueryInterface.Vector(it)
        }
    } catch (e: SerializationException) {
        throw CliFailure("$path has to hold a JSON array of vectors, each an array of numbers: ${e.message}")
    }

    private fun read(files: Files, path: String): String = files.read(path) ?: fail("could not read $path")

    private const val DEFAULT_K = 10
    private const val DEFAULT_SAMPLE = 100
}
