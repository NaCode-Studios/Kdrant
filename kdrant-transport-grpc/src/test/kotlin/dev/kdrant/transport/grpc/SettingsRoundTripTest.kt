@file:Suppress("DEPRECATION") // The superseded flags are still sent and still read, so they are covered too.

package dev.kdrant.transport.grpc

import dev.kdrant.model.BinaryQuantizationEncoding
import dev.kdrant.model.BinaryQuantizationQueryEncoding
import dev.kdrant.model.CompressionRatio
import dev.kdrant.model.Distance
import dev.kdrant.model.HnswConfig
import dev.kdrant.model.IndexingAlgorithm
import dev.kdrant.model.IndexingEffort
import dev.kdrant.model.Memory
import dev.kdrant.model.Modifier
import dev.kdrant.model.OptimizersConfig
import dev.kdrant.model.PayloadIndexParams
import dev.kdrant.model.QuantizationConfig
import dev.kdrant.model.ReplicaState
import dev.kdrant.model.RescoringStrategy
import dev.kdrant.model.ShardingMethod
import dev.kdrant.model.SnowballLanguage
import dev.kdrant.model.StemmingAlgorithm
import dev.kdrant.model.StopwordLanguage
import dev.kdrant.model.Stopwords
import dev.kdrant.model.StrictModeConfig
import dev.kdrant.model.StrictModeMultivector
import dev.kdrant.model.StrictModeSparse
import dev.kdrant.model.TextScoring
import dev.kdrant.model.Tokenizer
import dev.kdrant.model.TurboQuantBitSize
import dev.kdrant.model.VectorDatatype
import dev.kdrant.model.VectorsConfig
import dev.kdrant.model.WalConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import qdrant.Collections

/**
 * Each setting goes out through one function and comes back through another, written by hand and apart
 * from each other. A field forgotten in either half is a setting that silently is not there, so here both
 * halves are run on the same value and it has to survive.
 */
class SettingsRoundTripTest {

    private fun <E : Enum<E>> List<E>.known(): List<E> = filter { it.name != "UNKNOWN" }

    @Test
    fun `every quantization survives`() {
        val configs = buildList {
            for (memory in listOf(null) + Memory.entries.known()) {
                add(QuantizationConfig.Scalar(quantile = 0.5f, memory = memory))
                add(QuantizationConfig.Binary(memory = memory))
                add(QuantizationConfig.Product(CompressionRatio.X4, memory = memory))
                add(QuantizationConfig.Turbo(TurboQuantBitSize.BITS_4, memory = memory))
            }
            add(QuantizationConfig.Scalar(alwaysRam = true))
            BinaryQuantizationEncoding.entries.known().forEach { add(QuantizationConfig.Binary(encoding = it)) }
            BinaryQuantizationQueryEncoding.entries.known()
                .forEach { add(QuantizationConfig.Binary(queryEncoding = it)) }
            CompressionRatio.entries.known().forEach { add(QuantizationConfig.Product(it)) }
            TurboQuantBitSize.entries.known().forEach { add(QuantizationConfig.Turbo(it)) }
        }
        configs.forEach { assertEquals(it, QuantizationMapping.toModel(QuantizationMapping.toProto(it))) }
    }

    @Test
    fun `every index setting survives`() {
        val configs = buildList {
            add(
                HnswConfig(
                    m = 16,
                    efConstruct = 100,
                    fullScanThreshold = 10_000,
                    maxIndexingThreads = 2,
                    onDisk = true,
                    payloadM = 8,
                    memory = Memory.COLD,
                    inlineStorage = true,
                ),
            )
            IndexingAlgorithm.entries.known().forEach { add(HnswConfig(indexingAlgorithm = it)) }
            IndexingEffort.entries.known().forEach { add(HnswConfig(indexingEffort = it)) }
        }
        configs.forEach { assertEquals(it, SettingsMapping.hnswConfigToModel(SettingsMapping.hnswConfig(it))) }
    }

    @Test
    fun `optimizer, log, sharding and rescoring settings survive`() {
        val optimizers = OptimizersConfig(
            defaultSegmentNumber = 2,
            indexingThreshold = 20_000,
            memmapThreshold = 50_000,
            flushIntervalSec = 5,
            maxOptimizationThreads = 2,
            deletedThreshold = 0.5,
            vacuumMinVectorNumber = 1_000,
            maxSegmentSize = 200_000,
            preventUnoptimized = true,
        )
        assertEquals(
            optimizers,
            SettingsMapping.optimizersConfigToModel(SettingsMapping.optimizersConfig(optimizers)),
        )
        val wal = WalConfig(capacityMb = 32, segmentsAhead = 1, retainClosed = 2)
        assertEquals(wal, SettingsMapping.walConfigToModel(SettingsMapping.walConfig(wal)))
        ShardingMethod.entries.known().forEach {
            assertEquals(it, SettingsMapping.shardingMethodToModel(SettingsMapping.shardingMethod(it)))
        }
        RescoringStrategy.entries.known().forEach {
            assertEquals(it, SettingsMapping.rescoringStrategyToModel(SettingsMapping.rescoringStrategy(it)))
        }
        VectorDatatype.entries.known().forEach {
            assertEquals(it, SettingsMapping.datatypeToModel(SettingsMapping.datatype(it)))
        }
        ReplicaState.entries.known().forEach {
            assertEquals(it, CollectionMapping.replicaState(CollectionMapping.replicaState(it)))
        }
    }

    @Test
    fun `every strict mode limit survives`() {
        val strict = StrictModeConfig(
            enabled = true,
            maxQueryLimit = 100,
            maxTimeout = 10,
            unindexedFilteringRetrieve = false,
            unindexedFilteringUpdate = false,
            searchMaxHnswEf = 256,
            searchAllowExact = false,
            upsertMaxBatchSize = 1_000,
            searchMaxBatchSize = 32,
            readRateLimit = 600,
            writeRateLimit = 500,
            maxPointsCount = 1_000_000,
            filterMaxConditions = 16,
            requireTenantFilter = true,
            searchMaxOversampling = 4.0,
            maxCollectionVectorSizeBytes = 1_000_000_000,
            maxCollectionPayloadSizeBytes = 2_000_000_000,
            conditionMaxSize = 1_000,
            multivectorConfig = mapOf("tokens" to StrictModeMultivector(maxVectors = 128)),
            sparseConfig = mapOf("bm25" to StrictModeSparse(maxLength = 256)),
            maxPayloadIndexCount = 32,
        )
        assertEquals(strict, SettingsMapping.strictModeConfigToModel(SettingsMapping.strictModeConfig(strict)))
    }

    @Test
    fun `every payload index survives with what it was built with`() {
        val memory = Memory.CACHED
        val indexes = buildList {
            add(PayloadIndexParams.Keyword(isTenant = true, prefix = true, memory = memory, nested = "a[]"))
            add(PayloadIndexParams.Integer(lookup = true, range = false, isPrincipal = true, nested = "a[]"))
            add(PayloadIndexParams.Float(isPrincipal = true, memory = memory, enableHnsw = false, nested = "a[]"))
            add(PayloadIndexParams.Geo(memory = memory, enableHnsw = false, nested = "a[]"))
            add(PayloadIndexParams.Bool(memory = memory, enableHnsw = false, nested = "a[]"))
            add(PayloadIndexParams.Datetime(isPrincipal = true, memory = memory, nested = "a[]"))
            add(PayloadIndexParams.Uuid(isTenant = true, memory = memory, nested = "a[]"))
            add(
                PayloadIndexParams.Text(
                    tokenizer = Tokenizer.WORD,
                    minTokenLen = 2,
                    maxTokenLen = 20,
                    lowercase = true,
                    phraseMatching = true,
                    asciiFolding = true,
                    stemmer = StemmingAlgorithm.Snowball(SnowballLanguage.ITALIAN),
                    stopwords = Stopwords(listOf(StopwordLanguage.ITALIAN), listOf("lorem")),
                    scoring = TextScoring.BM25,
                    nested = "a[]",
                ),
            )
            add(PayloadIndexParams.Text(tokenizer = Tokenizer.WORD, stemmer = StemmingAlgorithm.Disabled))
            Tokenizer.entries.known().forEach { add(PayloadIndexParams.Text(tokenizer = it)) }
        }
        indexes.forEach { assertEquals(it, IndexMapping.toModel(IndexMapping.toProto(it))) }
    }

    /** The number no value has yet stands for whatever the next Qdrant adds. */
    @Test
    fun `values this client does not know do not cost the rest of the collection`() {
        val vectors = Collections.VectorParams.newBuilder()
            .setSize(4)
            .setDistanceValue(NEWER)
            .setDatatypeValue(NEWER)
            .setMemoryValue(NEWER)
        val sparse = Collections.SparseVectorParams.newBuilder().setModifierValue(NEWER).build()
        val params = Collections.CollectionParams.newBuilder()
            .setVectorsConfig(Collections.VectorsConfig.newBuilder().setParams(vectors))
            .setSparseVectorsConfig(Collections.SparseVectorConfig.newBuilder().putMap("terms", sparse))
            .setShardingMethodValue(NEWER)
        val hnsw = Collections.HnswConfigDiff.newBuilder().setM(8).setIndexingEffortValue(NEWER)

        val info = CollectionMapping.collectionInfo(
            Collections.CollectionInfo.newBuilder()
                .setPointsCount(7)
                .setConfig(Collections.CollectionConfig.newBuilder().setParams(params).setHnswConfig(hnsw))
                .build(),
        )

        assertEquals(7L, info.pointsCount)
        val read = assertInstanceOf(VectorsConfig.Single::class.java, info.config?.params?.vectors).params
        assertEquals(4L, read.size)
        assertEquals(Distance.UNKNOWN, read.distance)
        assertEquals(VectorDatatype.UNKNOWN, read.datatype)
        assertEquals(Memory.UNKNOWN, read.memory)
        assertEquals(Modifier.UNKNOWN, info.config?.params?.sparseVectors?.get("terms")?.modifier)
        assertEquals(ShardingMethod.UNKNOWN, info.config?.params?.shardingMethod)
        assertEquals(8, info.config?.hnswConfig?.m)
        assertEquals(IndexingEffort.UNKNOWN, info.config?.hnswConfig?.indexingEffort)
    }

    @Test
    fun `a value only read is refused by name when it is sent back`() {
        val refusal = assertThrows<IllegalArgumentException> { SettingsMapping.datatype(VectorDatatype.UNKNOWN) }
        assertTrue("VectorDatatype.UNKNOWN" in refusal.message.orEmpty(), refusal.message)
    }

    private companion object {
        const val NEWER = 99
    }
}
