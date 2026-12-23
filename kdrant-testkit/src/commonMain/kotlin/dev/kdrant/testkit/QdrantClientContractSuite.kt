package dev.kdrant.testkit

import dev.kdrant.IngestCheckpoint
import dev.kdrant.KdrantException
import dev.kdrant.QdrantClient
import dev.kdrant.dsl.ClauseBuilder
import dev.kdrant.dsl.CreateCollectionBuilder
import dev.kdrant.dsl.SearchBuilder
import dev.kdrant.dsl.UpsertBuilder
import dev.kdrant.dsl.filter
import dev.kdrant.dsl.payloadOf
import dev.kdrant.indexGaps
import dev.kdrant.ingest
import dev.kdrant.measureRecall
import dev.kdrant.model.CollectionStatus
import dev.kdrant.model.CompressionRatio
import dev.kdrant.model.DeleteSelector
import dev.kdrant.model.Direction
import dev.kdrant.model.Distance
import dev.kdrant.model.FacetValue
import dev.kdrant.model.GeoPoint
import dev.kdrant.model.HnswConfig
import dev.kdrant.model.IndexingAlgorithm
import dev.kdrant.model.IndexingEffort
import dev.kdrant.model.Memory
import dev.kdrant.model.Modifier
import dev.kdrant.model.MultiVectorComparator
import dev.kdrant.model.NamedVectorConfig
import dev.kdrant.model.OptimizersConfig
import dev.kdrant.model.PayloadIndexParams
import dev.kdrant.model.PayloadSchemaType
import dev.kdrant.model.PointId
import dev.kdrant.model.PointStruct
import dev.kdrant.model.PointVectors
import dev.kdrant.model.QuantizationConfig
import dev.kdrant.model.QueryInterface
import dev.kdrant.model.ReadConsistency
import dev.kdrant.model.RequestOptions
import dev.kdrant.model.RescoringStrategy
import dev.kdrant.model.SearchErrorCode
import dev.kdrant.model.SearchOutcome
import dev.kdrant.model.SnowballLanguage
import dev.kdrant.model.StemmingAlgorithm
import dev.kdrant.model.StrictModeConfig
import dev.kdrant.model.TextScoring
import dev.kdrant.model.Tokenizer
import dev.kdrant.model.TurboQuantBitSize
import dev.kdrant.model.UpdateMode
import dev.kdrant.model.VectorData
import dev.kdrant.model.VectorDatatype
import dev.kdrant.model.VectorsConfig
import dev.kdrant.model.WalConfig
import dev.kdrant.model.WithLookup
import dev.kdrant.model.WithPayload
import dev.kdrant.model.WithVector
import dev.kdrant.model.WriteOrdering
import dev.kdrant.sampleQueries
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * What a Kdrant engine has to do, stated once and run against every engine on every platform.
 *
 * The REST tests that came before this asserted HTTP bodies through Ktor's `MockEngine`, which is the
 * right way to pin a wire format and the wrong way to compare two wire formats: a gRPC engine cannot
 * satisfy an assertion about a JSON body by construction. So this suite never mentions a protocol. It
 * receives a [QdrantClient] that is already connected to a real Qdrant, and asserts on what comes
 * back. Anything an engine has to do differently to pass is a difference the caller would have seen
 * too.
 *
 * Scope is the operations every engine can perform. Qdrant's gRPC API has no telemetry, no metrics, no
 * issues endpoint, no snapshot transfer and no shard-scope snapshots, so those stay in the REST module's
 * own tests rather than being weakened here into something both can pass. The gRPC module asserts
 * separately that each of them fails with a message naming REST.
 *
 * The suite holds no test framework. [QdrantClientContract] wraps it as JUnit on the JVM, where Docker
 * and Testcontainers are; a native test binary runs [cases] against a Qdrant that is already up. Both
 * run the same assertions, which is the whole point — an engine that has only ever been exercised from
 * a JVM has been proven to link, not to work.
 *
 * @property client the connected client under test. Closing it is the caller's business.
 * @property namePrefix prefix for the collections this suite creates, so two suites can share a node.
 */
// One class on purpose. It is the single statement of what an engine has to do, and splitting it by
// topic would mean a reader asking "what is the contract" has four files to open and no guarantee the
// four agree. It grows when the contract grows, which is the intended shape.
@Suppress("LargeClass", "TooManyFunctions")
public class QdrantClientContractSuite(
    private val client: QdrantClient,
    private val namePrefix: String = "contract",
) {

    // Not atomic: the cases run one after another, on the JVM because JUnit does not parallelise a
    // class by default and on native because the runner below is a loop.
    private var created = 0

    /**
     * Every behaviour in the contract, in a stable order, each paired with the name it fails under.
     *
     * The JVM wrapper does not use this — it declares one `@Test` per behaviour so a failure names
     * itself in the report. A Kotlin/Native test binary cannot register tests at runtime, so it walks
     * this list instead.
     */
    public val cases: List<Pair<String, suspend () -> Unit>> = listOf(
        case("a collection can be created, found, described and deleted") { collectionLifecycle() },
        case("a named-vectors collection reports what it was created with") { namedVectorsConfig() },
        case("ensureCollection creates once and then accepts what it finds") { ensureCollectionIsIdempotent() },
        case("updateCollection is accepted and leaves the collection serving") { updateCollectionKeepsItServing() },
        case("points upserted from a list come back by id with payload and vector") { upsertFromList() },
        case("a cosine collection stores the vector normalized") { cosineNormalizesOnWrite() },
        case("a uuid id and a numeric id are two different points") { uuidAndNumericIdsAreDistinct() },
        case("points upserted from a flow are all stored") { upsertFromFlow() },
        case("count honours a filter, and an unmatched filter counts zero") { countHonoursAFilter() },
        case("points can be deleted by id and by filter") { deleteByIdAndByFilter() },
        case("search returns the nearest point first, with the payload asked for") { searchRanksNearestFirst() },
        case("a search filter narrows the candidates, not the page") { searchFilterNarrowsCandidates() },
        case("withPayload selects fields, withVector decides on vectors") { withPayloadAndWithVector() },
        case("searchBatch answers each query in the order they were given") { searchBatchKeepsOrder() },
        case("searchGroups groups the hits by a payload field") { searchGroupsByPayloadField() },
        case("a sparse vector round-trips and answers a sparse query") { sparseVectors() },
        case("an IDF sparse collection scores by rarity, not by the value sent") { sparseIdfIsAppliedByTheServer() },
        case("hybrid search fuses a dense and a sparse ranking") { hybridSearchFusesBothRankings() },
        case("a multi-vector collection stores and scores late interaction") { multiVectors() },
        case("a query naming a vector the collection lacks is refused") { unknownVectorNameIsRefused() },
        case("scroll emits every point exactly once across pages") { scrollEmitsEachPointOnce() },
        case("a filtered scroll returns only the matching points") { filteredScroll() },
        case("an ordered scroll comes back in the order it asked for") { orderedScroll() },
        case("setPayload merges, overwritePayload replaces, the rest remove") { payloadMutations() },
        case("named vectors can be updated and deleted one at a time") { namedVectorMutations() },
        case("a payload index can be created and dropped") { payloadIndexLifecycle() },
        case("a payload index takes the parameters its type accepts") { payloadIndexParameters() },
        case("batchUpdate applies its operations in order") { batchUpdateIsOrdered() },
        case("an ingest killed partway resumes from its token") { ingestResumesFromItsToken() },
        case("the filter clauses combine the way Qdrant combines them") { filterClausesCombine() },
        case("every matcher the DSL offers reaches the server") { everyMatcherReachesTheServer() },
        case("an alias can be created, listed, renamed and dropped") { aliasLifecycle() },
        case("facet counts the distinct values of a payload field") { facetCountsDistinctValues() },
        case("the distance matrix comes back in both of its forms") { distanceMatrixBothForms() },
        case("a running node reports itself healthy, ready and alive") { healthProbes() },
        case("cluster info describes the collection's shards") { clusterInfoDescribesShards() },
        case("a collection snapshot can be created, listed and deleted") { collectionSnapshotLifecycle() },
        case("a whole-storage snapshot can be created, listed and deleted") { storageSnapshotLifecycle() },
        case("an operation on a missing collection reports it as such") { missingCollectionIsReported() },
        case("a prefix filter is correct with and without the index that serves it") { prefixMatching() },
        case("relevance feedback reranks the query it was given") { relevanceFeedbackReranks() },
        case("four sliced scrolls read every point exactly once, repeatably") { slicedScrollPartitions() },
        case("4-bit storage and a memory tier per component round-trip") { memoryTiersRoundTrip() },
        case("a collection's replication and payload placement can change after it exists") {
            collectionParamsChangeAfterCreation()
        },
        case("a stemmed text index matches a word by its stem") { stemmedTextIndex() },
        case("the quantization families a collection can be created with are accepted") {
            quantizationFamiliesAreAccepted()
        },
        case("a field scored by BM25 ranks the text that says most about the words asked for") {
            bm25RanksAPayloadField()
        },
        case("8-bit and 16-bit turbo storage are kept, and answer") { turboStorageRoundTrips() },
        case("a nested index matches one element of an array, not two halves of two") {
            nestedIndexMatchesWithinAnElement()
        },
        case("the code tokenizer finds a word inside an identifier") { codeTokenizerSplitsIdentifiers() },
        case("a substring filter is correct with and without an index") { substringMatching() },
        case("a collection says when it was created and where its id tracker lives") { createdAtAndIdTracker() },
        case("indexing algorithm, indexing effort and rescoring strategy are kept and can change") {
            indexingChoicesRoundTrip()
        },
        case("a sparse query cut to its heaviest dimensions ignores the others") { maxSparseDimsKeepsTheHeaviest() },
        case("a fused hit carries the score each prefetch gave it") { prefetchScoresComeBack() },
        case("a weighted fusion by score follows its weights") { weightedFusionByScore() },
        case("one failed search of a batch leaves the others their results") { oneFailedSearchLeavesTheOthers() },
        case("a collection that requires a tenant filter refuses a search without one") { tenantFilterIsRequired() },
        case("a conditional upsert leaves a point its condition does not hold for as it was") { conditionalUpsert() },
        case("a conditional vector update leaves the other points as they were") { conditionalVectorUpdate() },
        case("a read and a write take the consistency, ordering and time they are given") {
            requestOptionsAreAccepted()
        },
        case("every setting a collection is created with can be read back") { everySettingReadsBack() },
        case("a named vector can be added to a collection that exists, and removed") { namedVectorsComeAndGo() },
        case("an ACORN search still answers only with what the filter allows") { acornKeepsTheFilter() },
        case("a payload can be merged under a key, and one key replaced") { payloadUnderAKey() },
        case("retrieve and search return only the named vectors asked for") { onlyTheVectorsAskedFor() },
        case("groups come with the point of another collection they belong to") { groupsWithLookup() },
        case("a deletion can be limited to one vector of the points a filter selects") { deleteVectorsByFilter() },
        case("a server says which version it runs") { serverVersionIsReported() },
        case("the conditions named as unindexed are the ones strict mode refuses") { indexGapsAgreeWithStrictMode() },
        case("a prefix is served by an index built for prefixes, and a substring by none") {
            indexGapsOfPartialMatches()
        },
        case("recall is measured against the exact search") { recallAgainstExact() },
        case("a condition finds the same points whatever shape the payload has") { conditionsOnEveryShape() },
        case("an ordered scroll and a facet are refused without an index that serves them") { someReadsNeedAnIndex() },
        case("a point that is not there is not reported as a missing collection") { missingPointIsReportedAsSuch() },
        case("a payload is read and changed by the path of a key") { payloadPaths() },
        case("each distance reports its own score, and a threshold keeps what is better") { scoresOfEachDistance() },
        case("a fusion scores by place or by score, as its formula says") { fusionScores() },
        case("a point with a list under the group key is in every group it names") { groupsOfAList() },
        case("a write that is refused leaves nothing of itself behind") { refusedWritesLeaveNothing() },
        case("a uuid is one id however it is written") { uuidSpellings() },
    )

    private fun case(name: String, run: suspend () -> Unit): Pair<String, suspend () -> Unit> = name to run

    // --- Collections -------------------------------------------------------------------------

    public suspend fun collectionLifecycle() {
        val name = nextName()
        assertFalse(client.collectionExists(name), "the collection existed before it was created")

        client.createCollection(name) {
            vector { size = 4; distance = Distance.COSINE }
            onDiskPayload = true
        }

        assertTrue(client.collectionExists(name))
        assertEquals(CollectionStatus.GREEN, client.getCollection(name).status)
        assertTrue(client.listCollections().any { it.name == name }, "the collection is missing from the list")

        client.deleteCollection(name)
        assertFalse(client.collectionExists(name))
    }

    public suspend fun namedVectorsConfig() {
        withCollection(
            create = {
                namedVector("text") { size = 8; distance = Distance.COSINE }
                namedVector("image") { size = 16; distance = Distance.DOT }
            },
        ) { name ->
            val vectors = (client.getCollection(name).config?.params?.vectors as VectorsConfig.Named).vectors

            assertEquals(setOf("text", "image"), vectors.keys)
            assertEquals(8L, vectors.getValue("text").size)
            assertEquals(Distance.COSINE, vectors.getValue("text").distance)
            assertEquals(16L, vectors.getValue("image").size)
            assertEquals(Distance.DOT, vectors.getValue("image").distance)
        }
    }

    public suspend fun ensureCollectionIsIdempotent() {
        val name = nextName()
        try {
            assertTrue(client.ensureCollection(name) { vector { size = 4; distance = Distance.COSINE } })
            assertFalse(client.ensureCollection(name) { vector { size = 4; distance = Distance.COSINE } })
        } finally {
            drop(name)
        }
    }

    public suspend fun updateCollectionKeepsItServing() {
        withCollection { name ->
            client.updateCollection(name) { optimizers = OptimizersConfig(indexingThreshold = 30_000) }

            assertEquals(CollectionStatus.GREEN, client.getCollection(name).status)
        }
    }

    // --- Points ------------------------------------------------------------------------------

    public suspend fun upsertFromList() {
        // Dot rather than cosine: a cosine collection stores the unit vector, which is Qdrant's
        // behaviour and not the client's, and would make this assert normalization instead of a round
        // trip. `cosineNormalizesOnWrite` pins that separately.
        withCollection(create = { vector { size = 4; distance = Distance.DOT } }) { name ->
            client.upsert(name, wait = true) {
                point(1) {
                    vector(0.1f, 0.2f, 0.3f, 0.4f)
                    payload("lang" to "it", "year" to 2024, "public" to true)
                }
                point(UUID) { vector(0.4f, 0.3f, 0.2f, 0.1f) }
            }

            val records = client.retrieve(name, listOf(PointId.num(1)), WithPayload.All, withVector = true)

            val record = records.single()
            assertEquals(PointId.num(1), record.id)
            assertEquals("it", record.payload?.get("lang")?.toString()?.trim('"'))
            assertEquals(listOf(0.1f, 0.2f, 0.3f, 0.4f), denseOf(record.vector))
            assertEquals(2L, client.count(name))
        }
    }

    public suspend fun cosineNormalizesOnWrite() {
        // Qdrant normalizes on write for cosine, because the distance only depends on direction. It is
        // the server's behaviour rather than the client's, and it is the reason a vector read back from
        // a cosine collection does not equal the one that went in.
        withCollection { name ->
            client.upsert(name, wait = true) { point(1) { vector(0.0f, 0.0f, 0.0f, 2.0f) } }

            val stored = client.retrieve(name, listOf(PointId.num(1)), withVector = true).single().vector

            assertEquals(listOf(0.0f, 0.0f, 0.0f, 1.0f), denseOf(stored))
        }
    }

    public suspend fun uuidAndNumericIdsAreDistinct() {
        withCollection { name ->
            client.upsert(name, wait = true) {
                point(1) { vector(0.1f, 0.2f, 0.3f, 0.4f) }
                point(UUID) { vector(0.1f, 0.2f, 0.3f, 0.4f) }
            }

            val ids = client.retrieve(name, listOf(PointId.num(1), PointId.uuid(UUID))).map { it.id }.toSet()

            assertEquals(setOf(PointId.num(1), PointId.uuid(UUID)), ids)
        }
    }

    public suspend fun upsertFromFlow() {
        withCollection { name ->
            val points = (1L..25L).map { id ->
                PointStruct(
                    id = PointId.num(id),
                    vector = VectorData.Dense(listOf(0.1f, 0.2f, 0.3f, id / 100f)),
                    payload = payloadOf("n" to id),
                )
            }

            client.upsert(name, points.asFlow(), wait = true)

            assertEquals(25L, client.count(name))
        }
    }

    public suspend fun countHonoursAFilter() {
        withCollection { name ->
            seed(name)

            assertEquals(3L, client.count(name))
            assertEquals(2L, client.count(name) { must { "lang" eq "it" } })
            assertEquals(0L, client.count(name) { must { "lang" eq "de" } })
        }
    }

    public suspend fun deleteByIdAndByFilter() {
        withCollection { name ->
            seed(name)

            client.delete(name, listOf(PointId.num(1)), wait = true)
            assertEquals(2L, client.count(name))

            client.delete(name, wait = true) { must { "lang" eq "it" } }
            assertEquals(1L, client.count(name))
        }
    }

    // --- Search ------------------------------------------------------------------------------

    public suspend fun searchRanksNearestFirst() {
        withCollection { name ->
            seed(name)

            val hits = client.search(name) {
                query(0.9f, 0.1f, 0.0f, 0.0f)
                limit = 3
                withPayload = WithPayload.All
            }

            assertEquals(3, hits.size)
            assertEquals(PointId.num(1), hits.first().id, "the point aligned with the query should rank first")
            assertNotNull(hits.first().payload)
            assertTrue(hits[0].score >= hits[1].score, "hits should come back ordered by score")
        }
    }

    public suspend fun searchFilterNarrowsCandidates() {
        withCollection { name ->
            seed(name)

            val hits = client.search(name) {
                query(0.9f, 0.1f, 0.0f, 0.0f)
                limit = 10
                withPayload = WithPayload.All
                filter { must { "lang" eq "en" } }
            }

            assertEquals(1, hits.size)
            assertEquals(PointId.num(3), hits.single().id)
        }
    }

    public suspend fun withPayloadAndWithVector() {
        withCollection { name ->
            seed(name)

            val included = client.search(name) {
                query(0.9f, 0.1f, 0.0f, 0.0f)
                limit = 1
                withPayload = WithPayload.include("lang")
                withVector = true
            }.single()
            val bare = client.search(name) {
                query(0.9f, 0.1f, 0.0f, 0.0f)
                limit = 1
            }.single()

            assertEquals(setOf("lang"), included.payload?.keys)
            assertNotNull(included.vector)
            assertNull(bare.payload)
            assertNull(bare.vector)
        }
    }

    public suspend fun searchBatchKeepsOrder() {
        withCollection { name ->
            seed(name)

            val results = client.searchBatch(name) {
                search { query(0.9f, 0.1f, 0.0f, 0.0f); limit = 1 }
                search { query(0.0f, 0.0f, 0.1f, 0.9f); limit = 1 }
            }

            assertEquals(2, results.size)
            assertEquals(PointId.num(1), results[0].single().id)
            assertEquals(PointId.num(3), results[1].single().id)
        }
    }

    public suspend fun searchGroupsByPayloadField() {
        withCollection { name ->
            seed(name)

            client.createPayloadIndex(name, "lang", PayloadSchemaType.KEYWORD, wait = true)
            val groups = client.searchGroups(name, groupBy = "lang", groupSize = 2, limit = 5) {
                query(0.9f, 0.1f, 0.0f, 0.0f)
            }

            assertEquals(2, groups.size, "two languages were seeded, so there should be two groups")
            assertTrue(groups.all { it.hits.isNotEmpty() })
        }
    }

    // --- Sparse, multi-vector and hybrid ------------------------------------------------------

    /**
     * Sparse vectors were in the public API for four releases with nothing but body assertions behind
     * them. A body assertion cannot see that Qdrant returns a sparse vector with its indices sorted,
     * which is not the order they were sent in and is what a caller comparing the two would trip over.
     */
    public suspend fun sparseVectors() {
        withCollection(create = { sparseVector("terms") }) { name ->
            client.upsert(name, wait = true) {
                point(1) {
                    vector(VectorData.Named(mapOf("terms" to VectorData.Sparse(listOf(7, 2), listOf(0.9f, 0.4f)))))
                }
                point(2) { vector(VectorData.Named(mapOf("terms" to VectorData.Sparse(listOf(3), listOf(0.8f))))) }
            }

            val stored = client.retrieve(name, listOf(PointId.num(1)), withVector = true).single().vector
            val sparse = (stored as VectorData.Named).vectors.getValue("terms") as VectorData.Sparse
            assertEquals(setOf(2, 7), sparse.indices.toSet())
            assertEquals(2, sparse.values.size)

            val hits = client.search(name) {
                querySparse(indices = listOf(7), values = listOf(1.0f))
                using = "terms"
                limit = 5
            }

            assertEquals(listOf(PointId.num(1)), hits.map { it.id }, "only the point sharing index 7 matches")
        }
    }

    /**
     * With `Modifier.IDF` the server rescales a sparse value by how rare its index is across the
     * collection, so the score is not the dot product of what was sent. A serialization test predicts
     * the request; only a server can produce this.
     */
    public suspend fun sparseIdfIsAppliedByTheServer() {
        withCollection(create = { sparseVector("terms") { modifier = Modifier.IDF } }) { name ->
            // Index 1 is in every point and index 9 in one, so index 9 is the rare, informative term.
            client.upsert(name, wait = true) {
                point(1) {
                    vector(VectorData.Named(mapOf("terms" to VectorData.Sparse(listOf(1, 9), listOf(1.0f, 1.0f)))))
                }
                point(2) { vector(VectorData.Named(mapOf("terms" to VectorData.Sparse(listOf(1), listOf(1.0f))))) }
                point(3) { vector(VectorData.Named(mapOf("terms" to VectorData.Sparse(listOf(1), listOf(1.0f))))) }
            }

            val hits = client.search(name) {
                querySparse(indices = listOf(1, 9), values = listOf(1.0f, 1.0f))
                using = "terms"
                limit = 3
            }

            assertEquals(PointId.num(1), hits.first().id, "the point carrying the rare term ranks first")
            assertTrue(
                hits.first().score > hits.last().score,
                "IDF should separate the scores; got ${hits.map { it.score }}",
            )
        }
    }

    /**
     * Reciprocal-rank fusion over a dense prefetch and a sparse one: the single most common thing built
     * on Qdrant, and the one path this client advertised with no end-to-end coverage at all.
     */
    public suspend fun hybridSearchFusesBothRankings() {
        withCollection(
            create = {
                namedVector("dense") { size = 4; distance = Distance.DOT }
                sparseVector("terms")
            },
        ) { name ->
            // Point 1 wins on dense and loses on sparse; point 2 the other way round. Neither ranking
            // alone puts them in the fused order, which is what makes the fusion visible.
            client.upsert(name, wait = true) {
                point(1) {
                    vector(
                        VectorData.Named(
                            mapOf(
                                "dense" to VectorData.Dense(listOf(1.0f, 0.0f, 0.0f, 0.0f)),
                                "terms" to VectorData.Sparse(listOf(5), listOf(0.1f)),
                            ),
                        ),
                    )
                }
                point(2) {
                    vector(
                        VectorData.Named(
                            mapOf(
                                "dense" to VectorData.Dense(listOf(0.0f, 1.0f, 0.0f, 0.0f)),
                                "terms" to VectorData.Sparse(listOf(5), listOf(0.9f)),
                            ),
                        ),
                    )
                }
                point(3) {
                    vector(VectorData.Named(mapOf("dense" to VectorData.Dense(listOf(0.0f, 0.0f, 1.0f, 0.0f)))))
                }
            }

            val fused = client.search(name) {
                prefetch { query(listOf(1.0f, 0.0f, 0.0f, 0.0f)); using = "dense"; limit = 10 }
                prefetch { querySparse(listOf(5), listOf(1.0f)); using = "terms"; limit = 10 }
                rrf()
                limit = 10
            }

            val ids = fused.map { it.id }
            assertEquals(setOf(PointId.num(1), PointId.num(2)), ids.take(2).toSet())
            assertTrue(PointId.num(3) in ids, "the dense-only point should still be fused in, ranked last")
            assertEquals(PointId.num(3), ids.last())

            // dbsf is the other fusion the DSL offers, and it has never met a server either.
            val dbsf = client.search(name) {
                prefetch { query(listOf(1.0f, 0.0f, 0.0f, 0.0f)); using = "dense"; limit = 10 }
                prefetch { querySparse(listOf(5), listOf(1.0f)); using = "terms"; limit = 10 }
                dbsf()
                limit = 10
            }
            assertTrue(dbsf.isNotEmpty(), "distribution-based fusion returned nothing")
        }
    }

    /**
     * A multi-vector collection carries a comparator and refuses points whose inner vectors disagree on
     * length. Both are server behaviours a request-shape test cannot reach.
     */
    public suspend fun multiVectors() {
        withCollection(
            create = {
                namedVector("colbert") {
                    size = 2
                    distance = Distance.DOT
                    multivector = MultiVectorComparator.MAX_SIM
                }
            },
        ) { name ->
            client.upsert(name, wait = true) {
                point(1) {
                    vector(
                        VectorData.Named(
                            mapOf("colbert" to VectorData.MultiDense(listOf(listOf(1.0f, 0.0f), listOf(0.9f, 0.1f)))),
                        ),
                    )
                }
                point(2) {
                    vector(
                        VectorData.Named(
                            mapOf("colbert" to VectorData.MultiDense(listOf(listOf(0.0f, 1.0f)))),
                        ),
                    )
                }
            }

            val hits = client.search(name) {
                queryMulti(listOf(listOf(1.0f, 0.0f)))
                using = "colbert"
                limit = 2
            }

            assertEquals(PointId.num(1), hits.first().id)

            val stored = client.retrieve(name, listOf(PointId.num(1)), withVector = true).single().vector
            val multi = (stored as VectorData.Named).vectors.getValue("colbert")
            assertTrue(multi is VectorData.MultiDense, "a multi-vector came back as ${multi::class.simpleName}")
            assertEquals(2, multi.vectors.size)

            // The inner vectors have to agree on length. The server is what enforces that.
            val ragged = runCatching {
                client.upsert(name, wait = true) {
                    point(3) {
                        vector(
                            VectorData.Named(
                                mapOf(
                                    "colbert" to VectorData.MultiDense(
                                        listOf(listOf(1.0f, 0.0f), listOf(1.0f, 0.0f, 0.0f)),
                                    ),
                                ),
                            ),
                        )
                    }
                }
            }.exceptionOrNull()
            assertTrue(
                ragged is KdrantException,
                "a ragged multi-vector should be refused, got ${ragged?.let { it::class.simpleName }}",
            )
        }
    }

    /** A query naming a vector the collection does not have fails, rather than silently searching another. */
    public suspend fun unknownVectorNameIsRefused() {
        withCollection(create = { namedVector("dense") { size = 4; distance = Distance.DOT } }) { name ->
            val error = runCatching {
                client.search(name) {
                    querySparse(indices = listOf(1), values = listOf(1.0f))
                    using = "no-such-vector"
                    limit = 1
                }
            }.exceptionOrNull()

            assertTrue(
                error is KdrantException,
                "expected a KdrantException, got ${error?.let { it::class.simpleName }}",
            )
        }
    }

    // --- Scroll ------------------------------------------------------------------------------

    public suspend fun scrollEmitsEachPointOnce() {
        withCollection { name ->
            client.upsert(name, wait = true) {
                for (id in 1L..30L) point(id) { vector(0.1f, 0.2f, 0.3f, id / 100f) }
            }

            val ids = client.scroll(name, pageSize = 7).map { it.id }.toList()

            assertEquals(30, ids.size)
            assertEquals(30, ids.toSet().size, "a point was emitted twice")
        }
    }

    public suspend fun filteredScroll() {
        withCollection { name ->
            seed(name)

            val ids = client.scroll(name, pageSize = 2) { filter { must { "lang" eq "it" } } }.map { it.id }.toList()

            assertEquals(listOf(PointId.num(1), PointId.num(2)), ids.sortedBy { (it as PointId.Num).value })
        }
    }

    public suspend fun orderedScroll() {
        withCollection { name ->
            client.createPayloadIndex(name, "n", PayloadSchemaType.INTEGER, wait = true)
            client.upsert(name, wait = true) {
                for (id in 1L..10L) point(id) { vector(0.1f, 0.2f, 0.3f, 0.4f); payload("n" to id) }
            }

            val order = client.scroll(name, pageSize = 3) { orderBy("n", Direction.DESC) }
                .map { it.payload?.get("n").toString().toLong() }
                .toList()

            assertEquals((10L downTo 1L).toList(), order)
        }
    }

    // --- Payload and vectors -----------------------------------------------------------------

    public suspend fun payloadMutations() {
        withCollection { name ->
            seed(name)

            val one = DeleteSelector.Ids(listOf(PointId.num(1)))

            client.setPayload(name, payloadOf("reviewed" to true), one, wait = true)
            assertEquals(setOf("lang", "year", "reviewed"), payloadKeys(name, 1))

            client.overwritePayload(name, payloadOf("lang" to "it"), one, wait = true)
            assertEquals(setOf("lang"), payloadKeys(name, 1))

            client.setPayload(name, payloadOf("reviewed" to true), one, wait = true)
            client.deletePayload(name, listOf("reviewed"), one, wait = true)
            assertEquals(setOf("lang"), payloadKeys(name, 1))

            client.clearPayload(name, one, wait = true)
            assertTrue(payloadKeys(name, 1).isEmpty())
        }
    }

    public suspend fun namedVectorMutations() {
        withCollection(
            create = {
                namedVector("text") { size = 2; distance = Distance.DOT }
                namedVector("image") { size = 2; distance = Distance.DOT }
            },
        ) { name ->
            client.upsert(name, wait = true) {
                point(1) { vector("text" to listOf(0.1f, 0.2f), "image" to listOf(0.3f, 0.4f)) }
            }

            client.updateVectors(
                name,
                listOf(
                    PointVectors(
                        PointId.num(1),
                        VectorData.Named(
                            mapOf(
                                "text" to VectorData.Dense(listOf(0.9f, 0.1f)),
                            ),
                        ),
                    ),
                ),
                wait = true,
            )
            val updated = client.retrieve(name, listOf(PointId.num(1)), withVector = true).single()
            assertEquals(
                listOf(0.9f, 0.1f),
                ((updated.vector as VectorData.Named).vectors.getValue("text") as VectorData.Dense).values,
            )

            client.deleteVectors(name, listOf("image"), DeleteSelector.Ids(listOf(PointId.num(1))), wait = true)
            val trimmed = client.retrieve(name, listOf(PointId.num(1)), withVector = true).single()
            assertEquals(setOf("text"), (trimmed.vector as VectorData.Named).vectors.keys)
        }
    }

    public suspend fun payloadIndexLifecycle() {
        withCollection { name ->
            seed(name)

            client.createPayloadIndex(name, "lang", PayloadSchemaType.KEYWORD, wait = true)
            assertTrue(client.getCollection(name).payloadSchema.containsKey("lang"))

            client.deletePayloadIndex(name, "lang", wait = true)
            assertFalse(client.getCollection(name).payloadSchema.containsKey("lang"))
        }
    }

    public suspend fun payloadIndexParameters() {
        withCollection { name ->
            seed(name)

            // Every parameter the builder can send, across the four types that take different ones.
            // The assertion is that the server accepted them and built the index it was asked for:
            // `on_disk` and `is_tenant` change the layout rather than the answers, so a behavioural
            // assertion about them would be an assertion about Qdrant's storage internals.
            client.createPayloadIndex(name, "lang", wait = true) { keyword { isTenant = true; onDisk = true } }
            client.createPayloadIndex(name, "year", wait = true) {
                integer { lookup = true; range = true; isPrincipal = false; onDisk = true }
            }

            val schema = client.getCollection(name).payloadSchema
            assertEquals("keyword", schema["lang"]?.dataType)
            assertEquals("integer", schema["year"]?.dataType)

            // The index still answers the filters it was built for.
            assertEquals(2L, client.count(name) { must { "lang" eq "it" } })
            assertEquals(2L, client.count(name) { must { "year" gte 2023 } })
        }
    }

    public suspend fun batchUpdateIsOrdered() {
        withCollection { name ->
            client.batchUpdate(name, wait = true) {
                upsert {
                    point(1) { vector(0.1f, 0.2f, 0.3f, 0.4f); payload("stale" to true) }
                    point(2) { vector(0.2f, 0.1f, 0.4f, 0.3f); payload("stale" to false) }
                }
                setPayload(payloadOf("reviewed" to true), byId(2L))
                delete(byFilter { must { "stale" eq true } })
            }

            // The delete sees the upsert that preceded it, and the point it removed is the one the
            // filter matched at that moment rather than before the batch started.
            assertEquals(1L, client.count(name))
            assertEquals(setOf("stale", "reviewed"), payloadKeys(name, 2))
        }
    }

    // --- Ingest ------------------------------------------------------------------------------

    /**
     * The measurement that decides whether the ingest worked is not throughput. It is what the process
     * does when it is killed at an arbitrary point and started again, which before this was start over.
     *
     * The source is generated rather than materialized, which is the shape a source larger than memory
     * has: nothing here holds more than a batch at a time, and the same call would run against a
     * hundred-million-point file unchanged.
     */
    public suspend fun ingestResumesFromItsToken() {
        withCollection { name ->
            val total = 500L
            var token: IngestCheckpoint? = null

            // The first run dies partway, the way a process does: mid-stream and without warning.
            val crashed = runCatching {
                client.ingest(
                    name,
                    generatedPoints(total, failAfter = 220),
                    batchSize = 50,
                    concurrency = 2,
                    onCheckpoint = { token = it },
                )
            }.exceptionOrNull()

            assertNotNull(crashed, "the source was supposed to fail partway")
            val checkpoint = assertNotNull(token, "no checkpoint was ever handed out")
            assertTrue(checkpoint.acknowledgedPoints > 0, "nothing was acknowledged before the crash")
            assertTrue(checkpoint.acknowledgedPoints < total, "the crash happened after everything was written")

            // The token is a lower bound on what the collection holds, never an upper one. A batch that
            // was in flight when the run died may already have been applied, and an acknowledgement
            // that never came back cannot move a checkpoint. Resuming therefore re-sends a few points
            // that are already there, which upsert makes free; the opposite would skip points and lose
            // them without a trace.
            val stored = client.count(name)
            assertTrue(
                stored >= checkpoint.acknowledgedPoints,
                "the token claimed ${checkpoint.acknowledgedPoints} points and the collection holds " +
                    "$stored: a token that over-claims skips points on resume",
            )
            assertTrue(stored < total, "the run was supposed to die before writing everything")

            var produced = 0L
            val report = client.ingest(
                name,
                generatedPoints(total, onEmit = { produced++ }),
                batchSize = 50,
                concurrency = 2,
                resumeFrom = checkpoint,
            )

            assertEquals(total, client.count(name), "the resumed run should have completed the collection")
            assertEquals(total, report.checkpoint.acknowledgedPoints, "the token has to be absolute, not per run")

            // Batches, not emissions, is what "without re-sending" means. Resuming skips the acknowledged
            // points on the way out, so the resumed run makes fewer requests than a full one would: 500
            // points in batches of 50 is ten requests from cold, and fewer from a token.
            val batchesFromCold = (total / 50).toInt()
            assertTrue(
                report.batches < batchesFromCold,
                "a resumed run sent ${report.batches} batches, the same as starting over ($batchesFromCold)",
            )

            // And the source is still asked for all of them, which is the part that surprises people:
            // `resumeFrom` drops the acknowledged points as they arrive rather than telling the source
            // to skip them. Nothing goes over the network twice; the source is still read twice.
            assertEquals(total, produced, "the source is replayed in full and the prefix is dropped on the way out")
        }
    }

    /**
     * A lazily generated source. [failAfter] makes it stop like a process being killed; [onEmit] counts
     * what actually left the source, which is how the resumed run is shown not to re-send.
     */
    private fun generatedPoints(
        count: Long,
        failAfter: Long? = null,
        onEmit: (Long) -> Unit = {},
    ): Flow<PointStruct> = flow {
        for (id in 1L..count) {
            if (failAfter != null && id > failAfter) error("the source died at point $id")
            onEmit(id)
            emit(
                PointStruct(
                    id = PointId.num(id),
                    vector = VectorData.Dense(listOf(0.1f, 0.2f, 0.3f, id / count.toFloat())),
                ),
            )
        }
    }

    // --- Filters against a real server -------------------------------------------------------

    public suspend fun filterClausesCombine() {
        withCollection { name ->
            seed(name)

            assertEquals(2L, client.count(name) { must { "lang" eq "it"; "year" gte 2023 } })
            assertEquals(3L, client.count(name) { should { "lang" eq "it"; "lang" eq "en" } })
            assertEquals(1L, client.count(name) { mustNot { "lang" eq "it" } })
            assertEquals(3L, client.count(name) { minShould(1) { "lang" eq "it"; "year" gte 2020 } })
        }
    }

    public suspend fun everyMatcherReachesTheServer() {
        withCollection { name ->
            client.upsert(name, wait = true) {
                point(1) {
                    vector(0.1f, 0.2f, 0.3f, 0.4f)
                    payload(
                        "lang" to "it",
                        "year" to 2024,
                        "score" to 4.5,
                        "title" to "a vector database for Kotlin",
                        "tags" to listOf("kotlin", "qdrant"),
                        "at" to "2024-06-01T00:00:00Z",
                    )
                }
            }
            // The text matchers need a full-text index; the others read the payload directly.
            // Phrase matching is not free — it stores token positions — so Qdrant only honours
            // matchPhrase against an index that asked for it.
            client.createPayloadIndex(name, "title", wait = true) {
                text { tokenizer = Tokenizer.WORD; phraseMatching = true }
            }
            client.createPayloadIndex(name, "at", PayloadSchemaType.DATETIME, wait = true)

            assertEquals(1L, client.count(name) { must { "lang" eq "it" } })
            assertEquals(1L, client.count(name) { must { matchAny("lang", "it", "en") } })
            assertEquals(1L, client.count(name) { must { matchExcept("lang", "de") } })
            assertEquals(1L, client.count(name) { must { matchText("title", "vector Kotlin") } })
            assertEquals(1L, client.count(name) { must { matchTextAny("title", "vector rust") } })
            assertEquals(1L, client.count(name) { must { matchPhrase("title", "vector database") } })
            // The phrase is what separates this from matchText: both words are present, and in the
            // other order, so a phrase match has to miss where a token match would hit.
            assertEquals(0L, client.count(name) { must { matchPhrase("title", "database vector") } })
            assertEquals(1L, client.count(name) { must { "score" between 4.0..5.0 } })
            assertEquals(1L, client.count(name) { must { valuesCount("tags", gte = 2) } })
            assertEquals(1L, client.count(name) { must { hasId(PointId.num(1)) } })
            assertEquals(1L, client.count(name) { must { hasVector("") } })
            assertEquals(1L, client.count(name) { must { isEmpty("missing") } })
            assertEquals(
                1L,
                client.count(name) {
                    must { datetimeRange("at", gte = "2024-01-01T00:00:00Z", lt = "2025-01-01T00:00:00Z") }
                },
            )
            assertEquals(1L, client.count(name) { must { filter { must { "lang" eq "it" } } } })
        }
    }

    // --- Aliases -----------------------------------------------------------------------------

    public suspend fun aliasLifecycle() {
        withCollection { name ->
            val alias = "$name-alias"
            val renamed = "$name-current"

            client.updateAliases { createAlias(collection = name, alias = alias) }
            assertTrue(client.listAliases().any { it.aliasName == alias })
            assertEquals(listOf(alias), client.listCollectionAliases(name).map { it.aliasName })

            client.updateAliases { renameAlias(from = alias, to = renamed) }
            assertEquals(listOf(renamed), client.listCollectionAliases(name).map { it.aliasName })

            client.updateAliases { deleteAlias(renamed) }
            assertTrue(client.listCollectionAliases(name).isEmpty())
        }
    }

    // --- Analytics ---------------------------------------------------------------------------

    public suspend fun facetCountsDistinctValues() {
        withCollection { name ->
            seed(name)

            client.createPayloadIndex(name, "lang", PayloadSchemaType.KEYWORD, wait = true)
            val hits = client.facet(name, key = "lang", exact = true).associate { it.value to it.count }

            assertEquals(2L, hits[FacetValue.StringValue("it")])
            assertEquals(1L, hits[FacetValue.StringValue("en")])
        }
    }

    public suspend fun distanceMatrixBothForms() {
        withCollection { name ->
            seed(name)

            val pairs = client.searchMatrixPairs(name) { sample = 10; limit = 2 }
            val offsets = client.searchMatrixOffsets(name) { sample = 10; limit = 2 }

            assertTrue(pairs.pairs.isNotEmpty(), "the pairs form returned no edges")
            assertEquals(offsets.offsetsRow.size, offsets.offsetsCol.size)
            assertEquals(offsets.offsetsRow.size, offsets.scores.size)
            assertTrue(offsets.ids.isNotEmpty())
        }
    }

    // --- Service -----------------------------------------------------------------------------

    public suspend fun healthProbes() {
        assertTrue(client.healthz(), "healthz")
        assertTrue(client.readyz(), "readyz")
        assertTrue(client.livez(), "livez")
    }

    public suspend fun clusterInfoDescribesShards() {
        withCollection { name ->
            val info = client.collectionClusterInfo(name)

            assertTrue(info.localShards.isNotEmpty() || info.remoteShards.isNotEmpty(), "no shard reported")
        }
    }

    // --- Snapshots ---------------------------------------------------------------------------

    public suspend fun collectionSnapshotLifecycle() {
        withCollection { name ->
            seed(name)

            val snapshot = client.createSnapshot(name)
            assertTrue(client.listSnapshots(name).any { it.name == snapshot.name })

            client.deleteSnapshot(name, snapshot.name)
            assertTrue(client.listSnapshots(name).none { it.name == snapshot.name })
        }
    }

    public suspend fun storageSnapshotLifecycle() {
        withCollection { name ->
            seed(name)

            val snapshot = client.createStorageSnapshot()
            assertTrue(client.listStorageSnapshots().any { it.name == snapshot.name })

            client.deleteStorageSnapshot(snapshot.name)
            assertTrue(client.listStorageSnapshots().none { it.name == snapshot.name })
        }
    }

    // --- Server-side inference -----------------------------------------------------------------

    /**
     * A document upserted and a document queried, with the embedding done by the server.
     *
     * Deliberately not in [cases]. Inference needs a provider configured on the Qdrant under test, and a
     * plain container has none, so this runs where one exists and is skipped where it does not. The
     * request shape is held everywhere else: the REST engine's contract test validates both bodies
     * against Qdrant's own OpenAPI document on every build.
     *
     * @param model a model the server's provider offers.
     * @param size the dimensionality that model produces, which the collection has to be created with.
     */
    public suspend fun inferenceRoundTrip(model: String, size: Long) {
        withCollection(create = { vector { this.size = size; distance = Distance.COSINE } }) { name ->
            client.upsert(name, wait = true) {
                point(1) { document("Kotlin is a language for the JVM and beyond", model = model) }
                point(2) { document("a recipe for tomato sauce", model = model) }
            }

            val hits = client.search(name) {
                queryDocument("which language runs on the JVM", model = model)
                limit = 1
            }

            assertEquals(PointId.num(1), hits.single().id, "the server embedded both sides and ranked them")
        }
    }

    // --- Failures ----------------------------------------------------------------------------

    public suspend fun missingCollectionIsReported() {
        val missing = "no-such-collection-${++created}"

        assertThrowsCollectionNotFound { client.getCollection(missing) }
        assertThrowsCollectionNotFound { client.count(missing) }
        assertThrowsCollectionNotFound { client.search(missing) { query(0.1f, 0.2f, 0.3f, 0.4f) } }
    }

    // --- Fixtures ----------------------------------------------------------------------------

    private suspend fun assertThrowsCollectionNotFound(block: suspend () -> Unit) {
        val error = runCatching { block() }.exceptionOrNull()
        assertTrue(
            error is KdrantException.CollectionNotFound,
            "expected CollectionNotFound, got ${error?.let { it::class.simpleName + ": " + it.message }}",
        )
    }

    /** Three points, two Italian and one English, spread far enough apart that ranking is unambiguous. */
    private suspend fun seed(name: String): Unit = seed(client, name)

    private suspend fun seed(client: QdrantClient, name: String) {
        client.upsert(name, wait = true) {
            point(1) { vector(1.0f, 0.0f, 0.0f, 0.0f); payload("lang" to "it", "year" to 2024) }
            point(2) { vector(0.0f, 1.0f, 0.0f, 0.0f); payload("lang" to "it", "year" to 2023) }
            point(3) { vector(0.0f, 0.0f, 0.0f, 1.0f); payload("lang" to "en", "year" to 2022) }
        }
    }

    private suspend fun payloadKeys(name: String, id: Long): Set<String> =
        client.retrieve(name, listOf(PointId.num(id)), WithPayload.All).single().payload?.keys.orEmpty()

    private fun denseOf(vector: VectorData?): List<Float>? = (vector as? VectorData.Dense)?.values

    // --- Qdrant 1.19 -------------------------------------------------------------------------

    /**
     * Prefix matching is an accelerator rather than a precondition, which is the opposite of the phrase
     * matching this contract already covers, so both halves are asserted: the same filter returns the
     * same points before the index exists and after it does. A client that sent the option in a shape
     * the server ignores would pass the first assertion and fail nothing, so the index is also read back
     * from the schema.
     */
    public suspend fun prefixMatching() {
        withCollection { name ->
            client.upsert(name, wait = true) {
                point(1) { vector(1.0f, 0.0f, 0.0f, 0.0f); payload("sku" to "AB-100") }
                point(2) { vector(0.0f, 1.0f, 0.0f, 0.0f); payload("sku" to "AB-200") }
                point(3) { vector(0.0f, 0.0f, 1.0f, 0.0f); payload("sku" to "CD-300") }
                point(4) { vector(0.0f, 0.0f, 0.0f, 1.0f); payload("sku" to "ab-400") }
            }

            val scanned = client.scroll(name, pageSize = 10) { filter { must { matchPrefix("sku", "AB-") } } }
                .map { it.id }
                .toList()
                .toSet()
            assertEquals(setOf(PointId.num(1), PointId.num(2)), scanned, "prefix matching before the index")

            client.createPayloadIndex(name, "sku", wait = true) { keyword { prefixMatching = true } }

            assertEquals("keyword", client.getCollection(name).payloadSchema["sku"]?.dataType)
            assertEquals(2L, client.count(name) { must { matchPrefix("sku", "AB-") } }, "served by the index")
            assertEquals(0L, client.count(name) { must { matchPrefix("sku", "ZZ") } })
            assertEquals(
                1L,
                client.count(name) { must { matchPrefix("sku", "ab-") } },
                "prefix matching is case-sensitive, like exact keyword matching",
            )
        }
    }

    /**
     * Relevance feedback does two things, and the second is the one a caller has to know about: the
     * points it was given feedback on do not come back. That is right for the loop it exists in, where
     * the judged results have already been shown, and it is not what "rerank" suggests, so it is
     * asserted here rather than left to be discovered.
     *
     * The other half is that the survivors are ordered differently from the same query without
     * feedback, which is what proves the server used the grades rather than only excluding their
     * subjects.
     */
    public suspend fun relevanceFeedbackReranks() {
        withCollection { name ->
            client.upsert(name, wait = true) {
                point(1) { vector(1.0f, 0.0f, 0.0f, 0.0f) }
                point(2) { vector(0.9f, 0.4f, 0.0f, 0.0f) }
                point(3) { vector(0.0f, 1.0f, 0.0f, 0.0f) }
                point(4) { vector(0.0f, 0.0f, 1.0f, 0.0f) }
            }
            val target = listOf(1.0f, 0.1f, 0.0f, 0.0f)

            val plain = client.search(name) { query(target); limit = 4 }.map { it.id }

            val fedBack = client.search(name) {
                relevanceFeedback {
                    target(target)
                    feedback(QueryInterface.ById(PointId.num(3)), 1.0f)
                    feedback(QueryInterface.ById(PointId.num(1)), -1.0f)
                    naive(a = 1.0f, b = 1.0f, c = 1.0f)
                }
                limit = 4
            }.map { it.id }

            val judged = setOf(PointId.num(1), PointId.num(3))
            assertTrue(
                fedBack.none { it in judged },
                "the points feedback was given on came back anyway: $fedBack",
            )
            assertEquals(
                plain.filterNot { it in judged }.toSet(),
                fedBack.toSet(),
                "feedback should drop what it was given and keep the rest",
            )
            assertTrue(
                plain.filterNot { it in judged } != fedBack,
                "the survivors came back in the order the plain query gave them, so the grades did nothing: $fedBack",
            )
        }
    }

    /**
     * Both halves of what a slice promises. Disjoint and total, so four slices read the collection once
     * between them and a worker per slice is a safe way to split a scan; and deterministic, so an
     * evaluation set built from a slice is the same set the next run reads.
     */
    public suspend fun slicedScrollPartitions() {
        withCollection { name ->
            client.upsert(name, wait = true) {
                for (id in 1L..40L) point(id) { vector(0.1f, 0.2f, 0.3f, id / 100f) }
            }

            suspend fun readSlice(index: Int): List<PointId> =
                client.scroll(name, pageSize = 7) { filter { must { slice(index, total = 4) } } }
                    .map { it.id }
                    .toList()

            val slices = (0 until 4).map { readSlice(it) }

            slices.forEachIndexed { index, ids ->
                assertEquals(ids.size, ids.toSet().size, "slice $index emitted a point twice")
            }
            val union = slices.flatten()
            assertEquals(40, union.size, "the four slices did not cover the collection exactly once: $union")
            assertEquals(40, union.toSet().size, "two slices returned the same point")

            assertEquals(slices[0], readSlice(0), "a second pass over one slice read different points")
        }
    }

    /**
     * The storage decisions Qdrant 1.19 made expressible, read back from the server rather than from the
     * request that set them. Both are placements rather than answers, so a round trip through
     * `getCollection` is the strongest assertion available: what a caller cannot verify is what quietly
     * stops being sent.
     */
    public suspend fun memoryTiersRoundTrip() {
        withCollection(
            create = {
                vector {
                    size = 4
                    distance = Distance.COSINE
                    datatype = VectorDatatype.TURBO4
                    memory = Memory.CACHED
                }
                payloadMemory = Memory.COLD
            },
        ) { name ->
            client.upsert(name, wait = true) {
                point(1) { vector(1.0f, 0.0f, 0.0f, 0.0f); payload("lang" to "it") }
                point(2) { vector(0.0f, 1.0f, 0.0f, 0.0f); payload("lang" to "en") }
            }

            val params = assertNotNull(client.getCollection(name).config?.params, "the collection reported no params")
            val vectors = assertNotNull(params.vectors as? VectorsConfig.Single, "expected a single unnamed vector")

            assertEquals(VectorDatatype.TURBO4, vectors.params.datatype, "4-bit storage was not kept")
            assertEquals(Memory.CACHED, vectors.params.memory, "the vector memory tier was not kept")
            assertEquals(Memory.COLD, params.payload?.memory, "the payload memory tier was not kept")

            // A collection that stores only 4-bit vectors still answers, which is the reason to want it.
            assertEquals(PointId.num(1), client.search(name) { query(0.9f, 0.1f, 0.0f, 0.0f); limit = 1 }.single().id)
        }
    }

    // --- What could be created and not changed, and what could not be asked for at all ------------

    /**
     * The reason `updateCollection` grew `params`. Placement and replication could be chosen at creation
     * and never afterwards, so moving a collection from `cold` to `cached`, which is the whole point of a
     * memory tier, meant recreating it.
     */
    public suspend fun collectionParamsChangeAfterCreation() {
        withCollection(
            create = {
                vector { size = 4; distance = Distance.COSINE }
                payloadMemory = Memory.COLD
            },
        ) { name ->
            val before = assertNotNull(client.getCollection(name).config?.params)
            assertEquals(Memory.COLD, before.payload?.memory)

            client.updateCollection(name) {
                payloadMemory = Memory.CACHED
                writeConsistencyFactor = 1
            }

            val after = assertNotNull(client.getCollection(name).config?.params)
            assertEquals(Memory.CACHED, after.payload?.memory, "the payload tier did not move")
            // Unchanged, because a field left out of the diff is left alone. Asserting it is what catches a
            // client that sends a full params object and silently resets what the caller did not mention.
            assertEquals(before.shardNumber, after.shardNumber)
        }
    }

    /**
     * Stemming is asserted behaviourally because it has to be: `getCollection` reports a payload index's
     * data type and not the parameters it was built with, so the only way to know the stemmer arrived is
     * to search for a word the index would not otherwise match.
     */
    public suspend fun stemmedTextIndex() {
        withCollection { name ->
            client.createPayloadIndex(name, "body", wait = true) {
                text {
                    tokenizer = Tokenizer.WORD
                    lowercase = true
                    stemmer = StemmingAlgorithm.Snowball(SnowballLanguage.ENGLISH)
                }
            }
            client.upsert(name, wait = true) {
                point(1) { vector(1.0f, 0.0f, 0.0f, 0.0f); payload("body" to "the engine is running well") }
                point(2) { vector(0.0f, 1.0f, 0.0f, 0.0f); payload("body" to "a bicycle") }
            }

            // "run" reaches "running" only through the stemmer: a word index would not match it.
            assertEquals(
                1L,
                client.count(name) { must { matchText("body", "run") } },
                "the stemmer did not reach the server, so 'run' did not match 'running'",
            )
            assertEquals(1L, client.count(name) { must { matchText("body", "running") } })
            assertEquals(0L, client.count(name) { must { matchText("body", "aeroplane") } })
        }
    }

    /**
     * Product and TurboQuant, which this client could not ask for at all.
     *
     * Acceptance rather than a round trip, and the distinction is worth stating: `getCollection` exposes a
     * collection's vector and sharding parameters and not its quantization, so there is nothing to read
     * back. What this proves is that the wire shape is one Qdrant accepts and that the collection it built
     * still answers, which is what would break if the shape were wrong.
     */
    public suspend fun quantizationFamiliesAreAccepted() {
        val families = listOf(
            QuantizationConfig.Product(CompressionRatio.X16),
            QuantizationConfig.Turbo(TurboQuantBitSize.BITS_1_5),
            QuantizationConfig.Turbo(),
        )
        families.forEach { family ->
            withCollection(
                create = {
                    vector { size = 4; distance = Distance.COSINE }
                    quantization = family
                },
            ) { name ->
                client.upsert(name, wait = true) {
                    point(1) { vector(1.0f, 0.0f, 0.0f, 0.0f) }
                    point(2) { vector(0.0f, 1.0f, 0.0f, 0.0f) }
                }
                // Rescoring against the originals is the read side of quantization, and a search that asks
                // for it has to come back rather than be refused.
                val hits = client.search(name) {
                    query(0.9f, 0.1f, 0.0f, 0.0f)
                    limit = 1
                    params { rescore(oversampling = 2.0) }
                }
                assertEquals(PointId.num(1), hits.single().id, "$family did not answer a rescored search")
            }
        }
    }

    // --- Qdrant 1.20 and 1.21 ----------------------------------------------------------------

    /**
     * Three texts of the same length, so the only thing that can order them is how often the rare word
     * occurs. The common word is in all three and has to count for next to nothing.
     */
    public suspend fun bm25RanksAPayloadField() {
        withCollection { name ->
            client.createPayloadIndex(name, "body", wait = true) {
                text { tokenizer = Tokenizer.WORD; scoring = TextScoring.BM25 }
            }
            client.upsert(name, wait = true) {
                point(1) { vector(1.0f, 0.0f, 0.0f, 0.0f); payload("body" to "the harbour and the old town") }
                point(2) { vector(0.0f, 1.0f, 0.0f, 0.0f); payload("body" to "the lighthouse and the old town") }
                point(3) { vector(0.0f, 0.0f, 1.0f, 0.0f); payload("body" to "the lighthouse by the lighthouse town") }
            }

            val hits = client.search(name) { queryText("lighthouse", field = "body"); limit = 10 }

            assertEquals(listOf(PointId.num(3), PointId.num(2)), hits.map { it.id })
            assertTrue(hits[0].score > hits[1].score, "two occurrences did not outscore one: $hits")
            assertEquals(
                TextScoring.BM25,
                (client.getCollection(name).payloadSchema["body"]?.params as? PayloadIndexParams.Text)?.scoring,
            )
        }
    }

    public suspend fun turboStorageRoundTrips() {
        for (type in listOf(VectorDatatype.TURBO8, VectorDatatype.TURBO16)) {
            withCollection(
                create = {
                    vector { size = 4; distance = Distance.COSINE; datatype = type }
                    quantization = QuantizationConfig.Turbo(TurboQuantBitSize.BITS_8, memory = Memory.PINNED)
                },
            ) { name ->
                seed(name)

                val config = assertNotNull(client.getCollection(name).config)
                val vectors = assertNotNull(config.params?.vectors as? VectorsConfig.Single)
                assertEquals(type, vectors.params.datatype)
                assertEquals(
                    QuantizationConfig.Turbo(TurboQuantBitSize.BITS_8, memory = Memory.PINNED),
                    config.quantizationConfig,
                )
                assertEquals(
                    PointId.num(3),
                    client.search(name) { query(0.1f, 0.0f, 0.0f, 0.9f); limit = 1 }.single().id,
                )
            }
        }
    }

    /**
     * The first point has a cheap offer that is sold out and a dear one in stock. Flattened, it satisfies
     * "cheap and in stock" with two different offers, which is the wrong answer a nested index is for.
     */
    public suspend fun nestedIndexMatchesWithinAnElement() {
        withCollection { name ->
            client.createPayloadIndex(name, "offers[].price", wait = true) { integer { nested = "offers" } }
            client.createPayloadIndex(name, "offers[].stock", wait = true) { keyword { nested = "offers" } }
            fun offer(price: Int, stock: String) = mapOf("price" to price, "stock" to stock)
            client.upsert(name, wait = true) {
                point(1) {
                    vector(1.0f, 0.0f, 0.0f, 0.0f)
                    payload("offers" to listOf(offer(10, "none"), offer(90, "plenty")))
                }
                point(2) {
                    vector(0.0f, 1.0f, 0.0f, 0.0f)
                    payload("offers" to listOf(offer(10, "plenty"), offer(90, "none")))
                }
            }

            val matching = client.scroll(name) {
                filter {
                    must {
                        nested("offers") { must { "price" lt 50; "stock" eq "plenty" } }
                    }
                }
            }.toList().map { it.id }

            assertEquals(listOf(PointId.num(2)), matching)
            // Qdrant writes the array out in full when it reads the setting back.
            assertEquals("offers[]", client.getCollection(name).payloadSchema["offers[].price"]?.params?.nested)
        }
    }

    public suspend fun codeTokenizerSplitsIdentifiers() {
        withCollection { name ->
            client.createPayloadIndex(name, "source", wait = true) {
                text { tokenizer = Tokenizer.CODE; lowercase = true }
            }
            client.upsert(name, wait = true) {
                point(1) { vector(1.0f, 0.0f, 0.0f, 0.0f); payload("source" to "fun createPayloadIndex()") }
                point(2) { vector(0.0f, 1.0f, 0.0f, 0.0f); payload("source" to "fun drop()") }
            }

            assertEquals(1L, client.count(name) { must { matchText("source", "payload") } })
            assertEquals(0L, client.count(name) { must { matchText("source", "snapshot") } })
        }
    }

    public suspend fun substringMatching() {
        withCollection { name ->
            client.upsert(name, wait = true) {
                point(1) { vector(1.0f, 0.0f, 0.0f, 0.0f); payload("sku" to "AB-100-X") }
                point(2) { vector(0.0f, 1.0f, 0.0f, 0.0f); payload("sku" to "CD-100") }
                point(3) { vector(0.0f, 0.0f, 1.0f, 0.0f); payload("sku" to "CD-200-x") }
            }
            suspend fun assertCounts(state: String) {
                assertEquals(2L, client.count(name) { must { matchSubstring("sku", "-100") } }, state)
                assertEquals(1L, client.count(name) { must { matchSubstring("sku", "-X") } }, "case, $state")
                assertEquals(0L, client.count(name) { must { matchSubstring("sku", "300") } }, state)
            }

            assertCounts("without an index")
            client.createPayloadIndex(name, "sku", PayloadSchemaType.KEYWORD, wait = true)
            assertCounts("with a keyword index")
        }
    }

    public suspend fun createdAtAndIdTracker() {
        withCollection(
            create = {
                vector { size = 4; distance = Distance.COSINE }
                idTrackerMemory = Memory.CACHED
            },
        ) { name ->
            val info = client.getCollection(name)
            assertTrue(
                assertNotNull(info.createdAt, "no creation time").matches(Regex("\\d{4}-\\d{2}-\\d{2}T.*")),
                "not a date: ${info.createdAt}",
            )
            assertEquals(Memory.CACHED, info.config?.params?.idTracker?.memory)

            client.updateCollection(name) { idTrackerMemory = Memory.PINNED }

            assertEquals(Memory.PINNED, client.getCollection(name).config?.params?.idTracker?.memory)
        }
    }

    public suspend fun indexingChoicesRoundTrip() {
        withCollection(
            create = {
                vector { size = 4; distance = Distance.COSINE }
                hnswConfig = HnswConfig(
                    indexingAlgorithm = IndexingAlgorithm.HNSW,
                    indexingEffort = IndexingEffort.HIGH,
                )
                rescoringStrategy = RescoringStrategy.BY_SHARD
            },
        ) { name ->
            val created = assertNotNull(client.getCollection(name).config)
            assertEquals(IndexingAlgorithm.HNSW, created.hnswConfig?.indexingAlgorithm)
            assertEquals(IndexingEffort.HIGH, created.hnswConfig?.indexingEffort)
            assertEquals(RescoringStrategy.BY_SHARD, created.rescoringStrategy)

            client.updateCollection(name) {
                hnsw = HnswConfig(indexingEffort = IndexingEffort.LOW)
                rescoringStrategy = RescoringStrategy.BY_SEGMENT
            }

            val changed = assertNotNull(client.getCollection(name).config)
            assertEquals(IndexingEffort.LOW, changed.hnswConfig?.indexingEffort)
            assertEquals(RescoringStrategy.BY_SEGMENT, changed.rescoringStrategy)
        }
    }

    public suspend fun maxSparseDimsKeepsTheHeaviest() {
        withCollection(create = { sparseVector("words") }) { name ->
            client.upsert(name, wait = true) {
                point(1) { vector(VectorData.Named(mapOf("words" to VectorData.Sparse(listOf(1), listOf(1f))))) }
                point(2) { vector(VectorData.Named(mapOf("words" to VectorData.Sparse(listOf(2), listOf(1f))))) }
            }
            suspend fun found(dimensions: Int?) = client.search(name) {
                querySparse(listOf(1, 2), listOf(0.9f, 0.1f))
                using = "words"
                params { maxSparseDims = dimensions }
            }.map { it.id }

            assertEquals(listOf(PointId.num(1), PointId.num(2)), found(null))
            assertEquals(listOf(PointId.num(1)), found(1))
        }
    }

    public suspend fun prefetchScoresComeBack() {
        withCollection { name ->
            seed(name)

            val hits = client.search(name) {
                prefetch { query(1.0f, 0.0f, 0.0f, 0.0f); limit = 1 }
                prefetch { query(0.0f, 0.0f, 0.0f, 1.0f); limit = 1 }
                rrf()
                withPrefetchScores = true
            }.associateBy { it.id }

            val first = assertNotNull(hits.getValue(PointId.num(1)).prefetch, "no prefetch scores came back")
            assertEquals(2, first.size)
            assertEquals(1.0f, assertNotNull(first[0]?.score), absoluteTolerance = 0.001f)
            assertNull(first[1], "the second prefetch did not find this point")
            assertNotNull(hits.getValue(PointId.num(3)).prefetch?.get(1))
        }
    }

    public suspend fun weightedFusionByScore() {
        withCollection { name ->
            seed(name)
            suspend fun first(weights: List<Float>) = client.search(name) {
                prefetch { query(1.0f, 0.2f, 0.0f, 0.1f); limit = 3 }
                prefetch { query(0.0f, 0.2f, 0.1f, 1.0f); limit = 3 }
                dbsf(weights)
            }.first().id

            assertEquals(PointId.num(1), first(listOf(10f, 1f)))
            assertEquals(PointId.num(3), first(listOf(1f, 10f)))
        }
    }

    public suspend fun oneFailedSearchLeavesTheOthers() {
        withCollection { name ->
            seed(name)

            val outcomes = client.searchBatchOutcomes(name) {
                search { query(1.0f, 0.0f, 0.0f, 0.0f); limit = 1 }
                search { query(PointId.num(404)) }
                search { query(0.0f, 0.0f, 0.0f, 1.0f); limit = 1 }
            }

            assertEquals(3, outcomes.size)
            assertEquals(PointId.num(1), assertIs<SearchOutcome.Hits>(outcomes[0]).points.single().id)
            val failed = assertIs<SearchOutcome.Failed>(outcomes[1]).error
            assertEquals(SearchErrorCode.POINT_NOT_FOUND, failed.code)
            assertEquals(PointId.num(404), failed.pointId)
            assertEquals(PointId.num(3), assertIs<SearchOutcome.Hits>(outcomes[2]).points.single().id)
        }
    }

    public suspend fun tenantFilterIsRequired() {
        withCollection(
            create = {
                vector { size = 4; distance = Distance.COSINE }
                strictMode = StrictModeConfig(enabled = true, requireTenantFilter = true)
            },
        ) { name ->
            client.createPayloadIndex(name, "lang", wait = true) { keyword { isTenant = true } }
            seed(name)

            val refused = runCatching { client.search(name) { query(1.0f, 0.0f, 0.0f, 0.0f) } }.exceptionOrNull()
            assertIs<KdrantException>(refused, "a search over every tenant was answered")
            assertFalse(refused.retryable, "asking again will not help: ${refused.message}")

            val hits = client.search(name) {
                query(1.0f, 0.0f, 0.0f, 0.0f)
                filter { must { "lang" eq "it" } }
            }
            assertEquals(setOf(PointId.num(1), PointId.num(2)), hits.map { it.id }.toSet())
        }
    }

    // --- Conditions, options and settings ----------------------------------------------------

    /** Every way to say "only if", and for each the point that must not have moved. */
    public suspend fun conditionalUpsert() {
        withCollection { name ->
            suspend fun titles(): Map<PointId, String?> =
                client.retrieve(name, (1L..3L).map { PointId.num(it) }, WithPayload.All)
                    .associate { it.id to it.payload?.get("title")?.jsonPrimitive?.content }

            suspend fun write(title: String, configure: UpsertBuilder.() -> Unit) = client.upsert(name, wait = true) {
                configure()
                for (id in 1L..3L) {
                    point(id) { vector(1.0f, 0.0f, 0.0f, 0.0f); payload("title" to title, "version" to 5) }
                }
            }
            client.upsert(name, wait = true) {
                point(1) { vector(1.0f, 0.0f, 0.0f, 0.0f); payload("title" to "old", "version" to 1) }
                point(2) { vector(1.0f, 0.0f, 0.0f, 0.0f); payload("title" to "newer", "version" to 9) }
            }

            write("updated") { mode = UpdateMode.UPDATE_ONLY; updateFilter { must { "version" lt 5 } } }
            assertEquals(mapOf(PointId.num(1) to "updated", PointId.num(2) to "newer"), titles())

            write("inserted") { mode = UpdateMode.INSERT_ONLY }
            assertEquals(
                mapOf(PointId.num(1) to "updated", PointId.num(2) to "newer", PointId.num(3) to "inserted"),
                titles(),
            )

            write("replaced") { updateFilter { must { "version" gt 5 } } }
            assertEquals("replaced", titles()[PointId.num(2)])
            assertEquals("updated", titles()[PointId.num(1)])
        }
    }

    public suspend fun conditionalVectorUpdate() {
        withCollection { name ->
            seed(name)
            val replacement = listOf(0.0f, 0.0f, 1.0f, 0.0f)

            client.updateVectors(
                name,
                listOf(1L, 3L).map { PointVectors(PointId.num(it), VectorData.Dense(replacement)) },
                wait = true,
            ) { must { "lang" eq "en" } }

            val stored = client.retrieve(name, listOf(PointId.num(1), PointId.num(3)), withVector = true)
                .associate { it.id to denseOf(it.vector) }
            assertEquals(listOf(1.0f, 0.0f, 0.0f, 0.0f), stored[PointId.num(1)])
            assertEquals(replacement, stored[PointId.num(3)])
        }
    }

    /**
     * On one node every one of these comes to the same answer, so what is proven here is that each request
     * carries them in a form the server takes. What they change is for the cluster contract to show.
     */
    public suspend fun requestOptionsAreAccepted() {
        withCollection { name ->
            for (order in WriteOrdering.entries) {
                seed(client.withOptions(RequestOptions(ordering = order, timeout = 30.seconds)), name)
            }
            val every = listOf(
                ReadConsistency.Factor(1),
                ReadConsistency.Majority,
                ReadConsistency.Quorum,
                ReadConsistency.All,
            )
            for (choice in every) {
                val reader = client.withOptions(RequestOptions(consistency = choice, timeout = 30.seconds))
                assertEquals(3L, reader.count(name), "$choice")
                assertEquals(3, reader.scroll(name).toList().size, "$choice")
                assertEquals(1, reader.retrieve(name, listOf(PointId.num(1))).size, "$choice")
                assertEquals(3, reader.search(name) { query(1.0f, 0.0f, 0.0f, 0.0f) }.size, "$choice")
                assertEquals(2, reader.facetCounts(name), "$choice")
            }
        }
    }

    private suspend fun QdrantClient.facetCounts(name: String): Int {
        createPayloadIndex(name, "lang", PayloadSchemaType.KEYWORD, wait = true)
        return facet(name, key = "lang").size
    }

    /** Everything Qdrant 1.18 already took. What came later is read back by the cases named after it. */
    public suspend fun everySettingReadsBack() {
        val hnsw = HnswConfig(m = 24, efConstruct = 128, fullScanThreshold = 5_000, payloadM = 8)
        val strict = StrictModeConfig(
            enabled = true,
            maxQueryLimit = 100,
            maxTimeout = 10,
            unindexedFilteringRetrieve = false,
            searchMaxHnswEf = 256,
            upsertMaxBatchSize = 1_000,
            searchMaxBatchSize = 32,
            readRateLimit = 6_000,
            maxPointsCount = 1_000_000,
            filterMaxConditions = 16,
            maxPayloadIndexCount = 32,
        )
        val notes = payloadOf("owner" to "search", "tiers" to listOf(1, 2), "eu" to mapOf("on" to true))
        withCollection(
            create = {
                namedVector("title") {
                    size = 4
                    distance = Distance.DOT
                    quantization = QuantizationConfig.Scalar(quantile = 0.5f, alwaysRam = true)
                }
                sparseVector("words") { modifier = Modifier.IDF }
                hnswConfig = hnsw
                optimizers = OptimizersConfig(defaultSegmentNumber = 3, indexingThreshold = 7_000)
                quantization = QuantizationConfig.Scalar(quantile = 0.99f, alwaysRam = true)
                strictMode = strict
                wal = WalConfig(capacityMb = 16, segmentsAhead = 1)
                metadata = notes
                shardNumber = 2
                replicationFactor = 1
                writeConsistencyFactor = 1
            },
        ) { name ->
            val config = assertNotNull(client.getCollection(name).config)
            val params = assertNotNull(config.params)

            val title = assertIs<VectorsConfig.Named>(params.vectors).vectors.getValue("title")
            assertEquals(QuantizationConfig.Scalar(quantile = 0.5f, alwaysRam = true), title.quantizationConfig)
            assertEquals(Modifier.IDF, params.sparseVectors?.get("words")?.modifier)
            assertEquals(2, params.shardNumber)
            assertEquals(1, params.writeConsistencyFactor)
            assertEquals(hnsw.m, config.hnswConfig?.m)
            assertEquals(hnsw.efConstruct, config.hnswConfig?.efConstruct)
            assertEquals(hnsw.fullScanThreshold, config.hnswConfig?.fullScanThreshold)
            assertEquals(hnsw.payloadM, config.hnswConfig?.payloadM)
            assertEquals(3, config.optimizersConfig?.defaultSegmentNumber)
            assertEquals(7_000, config.optimizersConfig?.indexingThreshold)
            assertEquals(QuantizationConfig.Scalar(quantile = 0.99f, alwaysRam = true), config.quantizationConfig)
            assertEquals(strict, config.strictModeConfig)
            assertEquals(16, config.walConfig?.capacityMb)
            assertEquals(notes, config.metadata)

            client.updateCollection(name) { metadata = payloadOf("owner" to "platform") }

            assertEquals(
                JsonPrimitive("platform"),
                client.getCollection(name).config?.metadata?.get("owner"),
            )
        }
    }

    public suspend fun namedVectorsComeAndGo() {
        withCollection(create = { namedVector("title") { size = 4; distance = Distance.COSINE } }) { name ->
            client.upsert(name, wait = true) { point(1) { vector("title" to listOf(1.0f, 0.0f, 0.0f, 0.0f)) } }

            client.createNamedVector(name, "summary", NamedVectorConfig.Dense(2, Distance.DOT), wait = true)
            client.createNamedVector(name, "words", NamedVectorConfig.Sparse(Modifier.IDF), wait = true)
            client.updateVectors(
                name,
                listOf(
                    PointVectors(
                        PointId.num(1),
                        VectorData.Named(mapOf("summary" to VectorData.Dense(listOf(0.5f, 0.5f)))),
                    ),
                ),
                wait = true,
            )

            assertEquals(
                PointId.num(1),
                client.search(name) { query(1.0f, 1.0f); using = "summary" }.single().id,
            )
            val added = assertNotNull(client.getCollection(name).config?.params)
            assertEquals(setOf("title", "summary"), assertIs<VectorsConfig.Named>(added.vectors).vectors.keys)
            assertEquals(setOf("words"), added.sparseVectors?.keys)

            client.deleteNamedVector(name, "title", wait = true)

            val left = client.getCollection(name).config?.params?.vectors
            assertEquals(setOf("summary"), assertIs<VectorsConfig.Named>(left).vectors.keys)
        }
        // Beside a vector that has no name, which the server then reports under the empty one.
        withCollection { name ->
            seed(name)
            client.createNamedVector(name, "summary", NamedVectorConfig.Dense(2, Distance.DOT), wait = true)

            val both = client.getCollection(name).config?.params?.vectors
            assertEquals(setOf("", "summary"), assertIs<VectorsConfig.Named>(both).vectors.keys)
            assertEquals(1, client.search(name) { query(1.0f, 0.0f, 0.0f, 0.0f); limit = 1 }.size)
        }
    }

    public suspend fun acornKeepsTheFilter() {
        withCollection { name ->
            seed(name)

            val hits = client.search(name) {
                query(1.0f, 0.0f, 0.0f, 0.0f)
                filter { must { "lang" eq "it"; "year" gte 2023 } }
                params { acorn(maxSelectivity = 1.0) }
            }

            assertEquals(listOf(PointId.num(1), PointId.num(2)), hits.map { it.id })
        }
    }

    public suspend fun payloadUnderAKey() {
        withCollection { name ->
            val byId = DeleteSelector.Ids(listOf(PointId.num(1)))
            client.upsert(name, wait = true) {
                point(1) {
                    vector(1.0f, 0.0f, 0.0f, 0.0f)
                    payload("lang" to "it", "meta" to mapOf("seen" to 1))
                }
            }
            suspend fun stored() = client.retrieve(name, listOf(PointId.num(1)), WithPayload.All).single().payload

            client.setPayload(name, payloadOf("by" to "ann"), byId, key = "meta", wait = true)
            assertEquals(payloadOf("lang" to "it", "meta" to mapOf("seen" to 1, "by" to "ann")), stored())

            client.setPayload(name, payloadOf("meta" to mapOf("by" to "bob")), byId, wait = true)
            assertEquals(payloadOf("lang" to "it", "meta" to mapOf("by" to "bob")), stored())
        }
    }

    public suspend fun onlyTheVectorsAskedFor() {
        withCollection(
            create = {
                namedVector("title") { size = 2; distance = Distance.DOT }
                namedVector("body") { size = 2; distance = Distance.DOT }
            },
        ) { name ->
            client.upsert(name, wait = true) {
                point(1) { vector("title" to listOf(1.0f, 0.0f), "body" to listOf(0.0f, 1.0f)) }
            }
            fun names(vector: VectorData?) = assertIs<VectorData.Named>(vector).vectors.keys

            val read = client.retrieve(name, listOf(PointId.num(1)), WithVector.include("body")).single()
            assertEquals(setOf("body"), names(read.vector))
            val found = client.search(name) { query(1.0f, 0.0f); using = "title"; withVectors("title") }.single()
            assertEquals(setOf("title"), names(found.vector))
            val scrolled = client.scroll(name) { withVectors("body") }.toList().single()
            assertEquals(setOf("body"), names(scrolled.vector))
        }
    }

    public suspend fun groupsWithLookup() {
        withCollection { documents ->
            client.upsert(documents, wait = true) {
                point(7) { vector(1.0f, 0.0f, 0.0f, 0.0f); payload("title" to "The harbour") }
            }
            withCollection { chunks ->
                client.createPayloadIndex(chunks, "doc", PayloadSchemaType.INTEGER, wait = true)
                client.upsert(chunks, wait = true) {
                    point(1) { vector(1.0f, 0.0f, 0.0f, 0.0f); payload("doc" to 7) }
                    point(2) { vector(0.9f, 0.1f, 0.0f, 0.0f); payload("doc" to 7) }
                }

                val group = client.searchGroups(
                    chunks,
                    groupBy = "doc",
                    groupSize = 2,
                    withLookup = WithLookup(documents, WithPayload.All),
                ) { query(1.0f, 0.0f, 0.0f, 0.0f) }.single()

                assertEquals(2, group.hits.size)
                assertEquals(PointId.num(7), group.lookup?.id)
                assertEquals(JsonPrimitive("The harbour"), group.lookup?.payload?.get("title"))
            }
        }
    }

    public suspend fun deleteVectorsByFilter() {
        withCollection(
            create = {
                namedVector("title") { size = 2; distance = Distance.DOT }
                namedVector("body") { size = 2; distance = Distance.DOT }
            },
        ) { name ->
            client.upsert(name, wait = true) {
                for ((id, lang) in listOf(1L to "it", 2L to "en")) {
                    point(id) {
                        vector("title" to listOf(1.0f, 0.0f), "body" to listOf(0.0f, 1.0f))
                        payload("lang" to lang)
                    }
                }
            }

            client.deleteVectors(
                name, listOf("body"),
                DeleteSelector.ByFilter(
                    filter {
                        must { "lang" eq "it" }
                    },
                ),
                true,
            )

            val left = client.retrieve(name, listOf(PointId.num(1), PointId.num(2)), withVector = true)
                .associate { it.id to assertIs<VectorData.Named>(it.vector).vectors.keys }
            assertEquals(mapOf(PointId.num(1) to setOf("title"), PointId.num(2) to setOf("title", "body")), left)
        }
    }

    public suspend fun serverVersionIsReported() {
        val server = client.serverVersion()
        assertTrue(server.version.matches(Regex("\\d+\\.\\d+\\.\\d+.*")), "not a version: $server")
        assertTrue("qdrant" in server.title.lowercase(), "not Qdrant: $server")
    }

    // --- What a caller cannot see ------------------------------------------------------------

    /**
     * Strict mode refuses a filter no index can answer, which makes the server the judge of [indexGaps].
     * Every kind of index meets every kind of condition, and the two have to agree on all of them: a gap
     * reported where the server has an index is noise, and one that is missed is the slow query this
     * exists to find.
     */
    public suspend fun indexGapsAgreeWithStrictMode() {
        withIndexOfEveryKind { name ->
            val conditions: Map<String, ClauseBuilder.(String) -> Unit> = mapOf(
                "match a word" to { match(it, "it") },
                "match a uuid" to { match(it, UUID) },
                "match a number" to { match(it, 7) },
                "match a boolean" to { match(it, true) },
                "match any word" to { matchAny(it, "it", "en") },
                "match any uuid" to { matchAny(it, UUID, UUID.replace('5', '6')) },
                "match a uuid or a word" to { matchAny(it, UUID, "it") },
                "match any number" to { matchAny(it, 1, 2) },
                "match except words" to { matchExcept(it, "it") },
                "match except uuids" to { matchExcept(it, UUID) },
                "match except numbers" to { matchExcept(it, 1) },
                "match text" to { matchText(it, "one two") },
                "match any of a text" to { matchTextAny(it, "one two") },
                "match a phrase" to { matchPhrase(it, "one two") },
                "a whole range" to { range(it, gte = 1) },
                "a fractional range" to { range(it, lt = 1.5) },
                "a datetime range" to { datetimeRange(it, gte = "2024-01-01T00:00:00Z") },
                "a geo radius" to { geoRadius(it, GeoPoint(lon = 9.0, lat = 45.0), 1000.0) },
                "a geo box" to {
                    geoBoundingBox(it, GeoPoint(lon = 8.0, lat = 46.0), GeoPoint(lon = 10.0, lat = 44.0))
                },
                "a geo polygon" to { geoPolygon(it, listOf(TRIANGLE[0], TRIANGLE[1], TRIANGLE[2], TRIANGLE[0])) },
                "values count" to { valuesCount(it, gte = 1) },
                "is empty" to { isEmpty(it) },
                "is null" to { isNull(it) },
                "in a nested object" to { nested("a") { must { match(it, "it") } } },
                "in a sub-filter" to { filter { mustNot { match(it, "it") } } },
                "by id" to { hasId(PointId.num(1)) },
            )
            val disagreements = INDEXED_FIELDS.keys.flatMap { field ->
                conditions.mapNotNull { (what, condition) -> disagreement(name, "$field: $what") { condition(field) } }
            }
            assertEquals(emptyList(), disagreements)

            // One gap of each kind, in the words a developer reads.
            val gaps = client.indexGaps(name) {
                must { "keyword" eq "it"; "none" eq "it"; "keyword" gte 7 }
                should { nested("a") { must { "y" eq 1 } } }
            }
            assertEquals(
                listOf("none" to null, "keyword" to "keyword", "a[].y" to null),
                gaps.map {
                    it.key to it.index
                },
            )
            assertEquals(listOf("match", "range", "match"), gaps.map { it.condition })
        }
    }

    /** Apart from the rest because servers before 1.19.2 have neither matcher. */
    public suspend fun indexGapsOfPartialMatches() {
        withIndexOfEveryKind { name ->
            client.createPayloadIndex(name, "prefixes", wait = true) { keyword { prefixMatching = true } }
            val disagreements = (INDEXED_FIELDS.keys + "prefixes").flatMap { field ->
                listOfNotNull(
                    disagreement(name, "$field: a prefix") { matchPrefix(field, "i") },
                    disagreement(name, "$field: a substring") { matchSubstring(field, "i") },
                )
            }
            assertEquals(emptyList(), disagreements)
            assertEquals(emptyList(), client.indexGaps(name) { must { matchPrefix("prefixes", "i") } })
        }
    }

    private suspend fun withIndexOfEveryKind(block: suspend (String) -> Unit): Unit = withCollection(
        create = {
            vector { size = 4; distance = Distance.COSINE }
            strictMode = StrictModeConfig(enabled = true, unindexedFilteringRetrieve = false)
        },
    ) { name ->
        INDEXED_FIELDS.forEach { (field, index) ->
            index?.let { client.createPayloadIndex(name, field, it, wait = true) }
        }
        block(name)
    }

    /** What [indexGaps] and the server say of one condition, when they do not say the same thing. */
    private suspend fun disagreement(name: String, what: String, condition: ClauseBuilder.() -> Unit): String? {
        val gaps = client.indexGaps(name) { must(condition) }
        val refusal = runCatching { client.count(name) { must(condition) } }.exceptionOrNull()
        val aboutTheIndex = refusal?.message.orEmpty().let { "ndex required" in it || "Substring matching" in it }
        if (refusal != null && !aboutTheIndex) throw refusal
        return if (gaps.isEmpty() ==
            (refusal == null)
        ) {
            null
        } else {
            "$what: $gaps, and the server said ${refusal?.message}"
        }
    }

    /**
     * Both ends of the scale, where the number is known beforehand. This collection never builds an index,
     * so a search reads all of it either way and misses nothing. Told to look only at what is indexed, it
     * finds nothing, and a measurement that still said 1.0 would be comparing a search with itself.
     */
    public suspend fun recallAgainstExact() {
        withCollection(
            create = {
                vector { size = 64; distance = Distance.DOT }
                hnswConfig = HnswConfig(fullScanThreshold = 10)
                // One segment, whatever the server's default. `indexedOnly` still reads a segment too small to
                // index, and a hundred points spread over several leave each of them that small.
                optimizers = OptimizersConfig(
                    defaultSegmentNumber = 1,
                    indexingThreshold = 1,
                    maxOptimizationThreads = 0,
                )
            },
        ) { name ->
            client.upsert(name, wait = true) {
                for (id in 1..100L) {
                    point(id) {
                        vector(List(64) { ((id * (it + 3)) % 11) / 10f })
                        payload("even" to (id % 2 == 0L))
                    }
                }
            }
            val queries = client.sampleQueries(name, size = 20)
            assertEquals(20, queries.distinct().size, "the sample repeats itself")

            val whole = client.measureRecall(name, queries, k = 5, batchSize = 8) { filter { must { "even" eq true } } }
            assertEquals(listOf(1.0, 1.0), listOf(whole.recall, whole.worst))
            assertEquals(listOf(5, 20), listOf(whole.k, whole.queries))

            val nothing = client.measureRecall(name, queries, k = 5) { params { indexedOnly = true } }
            assertEquals(0.0, nothing.recall, "a search that reads no point cannot have found the nearest")
        }
    }

    /**
     * What each condition makes of a value that is a list, a null, a float where an integer was asked for or
     * an object. None of it is in the reference documentation, all of it decides what a filter returns, and a
     * transport that is not Qdrant has to be held to it by name.
     */
    public suspend fun conditionsOnEveryShape() {
        withCollection { name ->
            client.upsert(name, wait = true) {
                PAYLOAD_SHAPES.forEachIndexed { i, shape ->
                    point(i + 1L) { vector(1.0f, 0.0f, 0.0f, 0.0f); payload("k" to shape) }
                }
                point(21) { vector(1.0f, 0.0f, 0.0f, 0.0f) }
            }
            val wrong = CONDITIONS_ON_SHAPES.mapNotNull { (what, expected, condition) ->
                val found = client.scroll(name, pageSize = 50) { filter { must(condition) } }.toList()
                    .map { (it.id as PointId.Num).value.toInt() }.toSet()
                if (found == expected) null else "$what: expected $expected and found $found"
            }
            assertEquals(emptyList(), wrong)
        }
    }

    public suspend fun someReadsNeedAnIndex() {
        withCollection { name ->
            seed(name)
            suspend fun assertRefused(what: String, read: suspend () -> Unit) {
                assertIs<KdrantException.InvalidRequest>(runCatching { read() }.exceptionOrNull(), what)
            }
            assertRefused("a facet with no index") { client.facet(name, key = "lang") }
            assertRefused("an order with no index") { client.scroll(name) { orderBy("year") }.toList() }

            client.createPayloadIndex(name, "lang", PayloadSchemaType.KEYWORD, wait = true)
            client.createPayloadIndex(name, "year", wait = true) { integer { lookup = false; range = true } }

            assertRefused("an order by text") { client.scroll(name) { orderBy("lang") }.toList() }
            assertRefused("a facet over an index for ranges") { client.facet(name, key = "year") }
            assertEquals(
                listOf(2023L, 2024L),
                client.scroll(name) { orderBy("year"); filter { must { "lang" eq "it" } } }.toList()
                    .map { it.orderValue?.jsonPrimitive?.content?.toLong() },
            )
            assertEquals(listOf(2L, 1L), client.facet(name, key = "lang").map { it.count })
        }
    }

    /** A caller who catches a missing collection creates one, which is no answer to a point that was deleted. */
    public suspend fun missingPointIsReportedAsSuch() {
        withCollection { name ->
            seed(name)
            val gone = PointId.num(404)
            val attempts: Map<String, suspend () -> Unit> = mapOf(
                "search" to { client.search(name) { query(gone) } },
                "setPayload" to {
                    client.setPayload(name, payloadOf("a" to 1), DeleteSelector.Ids(listOf(gone)), wait = true)
                },
                "updateVectors" to {
                    val vector = VectorData.Dense(listOf(1.0f, 0.0f, 0.0f, 0.0f))
                    client.updateVectors(name, listOf(PointVectors(gone, vector)), wait = true)
                },
            )
            for ((what, attempt) in attempts) {
                val error = runCatching { attempt() }.exceptionOrNull()
                assertIs<KdrantException.InvalidRequest>(error, "$what: $error")
                assertTrue("404" in error.message.orEmpty(), "$what does not say which point: ${error.message}")
            }
            client.delete(name, listOf(gone), wait = true)
            assertEquals(listOf(PointId.num(1)), client.retrieve(name, listOf(PointId.num(1), gone)).map { it.id })
        }
    }

    public suspend fun payloadPaths() {
        withCollection { name ->
            val one = DeleteSelector.Ids(listOf(PointId.num(1)))
            client.upsert(name, wait = true) {
                point(1) {
                    vector(1.0f, 0.0f, 0.0f, 0.0f)
                    payload(
                        "m" to mapOf("s" to 1, "z" to 2),
                        "arr" to listOf(mapOf("x" to 1, "y" to 2), mapOf("x" to 3)),
                    )
                }
            }
            suspend fun read(what: WithPayload) = client.retrieve(name, listOf(PointId.num(1)), what).single().payload

            assertEquals(payloadOf("m" to mapOf("s" to 1)), read(WithPayload.include("m.s")))
            assertEquals(
                payloadOf("arr" to listOf(mapOf("x" to 1), mapOf("x" to 3))),
                read(WithPayload.include("arr[].x")),
            )
            assertEquals(
                payloadOf("m" to mapOf("z" to 2), "arr" to listOf(mapOf("y" to 2), emptyMap<String, Any>())),
                read(WithPayload.exclude("m.s", "arr[].x")),
            )

            client.setPayload(name, payloadOf("w" to 1), one, key = "m.deep", wait = true)
            client.setPayload(name, payloadOf("w" to 1), one, key = "arr[0]", wait = true)
            client.deletePayload(name, listOf("m.s", "arr[].x", "absent"), one, wait = true)
            assertEquals(
                payloadOf(
                    "m" to mapOf("z" to 2, "deep" to mapOf("w" to 1)),
                    "arr" to listOf(mapOf("y" to 2, "w" to 1), emptyMap<String, Any>()),
                ),
                read(WithPayload.All),
            )
            client.setPayload(name, payloadOf("m" to null, "arr" to 1), one, wait = true)
            assertEquals(payloadOf("arr" to 1), read(WithPayload.All), "a key set to null is a key removed")
        }
    }

    public suspend fun scoresOfEachDistance() {
        val expected = mapOf(
            Distance.DOT to listOf(3L to 7.0f, 2L to 2.0f, 1L to 1.0f),
            Distance.COSINE to listOf(3L to 0.98995f, 1L to 0.70711f, 2L to 0.70711f),
            Distance.EUCLID to listOf(1L to 1.0f, 2L to 1.41421f, 3L to 3.60555f),
            Distance.MANHATTAN to listOf(1L to 1.0f, 2L to 2.0f, 3L to 5.0f),
        )
        for ((metric, scores) in expected) {
            withCollection(create = { vector { size = 2; distance = metric } }) { name ->
                client.upsert(name, wait = true) {
                    point(1) { vector(1.0f, 0.0f) }
                    point(2) { vector(0.0f, 2.0f) }
                    point(3) { vector(3.0f, 4.0f) }
                }
                val hits = client.search(name) { query(1.0f, 1.0f) }
                assertEquals(
                    scores.map {
                        it.first
                    }.first(),
                    (hits.first().id as PointId.Num).value.toLong(), "$metric",
                )
                for ((id, score) in scores) {
                    val hit = hits.single { it.id == PointId.num(id) }
                    assertEquals(score, hit.score, absoluteTolerance = 0.0001f, "$metric, point $id")
                }
                // Between the first score and the second when they differ, and past every one when they do not.
                val limit = scores[0].second * 0.6 + scores[1].second * 0.4
                val better = client.search(name) { query(1.0f, 1.0f); scoreThreshold = limit }
                assertEquals(listOf(PointId.num(scores[0].first)), better.map { it.id }, "$metric over $limit")
            }
        }
        withCollection(
            create = { vector { size = 2; distance = Distance.EUCLID; multivector = MultiVectorComparator.MAX_SIM } },
        ) { name ->
            client.upsert(name, wait = true) {
                point(1) { vector(VectorData.MultiDense(listOf(listOf(1.0f, 0.0f), listOf(0.5f, 0.5f)))) }
                point(2) { vector(VectorData.MultiDense(listOf(listOf(0.0f, 2.0f)))) }
            }
            val hits = client.search(name) { queryMulti(listOf(listOf(1.0f, 0.0f), listOf(0.0f, 1.0f))) }
            assertEquals(listOf(PointId.num(1), PointId.num(2)), hits.map { it.id })
            assertEquals(0.70711f, hits[0].score, absoluteTolerance = 0.0001f)
            assertEquals(2.44949f, hits[1].score, absoluteTolerance = 0.0001f)
        }
    }

    public suspend fun fusionScores() {
        withCollection(create = { vector { size = 2; distance = Distance.DOT } }) { name ->
            client.upsert(name, wait = true) {
                point(1) { vector(1.0f, 0.0f) }
                point(2) { vector(0.0f, 1.0f) }
                point(3) { vector(0.5f, 0.5f) }
                point(4) { vector(0.1f, 0.05f) }
            }
            suspend fun assertScores(vararg expected: Pair<Long, Float>, fusion: SearchBuilder.() -> Unit) {
                val hits = client.search(name) {
                    prefetch { query(1.0f, 0.0f); limit = 3 }
                    prefetch { query(0.0f, 1.0f); limit = 2 }
                    fusion()
                }
                assertEquals(expected.map { PointId.num(it.first) }.toSet(), hits.map { it.id }.toSet())
                for ((id, score) in expected) {
                    val hit = hits.single { it.id == PointId.num(id) }
                    assertEquals(score, hit.score, absoluteTolerance = 0.0001f, "point $id")
                }
            }
            assertScores(3L to 0.66667f, 1L to 0.5f, 2L to 0.5f, 4L to 0.25f) { rrf() }
            assertScores(3L to 0.18182f, 1L to 0.1f, 2L to 0.1f, 4L to 0.08333f) { rrf(k = 10) }
            assertScores(3L to 0.93333f, 1L to 0.75f, 2L to 0.5f, 4L to 0.5f) { rrf(weights = listOf(3.0f, 1.0f)) }
            assertScores(3L to 0.86983f, 1L to 0.67249f, 2L to 0.61785f, 4L to 0.33984f) { dbsf() }
            assertScores(1L to 1.0f) { rrf(); filter { must { hasId(PointId.num(1)) } } }
        }
    }

    public suspend fun groupsOfAList() {
        withCollection { name ->
            client.upsert(name, wait = true) {
                point(1) { vector(1.0f, 0.0f, 0.0f, 0.0f); payload("g" to listOf("a", "b")) }
                point(2) { vector(0.9f, 0.1f, 0.0f, 0.0f); payload("g" to "a") }
                point(3) { vector(0.0f, 1.0f, 0.0f, 0.0f); payload("g" to 7) }
                point(4) { vector(0.0f, 0.0f, 1.0f, 0.0f) }
            }
            suspend fun groups(size: Int, limit: Int) =
                client.searchGroups(name, groupBy = "g", groupSize = size, limit = limit) {
                    query(1.0f, 0.0f, 0.0f, 0.0f)
                }.associate { group -> group.id.content to group.hits.map { (it.id as PointId.Num).value.toInt() } }

            assertEquals(mapOf("a" to listOf(1, 2), "b" to listOf(1), "7" to listOf(3)), groups(size = 5, limit = 5))
            assertEquals(mapOf("a" to listOf(1), "b" to listOf(1)), groups(size = 1, limit = 2))
        }
    }

    public suspend fun refusedWritesLeaveNothing() {
        withCollection { name ->
            val short = VectorData.Dense(listOf(1.0f))
            val whole = VectorData.Dense(listOf(1.0f, 0.0f, 0.0f, 0.0f))
            assertIs<KdrantException.InvalidRequest>(
                runCatching {
                    client.upsert(
                        name,
                        flowOf(PointStruct(PointId.num(1), whole), PointStruct(PointId.num(2), short)),
                        wait = true,
                    )
                }.exceptionOrNull(),
            )
            assertEquals(0L, client.count(name), "half of a refused upsert was written")

            assertIs<KdrantException.InvalidRequest>(
                runCatching {
                    client.batchUpdate(name, wait = true) {
                        upsert { point(3) { vector(whole) } }
                        upsert { point(4) { vector(short) } }
                    }
                }.exceptionOrNull(),
            )
            assertEquals(1L, client.count(name), "the writes of a batch before the refused one stand")
            assertIs<KdrantException.AlreadyExists>(
                runCatching { client.createCollection(name) { vector { size = 4; distance = Distance.DOT } } }
                    .exceptionOrNull(),
            )
        }
    }

    public suspend fun uuidSpellings() {
        withCollection { name ->
            val spellings = listOf(UUID, UUID.uppercase(), UUID.replace("-", ""))
            for (spelling in spellings) {
                client.upsert(name, wait = true) { point(spelling) { vector(1.0f, 0.0f, 0.0f, 0.0f) } }
            }
            assertEquals(1L, client.count(name))
            assertEquals(1L, client.count(name) { must { hasId(PointId.uuid(spellings[1])) } })
            val read = client.retrieve(name, listOf(PointId.uuid(spellings[2])))
            assertEquals(listOf(PointId.uuid(UUID)), read.map { it.id })
        }
    }

    private fun nextName(): String = "$namePrefix-${++created}"

    private suspend fun drop(name: String) {
        runCatching { client.deleteCollection(name) }
    }

    /**
     * Runs [block] against a collection of its own. Every case gets a fresh name, so a failure leaves
     * nothing behind for the next one to trip over and they do not have to run in order.
     */
    private suspend fun withCollection(
        create: CreateCollectionBuilder.() -> Unit = {
            vector { size = 4; distance = Distance.COSINE }
        },
        block: suspend (String) -> Unit,
    ) {
        val name = nextName()
        client.createCollection(name, create)
        try {
            block(name)
        } finally {
            drop(name)
        }
    }

    private companion object {
        const val UUID = "550e8400-e29b-41d4-a716-446655440000"

        val TRIANGLE =
            listOf(GeoPoint(lon = 8.0, lat = 44.0), GeoPoint(lon = 10.0, lat = 44.0), GeoPoint(lon = 9.0, lat = 46.0))

        /** One field per kind of index, named after it. `a[].x` is how an index on nested objects is written. */
        val INDEXED_FIELDS: Map<String, PayloadIndexParams?> = mapOf(
            "none" to null,
            "keyword" to PayloadIndexParams.Keyword(),
            "integer" to PayloadIndexParams.Integer(),
            "lookups" to PayloadIndexParams.Integer(lookup = true, range = false),
            "ranges" to PayloadIndexParams.Integer(lookup = false, range = true),
            "float" to PayloadIndexParams.Float(),
            "bool" to PayloadIndexParams.Bool(),
            "datetime" to PayloadIndexParams.Datetime(),
            "uuid" to PayloadIndexParams.Uuid(),
            "geo" to PayloadIndexParams.Geo(),
            "text" to PayloadIndexParams.Text(),
            "phrases" to PayloadIndexParams.Text(phraseMatching = true),
            "a[].x" to PayloadIndexParams.Keyword(),
            "x" to null,
        )

        /** One payload value per point, from id 1. The point after the last has no payload at all. */
        val PAYLOAD_SHAPES = listOf(
            "it", listOf("it", "en"), null, emptyList<Any>(), 7, 7.0, listOf(null), true, "7", mapOf("x" to "it"),
            listOf(mapOf("x" to "it"), mapOf("x" to "en", "y" to listOf(1, 2))), "The quick-brown Fox", "2024-06-01",
            "2024-06-01T10:00:00+02:00", 7.5, listOf(1, listOf(2, 3)), "IT", "2024-06-01 09:00:00",
            mapOf("lon" to 9.0, "lat" to 45.0),
            listOf(
                mapOf("lon" to 50, "lat" to 50),
                mapOf(
                    "lon" to 9.1,
                    "lat" to 45.1,
                ),
            ),
        )

        val WITH_A_VALUE = (1..21).toSet() - setOf(3, 4, 21)

        /** What is asked, the points it finds and the condition. */
        val CONDITIONS_ON_SHAPES: List<Triple<String, Set<Int>, ClauseBuilder.() -> Unit>> = listOf(
            Triple("a word", setOf(1, 2)) { "k" eq "it" },
            Triple("an integer", setOf(5)) { "k" eq 7 },
            Triple("a boolean", setOf(8)) { "k" eq true },
            Triple("any word", setOf(1, 2)) { matchAny("k", "it", "zz") },
            Triple("any integer", setOf(5, 16)) { matchAny("k", 7, 1, 2) },
            Triple("except a word", WITH_A_VALUE - setOf(1, 7)) { matchExcept("k", "it") },
            Triple("except an integer", WITH_A_VALUE - setOf(5, 7)) { matchExcept("k", 7) },
            Triple("from a number", setOf(5, 6, 15)) { "k" gte 7 },
            Triple("up to a number", setOf(16)) { "k" lt 3 },
            Triple("a time", setOf(13, 14)) {
                datetimeRange("k", gte = "2024-06-01T00:00:00Z", lt = "2024-06-01T08:30:00Z")
            },
            Triple("empty", setOf(3, 4, 21)) { isEmpty("k") },
            Triple("null", setOf(3, 7)) { isNull("k") },
            Triple("one value or more", WITH_A_VALUE) { valuesCount("k", gte = 1) },
            Triple("no value", setOf(3, 4, 21)) { valuesCount("k", lt = 1) },
            Triple("two values", setOf(2, 11, 16, 20)) { valuesCount("k", gte = 2, lte = 2) },
            Triple("every word of a text", setOf(12)) { matchText("k", "fox QUICK") },
            Triple("half a word", emptySet()) { matchText("k", "uic") },
            Triple("any word of a text", setOf(12)) { matchTextAny("k", "brown wolf") },
            Triple("a phrase", setOf(12)) { matchPhrase("k", "quick brown") },
            Triple("a phrase out of order", emptySet()) { matchPhrase("k", "brown quick") },
            Triple("a field of an object", setOf(10)) { "k.x" eq "it" },
            Triple("a field of the objects of a list", setOf(11)) { "k[].x" eq "it" },
            Triple("one element", setOf(2)) { "k[1]" eq "en" },
            Triple("a list in a list", setOf(11)) { "k[].y" eq 2 },
            Triple("one element meeting two conditions", setOf(11)) { nested("k") { must { "x" eq "en"; "y" eq 1 } } },
            Triple("two elements meeting one each", emptySet()) { nested("k") { must { "x" eq "it"; "y" eq 1 } } },
            Triple("within a radius", setOf(19)) { geoRadius("k", GeoPoint(lon = 9.0, lat = 45.0), 1000.0) },
            Triple("within a box", setOf(19, 20)) {
                geoBoundingBox("k", GeoPoint(lon = 8.0, lat = 46.0), GeoPoint(lon = 10.0, lat = 44.0))
            },
            Triple("within a polygon", setOf(19, 20)) {
                geoPolygon("k", listOf(TRIANGLE[0], TRIANGLE[1], TRIANGLE[2], TRIANGLE[0]))
            },
        )
    }
}
