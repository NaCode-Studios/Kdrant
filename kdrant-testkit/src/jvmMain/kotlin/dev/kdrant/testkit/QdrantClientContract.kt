package dev.kdrant.testkit

import dev.kdrant.QdrantClient
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance

/**
 * The client contract as JUnit, against a real Qdrant.
 *
 * The behaviours themselves are in [QdrantClientContractSuite], which knows no test framework and
 * compiles for every target `kdrant-core` does. This class is the JVM half: it starts the server,
 * builds the client the subclass asks for, and declares one test per behaviour so a failure names
 * itself in the report. A native test binary runs the same suite by walking
 * [QdrantClientContractSuite.cases].
 *
 * Skipped, not failed, when there is neither Docker nor a binary: see [QdrantServer].
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class QdrantClientContract {

    private lateinit var server: QdrantServer
    private lateinit var client: QdrantClient
    private lateinit var suite: QdrantClientContractSuite

    /**
     * Builds the client under test. The server exposes both of Qdrant's ports, so an engine picks the
     * one it speaks: [QdrantServer.grpcPort] or [QdrantServer.restPort].
     */
    protected abstract fun connect(server: QdrantServer): QdrantClient

    @BeforeAll
    public fun startQdrant() {
        server = QdrantServer.startOrSkip()
        client = connect(server)
        suite = QdrantClientContractSuite(client)
    }

    @AfterAll
    public fun stopQdrant() {
        if (::client.isInitialized) client.close()
        if (::server.isInitialized) server.close()
    }

    // --- Collections -------------------------------------------------------------------------

    @Test
    public fun `a collection can be created, found, described and deleted`(): Unit =
        runBlocking { suite.collectionLifecycle() }

    @Test
    public fun `a named-vectors collection reports the names, sizes and distances it was created with`(): Unit =
        runBlocking { suite.namedVectorsConfig() }

    @Test
    public fun `ensureCollection creates once and then accepts the collection it finds`(): Unit =
        runBlocking { suite.ensureCollectionIsIdempotent() }

    @Test
    public fun `updateCollection is accepted and leaves the collection serving`(): Unit =
        runBlocking { suite.updateCollectionKeepsItServing() }

    // --- Points ------------------------------------------------------------------------------

    @Test
    public fun `points upserted from a list come back by id with their payload and vector`(): Unit =
        runBlocking { suite.upsertFromList() }

    @Test
    public fun `a cosine collection stores the vector normalized, not as it was written`(): Unit =
        runBlocking { suite.cosineNormalizesOnWrite() }

    @Test
    public fun `a uuid id and a numeric id are two different points`(): Unit =
        runBlocking { suite.uuidAndNumericIdsAreDistinct() }

    @Test
    public fun `points upserted from a flow are all stored`(): Unit =
        runBlocking { suite.upsertFromFlow() }

    @Test
    public fun `count honours a filter, and an unmatched filter counts zero`(): Unit =
        runBlocking { suite.countHonoursAFilter() }

    @Test
    public fun `points can be deleted by id and by filter`(): Unit =
        runBlocking { suite.deleteByIdAndByFilter() }

    // --- Search ------------------------------------------------------------------------------

    @Test
    public fun `search returns the nearest point first, with the payload that was asked for`(): Unit =
        runBlocking { suite.searchRanksNearestFirst() }

    @Test
    public fun `a search filter narrows the candidates rather than the returned page`(): Unit =
        runBlocking { suite.searchFilterNarrowsCandidates() }

    @Test
    public fun `withPayload selects fields, and withVector decides whether vectors come back`(): Unit =
        runBlocking { suite.withPayloadAndWithVector() }

    @Test
    public fun `searchBatch answers each query in the order they were given`(): Unit =
        runBlocking { suite.searchBatchKeepsOrder() }

    @Test
    public fun `searchGroups groups the hits by a payload field`(): Unit =
        runBlocking { suite.searchGroupsByPayloadField() }

    // --- Sparse, multi-vector and hybrid ------------------------------------------------------

    @Test
    public fun `a sparse vector round-trips and answers a sparse query`(): Unit =
        runBlocking { suite.sparseVectors() }

    @Test
    public fun `an IDF sparse collection scores by rarity, not by the value that was sent`(): Unit =
        runBlocking { suite.sparseIdfIsAppliedByTheServer() }

    @Test
    public fun `hybrid search fuses a dense and a sparse ranking`(): Unit =
        runBlocking { suite.hybridSearchFusesBothRankings() }

    @Test
    public fun `a multi-vector collection stores and scores late interaction`(): Unit =
        runBlocking { suite.multiVectors() }

    @Test
    public fun `a query naming a vector the collection does not have is refused`(): Unit =
        runBlocking { suite.unknownVectorNameIsRefused() }

    // --- Scroll ------------------------------------------------------------------------------

    @Test
    public fun `scroll emits every point exactly once across pages`(): Unit =
        runBlocking { suite.scrollEmitsEachPointOnce() }

    @Test
    public fun `a filtered scroll returns only the matching points`(): Unit =
        runBlocking { suite.filteredScroll() }

    @Test
    public fun `an ordered scroll comes back in the order it asked for`(): Unit =
        runBlocking { suite.orderedScroll() }

    // --- Payload and vectors -----------------------------------------------------------------

    @Test
    public fun `setPayload merges, overwritePayload replaces, the other two remove`(): Unit =
        runBlocking { suite.payloadMutations() }

    @Test
    public fun `named vectors can be updated and deleted one at a time`(): Unit =
        runBlocking { suite.namedVectorMutations() }

    @Test
    public fun `a payload index can be created and dropped`(): Unit =
        runBlocking { suite.payloadIndexLifecycle() }

    @Test
    public fun `a payload index takes the parameters its type accepts`(): Unit =
        runBlocking { suite.payloadIndexParameters() }

    @Test
    public fun `batchUpdate applies its operations in order`(): Unit =
        runBlocking { suite.batchUpdateIsOrdered() }

    @Test
    public fun `an ingest killed partway resumes from its token without re-sending`(): Unit =
        runBlocking { suite.ingestResumesFromItsToken() }

    // --- Filters against a real server -------------------------------------------------------

    @Test
    public fun `the filter clauses combine the way Qdrant combines them`(): Unit =
        runBlocking { suite.filterClausesCombine() }

    @Test
    public fun `every matcher the DSL offers reaches the server and is understood`(): Unit =
        runBlocking { suite.everyMatcherReachesTheServer() }

    // --- Aliases -----------------------------------------------------------------------------

    @Test
    public fun `an alias can be created, listed, renamed and dropped`(): Unit =
        runBlocking { suite.aliasLifecycle() }

    // --- Analytics ---------------------------------------------------------------------------

    @Test
    public fun `facet counts the distinct values of a payload field`(): Unit =
        runBlocking { suite.facetCountsDistinctValues() }

    @Test
    public fun `the distance matrix comes back in both of its forms`(): Unit =
        runBlocking { suite.distanceMatrixBothForms() }

    // --- Service -----------------------------------------------------------------------------

    @Test
    public fun `a running node reports itself healthy, ready and alive`(): Unit =
        runBlocking { suite.healthProbes() }

    @Test
    public fun `cluster info describes the collection's shards`(): Unit =
        runBlocking { suite.clusterInfoDescribesShards() }

    // --- Snapshots ---------------------------------------------------------------------------

    @Test
    public fun `a collection snapshot can be created, listed and deleted`(): Unit =
        runBlocking { suite.collectionSnapshotLifecycle() }

    @Test
    public fun `a whole-storage snapshot can be created, listed and deleted`(): Unit =
        runBlocking { suite.storageSnapshotLifecycle() }

    // --- Server-side inference -----------------------------------------------------------------

    /**
     * Skipped unless the Qdrant under test has an inference provider. A container does not, and faking
     * one would assert that Kdrant can talk to a fake.
     */
    @Test
    public fun `a document upserted and queried is embedded by the server`() {
        val model = System.getenv("KDRANT_INFERENCE_MODEL")
        val size = System.getenv("KDRANT_INFERENCE_SIZE")?.toLongOrNull()
        assumeTrue(
            model != null && size != null,
            "no inference provider configured; set KDRANT_INFERENCE_MODEL and KDRANT_INFERENCE_SIZE to run this",
        )
        runBlocking { suite.inferenceRoundTrip(model!!, size!!) }
    }

    // --- Failures ----------------------------------------------------------------------------

    @Test
    public fun `an operation on a collection that does not exist reports it as such`(): Unit =
        runBlocking { suite.missingCollectionIsReported() }

    // --- Qdrant 1.19 -------------------------------------------------------------------------

    @Test
    public fun `a prefix filter is correct with and without the index that serves it`(): Unit =
        runBlocking { suite.prefixMatching() }

    @Test
    public fun `relevance feedback reranks the query it was given`(): Unit =
        runBlocking { suite.relevanceFeedbackReranks() }

    @Test
    public fun `four sliced scrolls read every point exactly once, repeatably`(): Unit =
        runBlocking { suite.slicedScrollPartitions() }

    @Test
    public fun `4-bit storage and a memory tier per component round-trip through getCollection`(): Unit =
        runBlocking { suite.memoryTiersRoundTrip() }

    @Test
    public fun `a collection's replication and payload placement can change after it exists`(): Unit =
        runBlocking { suite.collectionParamsChangeAfterCreation() }

    @Test
    public fun `a stemmed text index matches a word by its stem`(): Unit =
        runBlocking { suite.stemmedTextIndex() }

    @Test
    public fun `the quantization families a collection can be created with are accepted`(): Unit =
        runBlocking { suite.quantizationFamiliesAreAccepted() }

    // --- Qdrant 1.20 and 1.21 ----------------------------------------------------------------

    @Test
    public fun `a field scored by BM25 ranks the text that says most about the words asked for`(): Unit =
        runBlocking { suite.bm25RanksAPayloadField() }

    @Test
    public fun `8-bit and 16-bit turbo storage are kept, and answer`(): Unit =
        runBlocking { suite.turboStorageRoundTrips() }

    @Test
    public fun `a nested index matches one element of an array, not two halves of two`(): Unit =
        runBlocking { suite.nestedIndexMatchesWithinAnElement() }

    @Test
    public fun `the code tokenizer finds a word inside an identifier`(): Unit =
        runBlocking { suite.codeTokenizerSplitsIdentifiers() }

    @Test
    public fun `a substring filter is correct with and without an index`(): Unit =
        runBlocking { suite.substringMatching() }

    @Test
    public fun `a collection says when it was created and where its id tracker lives`(): Unit =
        runBlocking { suite.createdAtAndIdTracker() }

    @Test
    public fun `indexing algorithm, indexing effort and rescoring strategy are kept and can change`(): Unit =
        runBlocking { suite.indexingChoicesRoundTrip() }

    @Test
    public fun `a sparse query cut to its heaviest dimensions ignores the others`(): Unit =
        runBlocking { suite.maxSparseDimsKeepsTheHeaviest() }

    @Test
    public fun `a fused hit carries the score each prefetch gave it`(): Unit =
        runBlocking { suite.prefetchScoresComeBack() }

    @Test
    public fun `a weighted fusion by score follows its weights`(): Unit =
        runBlocking { suite.weightedFusionByScore() }

    @Test
    public fun `one failed search of a batch leaves the others their results`(): Unit =
        runBlocking { suite.oneFailedSearchLeavesTheOthers() }

    @Test
    public fun `a collection that requires a tenant filter refuses a search without one`(): Unit =
        runBlocking { suite.tenantFilterIsRequired() }

    // --- Conditions, options and settings --------------------------------------------------------

    @Test
    public fun `a conditional upsert leaves a point its condition does not hold for as it was`(): Unit =
        runBlocking { suite.conditionalUpsert() }

    @Test
    public fun `a conditional vector update leaves the other points as they were`(): Unit =
        runBlocking { suite.conditionalVectorUpdate() }

    @Test
    public fun `a read and a write take the consistency, ordering and time they are given`(): Unit =
        runBlocking { suite.requestOptionsAreAccepted() }

    @Test
    public fun `every setting a collection is created with can be read back`(): Unit =
        runBlocking { suite.everySettingReadsBack() }

    @Test
    public fun `a named vector can be added to a collection that exists, and removed`(): Unit =
        runBlocking { suite.namedVectorsComeAndGo() }

    @Test
    public fun `an ACORN search still answers only with what the filter allows`(): Unit =
        runBlocking { suite.acornKeepsTheFilter() }

    @Test
    public fun `a payload can be merged under a key, and one key replaced`(): Unit =
        runBlocking { suite.payloadUnderAKey() }

    @Test
    public fun `retrieve and search return only the named vectors asked for`(): Unit =
        runBlocking { suite.onlyTheVectorsAskedFor() }

    @Test
    public fun `groups come with the point of another collection they belong to`(): Unit =
        runBlocking { suite.groupsWithLookup() }

    @Test
    public fun `a deletion can be limited to one vector of the points a filter selects`(): Unit =
        runBlocking { suite.deleteVectorsByFilter() }

    @Test
    public fun `a server says which version it runs`(): Unit =
        runBlocking { suite.serverVersionIsReported() }

    @Test
    public fun `the conditions named as unindexed are the ones strict mode refuses`(): Unit =
        runBlocking { suite.indexGapsAgreeWithStrictMode() }

    @Test
    public fun `a prefix is served by an index built for prefixes, and a substring by none`(): Unit =
        runBlocking { suite.indexGapsOfPartialMatches() }

    @Test
    public fun `recall is measured against the exact search`(): Unit =
        runBlocking { suite.recallAgainstExact() }

    @Test
    public fun `a condition finds the same points whatever shape the payload has`(): Unit =
        runBlocking { suite.conditionsOnEveryShape() }

    @Test
    public fun `an ordered scroll and a facet are refused without an index that serves them`(): Unit =
        runBlocking { suite.someReadsNeedAnIndex() }

    @Test
    public fun `a point that is not there is not reported as a missing collection`(): Unit =
        runBlocking { suite.missingPointIsReportedAsSuch() }

    @Test
    public fun `a payload is read and changed by the path of a key`(): Unit =
        runBlocking { suite.payloadPaths() }

    @Test
    public fun `each distance reports its own score, and a threshold keeps what is better`(): Unit =
        runBlocking { suite.scoresOfEachDistance() }

    @Test
    public fun `a fusion scores by place or by score, as its formula says`(): Unit =
        runBlocking { suite.fusionScores() }

    @Test
    public fun `a point with a list under the group key is in every group it names`(): Unit =
        runBlocking { suite.groupsOfAList() }

    @Test
    public fun `a write that is refused leaves nothing of itself behind`(): Unit =
        runBlocking { suite.refusedWritesLeaveNothing() }

    @Test
    public fun `a uuid is one id however it is written`(): Unit =
        runBlocking { suite.uuidSpellings() }
}
