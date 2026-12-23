package dev.kdrant.testkit

import dev.kdrant.dsl.filter
import dev.kdrant.dsl.payloadOf
import dev.kdrant.model.Bm25Options
import dev.kdrant.model.DeleteSelector
import dev.kdrant.model.Direction
import dev.kdrant.model.InferenceInput
import dev.kdrant.model.PointId
import dev.kdrant.model.PointStruct
import dev.kdrant.model.PointVectors
import dev.kdrant.model.ReadConsistency
import dev.kdrant.model.RequestOptions
import dev.kdrant.model.ShardKey
import dev.kdrant.model.ShardKeySelector
import dev.kdrant.model.SnowballLanguage
import dev.kdrant.model.StemmingAlgorithm
import dev.kdrant.model.StopwordLanguage
import dev.kdrant.model.Stopwords
import dev.kdrant.model.Tokenizer
import dev.kdrant.model.UpdateMode
import dev.kdrant.model.UpsertCondition
import dev.kdrant.model.VectorData
import dev.kdrant.model.WithPayload
import dev.kdrant.model.WithVector
import dev.kdrant.model.WriteOrdering
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Duration.Companion.seconds

/** Everything a request can be told besides what it is for. */
internal val everyOption = RequestOptions(
    timeout = 5.seconds,
    consistency = ReadConsistency.Majority,
    ordering = WriteOrdering.STRONG,
    shardKey = ShardKeySelector.WithFallback(target = ShardKey.of("acme"), fallback = ShardKey.of("shared")),
)

private val one = listOf(PointId.num(1))
private val byId = DeleteSelector.Ids(one)
private val byFilter = DeleteSelector.ByFilter(filter { must { "lang" eq "xx" } })
private val outdated = filter { must { "version" lt 3 } }
private val point = PointStruct(PointId.num(1), VectorData.Dense(listOf(0.1f)))
private val stored = listOf(PointVectors(PointId.num(1), VectorData.Dense(listOf(0.1f))))
private val modelOptions = mapOf("truncate" to JsonPrimitive(true))

/** Writes, with every condition and option they take. */
internal fun MutableList<RequestScenario>.writes() {
    UpdateMode.entries.forEach { choice ->
        scenario("upsert $choice") { c ->
            c.withOptions(everyOption).upsert("docs") {
                mode = choice
                updateFilter { must { "version" lt 3 } }
                point(1) { vector(0.1f) }
            }
        }
    }
    scenario("upsertFlowWhen") { c ->
        c.upsert("docs", flowOf(point), UpsertCondition(filter = outdated))
    }
    vectorShapes().forEach { (shape, data) ->
        scenario("upsert $shape") { c -> c.upsert("docs", flowOf(PointStruct(PointId.num(1), data))) }
    }
    WriteOrdering.entries.forEach { choice ->
        scenario("write ordering $choice") { c ->
            c.withOptions(RequestOptions(ordering = choice)).delete("docs", one)
        }
    }
    payloadWrites()
    scenario("updateVectorsWhen") { c ->
        c.withOptions(everyOption).updateVectors("docs", stored) { must { "version" lt 3 } }
    }
    scenario("deleteVectorsByFilter") { c ->
        c.withOptions(everyOption).deleteVectors("docs", listOf("text"), byFilter)
    }
    scenario("deleteVectorsOnShard") { c -> c.withOptions(everyOption).deleteVectors("docs", listOf("text"), byId) }
    scenario("deleteOnShard") { c -> c.withOptions(everyOption).delete("docs", one) }
    scenario("deleteByFilterOnShard") { c ->
        c.withOptions(everyOption).delete("docs") { must { "lang" eq "xx" } }
    }
    batchedWrites()
}

private fun vectorShapes(): Map<String, VectorData> = mapOf(
    "sparse" to VectorData.Sparse(listOf(1, 7), listOf(0.5f, 0.25f)),
    "multi" to VectorData.MultiDense(listOf(listOf(0.1f), listOf(0.2f))),
    "named" to VectorData.Named(
        mapOf(
            "title" to VectorData.DenseArray(floatArrayOf(0.1f)),
            "tokens" to VectorData.MultiDense(listOf(listOf(0.1f), listOf(0.2f))),
            "words" to VectorData.Sparse(listOf(1), listOf(0.5f)),
            "bm25" to VectorData.Inference(InferenceInput.bm25("the text", everyBm25Option)),
        ),
    ),
    "document" to VectorData.Inference(InferenceInput.Document("the text", "a/model", modelOptions)),
    "image" to
        VectorData.Inference(InferenceInput.Image(JsonPrimitive("https://example.com/a"), "a/model", modelOptions)),
    "object" to VectorData.Inference(InferenceInput.Custom(payloadOf("a" to 1), "a/model", modelOptions)),
)

internal val everyBm25Option = Bm25Options(
    k = 1.2,
    b = 0.75,
    avgLen = 256.0,
    tokenizer = Tokenizer.WORD,
    language = "english",
    lowercase = true,
    asciiFolding = true,
    stopwords = Stopwords(listOf(StopwordLanguage.ENGLISH), listOf("lorem")),
    stemmer = StemmingAlgorithm.Snowball(SnowballLanguage.ENGLISH),
    minTokenLen = 2,
    maxTokenLen = 20,
)

private fun MutableList<RequestScenario>.payloadWrites() {
    for ((name, selector) in mapOf("ids" to byId, "filter" to byFilter)) {
        scenario("setPayload by $name") { c ->
            c.withOptions(everyOption).setPayload("docs", payloadOf("a" to null), selector, key = "nested.path")
        }
        scenario("overwritePayload by $name") { c ->
            c.withOptions(everyOption).overwritePayload("docs", payloadOf("a" to listOf(1)), selector, wait = true)
        }
        scenario("deletePayload by $name") { c ->
            c.withOptions(everyOption).deletePayload("docs", listOf("draft"), selector)
        }
        scenario("clearPayload by $name") { c -> c.withOptions(everyOption).clearPayload("docs", selector) }
    }
}

private fun MutableList<RequestScenario>.batchedWrites() {
    scenario("batchUpdateWithEveryOption") { c ->
        c.withOptions(everyOption).batchUpdate("docs", wait = true) {
            upsert {
                mode = UpdateMode.UPDATE_ONLY
                updateFilter { must { "version" lt 3 } }
                point(2) { vector(0.5f) }
            }
            for (selector in listOf(byId, byFilter)) {
                setPayload(payloadOf("reviewed" to true), selector, key = "meta")
                overwritePayload(payloadOf("lang" to "it"), selector)
                deletePayload(listOf("draft"), selector)
                clearPayload(selector)
                deleteVectors(listOf("text"), selector)
                delete(selector)
            }
            updateVectors(stored) { must { "version" lt 3 } }
        }
    }
}

/** Reads that are not searches. */
internal fun MutableList<RequestScenario>.reads() {
    listOf(
        ReadConsistency.Factor(2),
        ReadConsistency.Majority,
        ReadConsistency.Quorum,
        ReadConsistency.All,
    ).forEach { choice ->
        scenario("read consistency $choice") { c ->
            c.withOptions(RequestOptions(consistency = choice)).count("docs")
        }
    }
    scenario("countOnShard") { c -> c.withOptions(everyOption).count("docs") }
    scenario("countOnSeveralShards") { c ->
        c.withOptions(RequestOptions(shardKey = ShardKeySelector.of(ShardKey.of("a"), ShardKey.of(7L)))).count("docs")
    }
    scenario("retrieveNamedVectors") { c ->
        c.withOptions(everyOption)
            .retrieve("docs", one, WithVector.include("title"), withPayload = WithPayload.exclude("body"))
    }
    scenario("scrollFrom") { c ->
        c.withOptions(everyOption).scroll("docs") { startAt = PointId.num(9); withVectors("title") }.toList()
    }
    scenario("scrollOrderedByFloat") { c ->
        c.scroll("docs") { orderBy("score", Direction.ASC, startFrom = 0.5) }.toList()
    }
    scenario("scrollOrderedByDatetime") { c ->
        c.scroll("docs") { orderByDatetime("at", startFrom = "2026-01-01T00:00:00Z") }.toList()
    }
    scenario("facetOnShard") { c -> c.withOptions(everyOption).facet("docs", key = "lang") }
}
