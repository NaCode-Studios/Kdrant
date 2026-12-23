@file:Suppress("DEPRECATION", "LongMethod") // Lists of scenarios. There is no logic in them to take apart.

package dev.kdrant.testkit

import dev.kdrant.QdrantClient
import dev.kdrant.dsl.payloadOf
import dev.kdrant.model.ClusterOperation
import dev.kdrant.model.CompressionRatio
import dev.kdrant.model.DeleteSelector
import dev.kdrant.model.Direction
import dev.kdrant.model.Distance
import dev.kdrant.model.Expression
import dev.kdrant.model.GeoPoint
import dev.kdrant.model.Memory
import dev.kdrant.model.OptimizersConfig
import dev.kdrant.model.PointId
import dev.kdrant.model.PointVectors
import dev.kdrant.model.QuantizationConfig
import dev.kdrant.model.QueryInterface
import dev.kdrant.model.QuotaConfig
import dev.kdrant.model.ShardKey
import dev.kdrant.model.SnowballLanguage
import dev.kdrant.model.StemmingAlgorithm
import dev.kdrant.model.Tokenizer
import dev.kdrant.model.VectorData
import dev.kdrant.model.VectorDatatype
import dev.kdrant.model.WithPayload
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.JsonPrimitive

/**
 * One client call, named. What a scenario proves is what the engine puts on the wire for it, so its
 * answer is irrelevant and no server is involved.
 */
class RequestScenario(val name: String, val call: suspend (QdrantClient) -> Unit)

/**
 * Every request shape the client can produce, driven through both engines by their coverage tests.
 *
 * A field Qdrant accepts and no scenario here sets is a field the coverage test reports, so adding
 * support for one means adding it here, once, for REST and gRPC together.
 */
val requestScenarios: List<RequestScenario> = buildList {
    collections()
    collectionSettings()
    payloadIndexes()
    points()
    writes()
    reads()
    search()
    searches()
    service()
    cluster()
    administration()
}

internal fun MutableList<RequestScenario>.scenario(name: String, call: suspend (QdrantClient) -> Unit) {
    add(RequestScenario(name, call))
}

/** Collections and payload indexes. */
private fun MutableList<RequestScenario>.collections() {
    scenario("createCollection") { c ->
        c.createCollection("docs") {
            vector { size = 768; distance = Distance.COSINE; onDisk = true }
            sparseVector("bm25")
            onDiskPayload = true
            shardNumber = 2
        }
    }
    scenario("createPayloadIndex") { c ->
        c.createPayloadIndex("docs", "body") {
            text {
                tokenizer = Tokenizer.MULTILINGUAL
                minTokenLen = 2
                maxTokenLen = 20
                lowercase = true
                phraseMatching = true
                onDisk = true
            }
        }
    }
    // Qdrant 1.19. These are the cases the vendored schema could not validate until it was
    // refreshed off a released tag, which is why they are here rather than only in the unit
    // tests: the shapes were written against a document that predated the features.
    scenario("createCollectionWithMemoryTiers") { c ->
        c.createCollection("docs") {
            vector {
                size = 768
                distance = Distance.COSINE
                datatype = VectorDatatype.TURBO4
                memory = Memory.CACHED
            }
            payloadMemory = Memory.COLD
        }
    }
    scenario("createPayloadIndexWithPrefix") { c ->
        c.createPayloadIndex("docs", "sku") {
            keyword { prefixMatching = true; memory = Memory.PINNED }
        }
    }
    // The three the guard's own name promised and did not cover. updateCollection in particular was
    // the operation that could not send half of what Qdrant takes until `params` existed.
    scenario("updateCollection") { c ->
        c.updateCollection("docs") {
            optimizers = OptimizersConfig(indexingThreshold = 30_000)
            replicationFactor = 2
            writeConsistencyFactor = 1
            readFanOutFactor = 1
            payloadMemory = Memory.CACHED
        }
    }
    // The quantization families and the index options that had no way to be sent, validated against
    // the same published schema as everything else.
    scenario("createCollectionQuantized") { c ->
        c.createCollection("docs") {
            vector { size = 384; distance = Distance.COSINE }
            quantization = QuantizationConfig.Product(
                compression = CompressionRatio.X16,
                memory = Memory.PINNED,
            )
        }
    }
    scenario("createPayloadIndexStemmed") { c ->
        c.createPayloadIndex("docs", "body") {
            text {
                tokenizer = Tokenizer.WORD
                asciiFolding = true
                stemmer = StemmingAlgorithm.Snowball(
                    SnowballLanguage.ITALIAN,
                )
                enableHnsw = false
            }
        }
    }
}

/** Points, payloads and vectors. */
private fun MutableList<RequestScenario>.points() {
    scenario("upsert") { c ->
        c.upsert("docs", wait = true) {
            point(1) { vector(0.1f, 0.2f); payload("lang" to "en", "year" to 2026) }
            point("550e8400-e29b-41d4-a716-446655440000") { vector(listOf(0.3f, 0.4f)) }
        }
    }
    scenario("scroll") { c ->
        c.scroll("docs", pageSize = 2) {
            withPayload = WithPayload.Include(listOf("lang"))
            orderBy("ts", Direction.DESC, startFrom = 100)
            shardKey = ShardKey.of("eu-west")
        }.toList()
    }
    scenario("count") { c -> c.count("docs", exact = true) { must { "lang" eq "en" } } }
    scenario("retrieve") { c ->
        c.retrieve("docs", listOf(PointId.num(1)), withPayload = WithPayload.All, withVector = true)
    }
    scenario("delete") { c -> c.delete("docs") { must { "lang" eq "xx" } } }
    scenario("setPayload") { c ->
        c.setPayload("docs", payloadOf("reviewed" to true), DeleteSelector.Ids(listOf(PointId.num(1))))
    }
    scenario("deletePayload") { c ->
        c.deletePayload("docs", listOf("draft"), DeleteSelector.Ids(listOf(PointId.num(1))))
    }
    scenario("clearPayload") { c -> c.clearPayload("docs", DeleteSelector.Ids(listOf(PointId.num(1)))) }
    scenario("updateVectors") { c ->
        c.updateVectors("docs", listOf(PointVectors(PointId.num(1), VectorData.Dense(listOf(0.1f)))))
    }
    scenario("deleteVectors") { c ->
        c.deleteVectors("docs", listOf("text"), DeleteSelector.Ids(listOf(PointId.num(1))))
    }
    scenario("batchUpdate") { c ->
        c.batchUpdate("docs", wait = true) {
            upsert { point(2) { vector(0.5f, 0.6f) } }
            setPayload(payloadOf("reviewed" to true), byId(2L))
            overwritePayload(payloadOf("lang" to "it"), byId(2L))
            deletePayload(listOf("draft"), byId(2L))
            clearPayload(byFilter { must { "stale" eq true } })
            updateVectors(listOf(PointVectors(PointId.num(2), VectorData.Dense(listOf(0.7f)))))
            deleteVectors(listOf("text"), byId(2L))
            delete(byFilter { must { "lang" eq "xx" } })
        }
    }
    // Server-side inference. The round trip needs a Qdrant with a provider configured, which CI
    // does not have; what CI can hold is the request shape, against Qdrant's own schema.
    scenario("upsertDocument") { c ->
        c.upsert("docs", wait = true) {
            point(3) { document("the text the server embeds", model = "jinaai/jina-embeddings-v2-base-en") }
            point(4) { image("https://example.com/a.jpg", model = "Qdrant/clip-ViT-B-32-vision") }
        }
    }
    scenario("scrollSlice") { c ->
        c.scroll("docs", pageSize = 2) {
            filter { must { slice(index = 3, total = 4) } }
        }.toList()
    }
}

/** Queries, facets and the distance matrix. */
private fun MutableList<RequestScenario>.search() {
    scenario("query") { c ->
        c.search("docs") {
            query(0.1f, 0.2f)
            limit = 5
            offset = 10
            scoreThreshold = 0.5
            withPayload = WithPayload.All
            withVector = true
            shardKey = ShardKey.of("eu-west")
            params { hnswEf = 128; exact = false }
            prefetch { query(listOf(0.1f, 0.2f)); limit = 50 }
            filter {
                must {
                    "lang" eq "en"
                    "year" gte 2020
                    matchAny("tag", "a", "b")
                    matchText("body", "vector search")
                    geoRadius("home", GeoPoint(45.0, 9.0), radius = 1000.0)
                    valuesCount("tags", gte = 1)
                    nested("authors") { must { "name" eq "ada" } }
                }
                should { isEmpty("draft"); hasVector("") }
                mustNot { hasId(PointId.num(9)) }
                minShould(1) { "a" eq 1; "b" eq 2 }
            }
        }
    }
    scenario("queryBatch") { c -> c.searchBatch("docs") { search { query(0.1f); limit = 3 } } }
    scenario("queryGroups") { c ->
        c.searchGroups("docs", groupBy = "lang", groupSize = 2, limit = 4) { query(0.1f) }
    }
    scenario("queryDocument") { c ->
        c.search("docs") {
            queryDocument("what to look for", model = "jinaai/jina-embeddings-v2-base-en")
            limit = 5
        }
    }
    scenario("facet") { c -> c.facet("docs", key = "lang", limit = 10, exact = true) { must { "year" gte 2020 } } }
    scenario("queryWithMmr") { c ->
        c.search("docs") { query(0.1f, 0.2f); mmr(diversity = 0.7f, candidatesLimit = 50) }
    }
    scenario("queryWithFormula") { c ->
        c.search("docs") {
            prefetch { query(listOf(0.1f, 0.2f)); limit = 100 }
            formula(
                Expression.sum(
                    Expression.score,
                    Expression.mult(Expression.key("popularity"), Expression.of(0.5)),
                    Expression.expDecay(Expression.DatetimeKey("published"), scale = 86_400.0),
                    Expression.Div(
                        left = Expression.Pow(Expression.score, Expression.of(2)),
                        right = Expression.Sqrt(Expression.key("views")),
                        byZeroDefault = 0.0,
                    ),
                    Expression.geoDistance(GeoPoint(lon = 9.0, lat = 45.0), to = "where"),
                ),
                defaults = mapOf("popularity" to JsonPrimitive(0.0)),
            )
        }
    }
    scenario("queryWithRelevanceFeedback") { c ->
        c.search("docs") {
            relevanceFeedback {
                target(listOf(0.1f, 0.2f))
                feedback(QueryInterface.Vector(listOf(0.3f, 0.4f)), 1.0f)
                feedback(QueryInterface.ById(PointId.num(7)), -0.5f)
                naive(a = 1.0f, b = 0.5f, c = 0.25f)
            }
            limit = 5
        }
    }
    scenario("queryWithIdfCorpus") { c ->
        c.search("docs") {
            querySparse(indices = listOf(1, 7), values = listOf(0.5f, 0.25f))
            using = "bm25"
            params { idfCorpus { must { "tenant" eq "acme" } } }
        }
    }
    scenario("queryWithSlice") { c ->
        c.search("docs") {
            query(0.1f, 0.2f)
            filter { must { slice(index = 1, total = 4) } }
        }
    }
    scenario("queryWithMinMax") { c ->
        c.search("docs") {
            prefetch { query(listOf(0.1f, 0.2f)); limit = 100 }
            formula(
                Expression.max(
                    Expression.min(Expression.score, Expression.of(1)),
                    Expression.Acosh(Expression.key("rating")),
                ),
            )
        }
    }
    scenario("queryRescored") { c ->
        c.search("docs") {
            query(0.1f, 0.2f)
            params { rescore(oversampling = 2.0) }
        }
    }
    scenario("searchMatrixPairs") { c ->
        c.searchMatrixPairs("docs") { sample = 10; limit = 3; filter { must { "lang" eq "en" } } }
    }
    scenario("searchMatrixOffsets") { c ->
        c.searchMatrixOffsets("docs") { sample = 10; limit = 3 }
    }
}

/** Aliases, cluster, shard keys, snapshots and quotas. */
private fun MutableList<RequestScenario>.service() {
    scenario("updateAliases") { c ->
        c.updateAliases(timeout = 5) { deleteAlias("docs"); createAlias(collection = "docs-v2", alias = "docs") }
    }
    scenario("recoverSnapshot") { c -> c.recoverSnapshot("docs", location = "file:///s.snapshot") }
    scenario("updateCollectionCluster") { c ->
        c.updateCollectionCluster("docs", ClusterOperation.MoveShard(0, fromPeerId = 1, toPeerId = 2))
    }
    scenario("createShardKey") { c ->
        c.createShardKey(
            "docs",
            ShardKey.of("eu-west"),
            shardsNumber = 2,
            replicationFactor = 1,
            placement = listOf(1L, 2L),
        )
    }
    scenario("deleteShardKey") { c -> c.deleteShardKey("docs", ShardKey.of(7L)) }
    scenario("updateQuotas") { c ->
        c.updateQuotas(
            QuotaConfig(
                enabled = true,
                maxResidentMemoryPercent = 90,
                maxDiskUsagePercent = 85,
                releaseMarginPercent = 5,
            ),
            wait = true,
        )
    }
}
