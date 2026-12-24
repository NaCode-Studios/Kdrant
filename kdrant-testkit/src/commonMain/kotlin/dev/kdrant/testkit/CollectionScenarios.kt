@file:Suppress("LongMethod") // Lists of scenarios. There is no logic in them to take apart.

package dev.kdrant.testkit

import dev.kdrant.dsl.PayloadIndexBuilder
import dev.kdrant.dsl.payloadOf
import dev.kdrant.model.BinaryQuantizationEncoding
import dev.kdrant.model.BinaryQuantizationQueryEncoding
import dev.kdrant.model.CompressionRatio
import dev.kdrant.model.Distance
import dev.kdrant.model.HnswConfig
import dev.kdrant.model.IndexingAlgorithm
import dev.kdrant.model.IndexingEffort
import dev.kdrant.model.Memory
import dev.kdrant.model.Modifier
import dev.kdrant.model.MultiVectorComparator
import dev.kdrant.model.MultiVectorConfig
import dev.kdrant.model.NamedVectorConfig
import dev.kdrant.model.OptimizersConfig
import dev.kdrant.model.PayloadSchemaType
import dev.kdrant.model.QuantizationConfig
import dev.kdrant.model.RequestOptions
import dev.kdrant.model.RescoringStrategy
import dev.kdrant.model.ShardingMethod
import dev.kdrant.model.SnowballLanguage
import dev.kdrant.model.SparseIndexParams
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
import dev.kdrant.model.WalConfig
import kotlin.enums.EnumEntries
import kotlin.time.Duration.Companion.seconds

/** The values a caller can send: all but the one that stands for "newer than this client". */
internal fun <E : Enum<E>> EnumEntries<E>.sendable(): List<E> = filter { it.name != "UNKNOWN" }

private val everyHnswSetting = HnswConfig(
    m = 16,
    efConstruct = 100,
    fullScanThreshold = 10_000,
    maxIndexingThreads = 2,
    payloadM = 16,
    memory = Memory.CACHED,
    inlineStorage = true,
    indexingAlgorithm = IndexingAlgorithm.HNSW,
    indexingEffort = IndexingEffort.HIGH,
)

private val everyOptimizerSetting = OptimizersConfig(
    defaultSegmentNumber = 2,
    indexingThreshold = 20_000,
    memmapThreshold = 50_000,
    flushIntervalSec = 5,
    maxOptimizationThreads = 2,
    deletedThreshold = 0.2,
    vacuumMinVectorNumber = 1_000,
    maxSegmentSize = 200_000,
    preventUnoptimized = true,
)

private val everyStrictModeSetting = StrictModeConfig(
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
    writeRateLimit = 600,
    maxPointsCount = 1_000_000,
    filterMaxConditions = 16,
    requireTenantFilter = true,
    searchMaxOversampling = 4.0,
    maxCollectionVectorSizeBytes = 1_000_000_000,
    maxCollectionPayloadSizeBytes = 1_000_000_000,
    conditionMaxSize = 1_000,
    multivectorConfig = mapOf("tokens" to StrictModeMultivector(maxVectors = 128)),
    sparseConfig = mapOf("bm25" to StrictModeSparse(maxLength = 256)),
    maxPayloadIndexCount = 32,
)

/** Every setting a collection takes when it is created or changed, and the choices inside each one. */
internal fun MutableList<RequestScenario>.collectionSettings() {
    scenario("createCollectionWithEverySetting") { c ->
        c.withOptions(RequestOptions(timeout = 30.seconds)).createCollection("docs") {
            namedVector("title") {
                size = 768
                distance = Distance.DOT
                hnswConfig = everyHnswSetting
                quantization = QuantizationConfig.Turbo(TurboQuantBitSize.BITS_8, memory = Memory.PINNED)
            }
            namedVector("tokens") {
                size = 128
                distance = Distance.COSINE
                multivector = MultiVectorComparator.MAX_SIM
            }
            sparseVector("bm25") {
                modifier = Modifier.IDF
                index = SparseIndexParams(
                    fullScanThreshold = 1_000,
                    datatype = VectorDatatype.UINT8,
                    memory = Memory.CACHED,
                )
            }
            hnswConfig = everyHnswSetting
            optimizers = everyOptimizerSetting
            strictMode = everyStrictModeSetting
            shardNumber = 2
            shardingMethod = ShardingMethod.CUSTOM
            replicationFactor = 2
            writeConsistencyFactor = 1
            wal = WalConfig(capacityMb = 32, segmentsAhead = 1, retainClosed = 1)
            metadata = payloadOf("owner" to "search", "tiers" to listOf(1, 2.5, null), "eu" to mapOf("on" to true))
            idTrackerMemory = Memory.CACHED
            rescoringStrategy = RescoringStrategy.BY_SHARD
        }
    }
    scenario("updateCollectionWithEverySetting") { c ->
        c.withOptions(RequestOptions(timeout = 30.seconds)).updateCollection("docs") {
            hnsw = everyHnswSetting
            optimizers = everyOptimizerSetting
            strictMode = everyStrictModeSetting
            metadata = payloadOf("owner" to "search")
            readFanOutDelayMs = 50
            idTrackerMemory = Memory.PINNED
            rescoringStrategy = RescoringStrategy.AUTO
            namedVector("title") {
                hnswConfig = everyHnswSetting
                quantization = QuantizationConfig.Disabled
                memory = Memory.COLD
            }
            sparseVector("bm25") { modifier = Modifier.NONE }
        }
    }
    scenario("updateUnnamedVector") { c -> c.updateCollection("docs") { vector { memory = Memory.PINNED } } }
    scenario("letTheServerCountOptimizationThreads") { c ->
        c.updateCollection("docs") {
            optimizers = OptimizersConfig(maxOptimizationThreads = OptimizersConfig.AUTO_THREADS)
        }
    }
    ShardingMethod.entries.sendable().forEach { method ->
        scenario("shardingMethod $method") { c ->
            c.createCollection("docs") { sparseVector("bm25"); shardingMethod = method }
        }
    }
    RescoringStrategy.entries.sendable().forEach { strategy ->
        scenario("rescoringStrategy $strategy") { c -> c.updateCollection("docs") { rescoringStrategy = strategy } }
    }
    IndexingAlgorithm.entries.sendable().forEach { algorithm ->
        scenario("indexingAlgorithm $algorithm") { c ->
            c.updateCollection("docs") { hnsw = HnswConfig(indexingAlgorithm = algorithm) }
        }
    }
    IndexingEffort.entries.sendable().forEach { effort ->
        scenario("indexingEffort $effort") { c ->
            c.updateCollection("docs") { hnsw = HnswConfig(indexingEffort = effort) }
        }
    }
    Distance.entries.sendable().forEach { metric ->
        scenario("distance $metric") { c -> c.createCollection("docs") { vector { size = 4; distance = metric } } }
    }
    VectorDatatype.entries.sendable().forEach { type ->
        scenario("datatype $type") { c ->
            c.createCollection("docs") { vector { size = 4; distance = Distance.DOT; datatype = type } }
        }
    }
    VectorDatatype.entries.sendable().forEach { type ->
        scenario("sparse index datatype $type") { c ->
            c.createCollection("docs") { sparseVector("bm25") { index = SparseIndexParams(datatype = type) } }
        }
    }
    quantizations().forEach { config ->
        scenario("create with $config") { c ->
            c.createCollection("docs") { sparseVector("bm25"); quantization = config }
        }
        scenario("update to $config") { c -> c.updateCollection("docs") { quantization = config } }
    }
    scenario("listCollections") { c -> c.listCollections() }
    scenario("getCollection") { c -> c.getCollection("docs") }
    scenario("collectionExists") { c -> c.collectionExists("docs") }
    scenario("deleteCollection") { c ->
        c.withOptions(RequestOptions(timeout = 5.seconds)).deleteCollection("docs")
    }
    namedVectors()
}

private fun quantizations(): List<QuantizationConfig> = buildList {
    add(QuantizationConfig.Scalar(quantile = 0.99f, memory = Memory.PINNED))
    BinaryQuantizationEncoding.entries.sendable().forEach { add(QuantizationConfig.Binary(encoding = it)) }
    BinaryQuantizationQueryEncoding.entries.sendable().forEach {
        add(QuantizationConfig.Binary(memory = Memory.PINNED, queryEncoding = it))
    }
    CompressionRatio.entries.sendable().forEach { add(QuantizationConfig.Product(it)) }
    TurboQuantBitSize.entries.sendable().forEach { add(QuantizationConfig.Turbo(it, memory = Memory.CACHED)) }
}

/** Vectors that arrive after the collection does. */
private fun MutableList<RequestScenario>.namedVectors() {
    scenario("createNamedVectorDense") { c ->
        c.withOptions(everyOption).createNamedVector(
            "docs",
            "title_v2",
            NamedVectorConfig.Dense(
                size = 1_024,
                distance = Distance.COSINE,
                multivectorConfig = MultiVectorConfig(MultiVectorComparator.MAX_SIM),
                datatype = VectorDatatype.FLOAT16,
            ),
            wait = true,
        )
    }
    VectorDatatype.entries.sendable().forEach { type ->
        scenario("createNamedVectorSparse $type") { c ->
            c.createNamedVector("docs", "bm25", NamedVectorConfig.Sparse(Modifier.IDF, type))
        }
    }
    scenario("deleteNamedVector") { c ->
        c.withOptions(everyOption).deleteNamedVector("docs", "title_v1", wait = true)
    }
}

/** A payload index of every type, with everything that type can be told. */
internal fun MutableList<RequestScenario>.payloadIndexes() {
    PayloadSchemaType.entries.forEach { type ->
        scenario("createPayloadIndex $type") { c ->
            c.withOptions(everyOption).createPayloadIndex("docs", "field", type, wait = true)
        }
    }
    index("keyword") {
        keyword { isTenant = true; enableHnsw = true; memory = Memory.CACHED; nested = "authors" }
    }
    index("integer") {
        integer {
            lookup = true
            range = true
            isPrincipal = true
            enableHnsw = true
            memory = Memory.CACHED
            nested = "authors"
        }
    }
    index("float") { float { isPrincipal = true; enableHnsw = true; memory = Memory.CACHED; nested = "authors" } }
    index("geo") { geo { enableHnsw = true; memory = Memory.CACHED; nested = "authors" } }
    index("bool") { bool { enableHnsw = true; memory = Memory.CACHED; nested = "authors" } }
    index("datetime") {
        datetime { isPrincipal = true; enableHnsw = true; memory = Memory.CACHED; nested = "authors" }
    }
    index("uuid") { uuid { isTenant = true; enableHnsw = true; memory = Memory.CACHED; nested = "authors" } }
    index("text") {
        text {
            stopwords = Stopwords(StopwordLanguage.entries.toList(), custom = listOf("lorem"))
            scoring = TextScoring.BM25
            memory = Memory.CACHED
            nested = "chapters"
        }
    }
    index("text, unstemmed") { text { stemmer = StemmingAlgorithm.Disabled } }
    Tokenizer.entries.sendable().forEach { split -> index("text, $split") { text { tokenizer = split } } }
    SnowballLanguage.entries.forEach { language ->
        index("text, stemmed in $language") { text { stemmer = StemmingAlgorithm.Snowball(language) } }
    }
    scenario("deletePayloadIndex") { c ->
        c.withOptions(everyOption).deletePayloadIndex("docs", "field", wait = true)
    }
}

private fun MutableList<RequestScenario>.index(name: String, configure: PayloadIndexBuilder.() -> Unit) {
    scenario("createPayloadIndex of $name") { c -> c.createPayloadIndex("docs", "field", configure = configure) }
}
