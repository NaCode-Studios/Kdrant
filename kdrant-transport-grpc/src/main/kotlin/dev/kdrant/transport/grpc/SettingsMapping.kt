@file:Suppress("DEPRECATION") // Qdrant 1.19 marks legacy fields deprecated; Kdrant keeps them source-compatible.

package dev.kdrant.transport.grpc

import dev.kdrant.model.HnswConfig
import dev.kdrant.model.IdTrackerParams
import dev.kdrant.model.IndexingAlgorithm
import dev.kdrant.model.IndexingEffort
import dev.kdrant.model.Memory
import dev.kdrant.model.OptimizersConfig
import dev.kdrant.model.RescoringStrategy
import dev.kdrant.model.ShardingMethod
import dev.kdrant.model.SparseIndexParams
import dev.kdrant.model.StrictModeConfig
import dev.kdrant.model.StrictModeMultivector
import dev.kdrant.model.StrictModeSparse
import dev.kdrant.model.VectorDatatype
import dev.kdrant.model.WalConfig
import qdrant.Collections

/**
 * The settings a collection is made of, in both directions: what a create or an update sends, and what
 * `getCollection` reads back.
 *
 * Every field is optional on both sides. An unset Kotlin `null` stays unset on the wire, so the server
 * applies its own default, and a field the server left out reads back as `null` rather than as a zero.
 */
internal object SettingsMapping {

    /**
     * A 64-bit unsigned count as the `Int` the model has. The server's own limits can be larger than an
     * `Int`, and the largest value there is then the honest answer: wrapping would report a negative one.
     */
    fun saturated(value: Long): Int = if (value < 0 || value > Int.MAX_VALUE) Int.MAX_VALUE else value.toInt()

    /** As [saturated], for a 32-bit unsigned count, which protobuf hands over as a signed `Int`. */
    private fun saturated(value: Int): Int = if (value < 0) Int.MAX_VALUE else value

    fun datatype(datatype: VectorDatatype): Collections.Datatype = when (datatype) {
        VectorDatatype.FLOAT32 -> Collections.Datatype.Float32
        VectorDatatype.UINT8 -> Collections.Datatype.Uint8
        VectorDatatype.FLOAT16 -> Collections.Datatype.Float16
        VectorDatatype.TURBO4 -> Collections.Datatype.Turbo4
        VectorDatatype.TURBO8 -> Collections.Datatype.Turbo8
        VectorDatatype.TURBO16 -> Collections.Datatype.Turbo16
        VectorDatatype.UNKNOWN -> RequestMapping.refuseUnknown("VectorDatatype")
    }

    fun datatypeToModel(datatype: Collections.Datatype): VectorDatatype? = when (datatype) {
        Collections.Datatype.Float32 -> VectorDatatype.FLOAT32
        Collections.Datatype.Uint8 -> VectorDatatype.UINT8
        Collections.Datatype.Float16 -> VectorDatatype.FLOAT16
        Collections.Datatype.Turbo4 -> VectorDatatype.TURBO4
        Collections.Datatype.Turbo8 -> VectorDatatype.TURBO8
        Collections.Datatype.Turbo16 -> VectorDatatype.TURBO16
        // Zero is protobuf for "not said", which is the server's default rather than an unknown type.
        Collections.Datatype.Default -> null
        else -> VectorDatatype.UNKNOWN
    }

    fun memoryToModel(memory: Collections.Memory): Memory = when (memory) {
        Collections.Memory.Cold -> Memory.COLD
        Collections.Memory.Cached -> Memory.CACHED
        Collections.Memory.Pinned -> Memory.PINNED
        else -> Memory.UNKNOWN
    }

    fun hnswConfig(config: HnswConfig): Collections.HnswConfigDiff =
        Collections.HnswConfigDiff.newBuilder().apply {
            config.m?.let { m = it.toLong() }
            config.efConstruct?.let { efConstruct = it.toLong() }
            config.fullScanThreshold?.let { fullScanThreshold = it.toLong() }
            config.maxIndexingThreads?.let { maxIndexingThreads = it.toLong() }
            config.onDisk?.let { onDisk = it }
            config.payloadM?.let { payloadM = it.toLong() }
            config.memory?.let { memory = RequestMapping.memory(it) }
            config.inlineStorage?.let { inlineStorage = it }
            config.indexingAlgorithm?.let { indexingAlgorithm = indexingAlgorithm(it) }
            config.indexingEffort?.let { indexingEffort = indexingEffort(it) }
        }.build()

    fun hnswConfigToModel(config: Collections.HnswConfigDiff): HnswConfig = HnswConfig(
        m = config.takeIf { it.hasM() }?.let { saturated(it.m) },
        efConstruct = config.takeIf { it.hasEfConstruct() }?.let { saturated(it.efConstruct) },
        fullScanThreshold = config.takeIf { it.hasFullScanThreshold() }?.let { saturated(it.fullScanThreshold) },
        maxIndexingThreads = config.takeIf { it.hasMaxIndexingThreads() }?.let { saturated(it.maxIndexingThreads) },
        onDisk = config.takeIf { it.hasOnDisk() }?.onDisk,
        payloadM = config.takeIf { it.hasPayloadM() }?.let { saturated(it.payloadM) },
        memory = config.takeIf { it.hasMemory() }?.memory?.let(::memoryToModel),
        inlineStorage = config.takeIf { it.hasInlineStorage() }?.inlineStorage,
        indexingAlgorithm = config.takeIf { it.hasIndexingAlgorithm() }?.let {
            when (it.indexingAlgorithm) {
                Collections.IndexingAlgorithm.IndexingAlgorithmAuto -> IndexingAlgorithm.AUTO
                Collections.IndexingAlgorithm.IndexingAlgorithmHnsw -> IndexingAlgorithm.HNSW
                else -> IndexingAlgorithm.UNKNOWN
            }
        },
        indexingEffort = config.takeIf { it.hasIndexingEffort() }?.let {
            when (it.indexingEffort) {
                Collections.IndexingEffort.IndexingEffortLow -> IndexingEffort.LOW
                Collections.IndexingEffort.IndexingEffortMedium -> IndexingEffort.MEDIUM
                Collections.IndexingEffort.IndexingEffortHigh -> IndexingEffort.HIGH
                Collections.IndexingEffort.IndexingEffortXHigh -> IndexingEffort.XHIGH
                else -> IndexingEffort.UNKNOWN
            }
        },
    )

    private fun indexingAlgorithm(algorithm: IndexingAlgorithm): Collections.IndexingAlgorithm = when (algorithm) {
        IndexingAlgorithm.AUTO -> Collections.IndexingAlgorithm.IndexingAlgorithmAuto
        IndexingAlgorithm.HNSW -> Collections.IndexingAlgorithm.IndexingAlgorithmHnsw
        IndexingAlgorithm.UNKNOWN -> RequestMapping.refuseUnknown("IndexingAlgorithm")
    }

    private fun indexingEffort(effort: IndexingEffort): Collections.IndexingEffort = when (effort) {
        IndexingEffort.LOW -> Collections.IndexingEffort.IndexingEffortLow
        IndexingEffort.MEDIUM -> Collections.IndexingEffort.IndexingEffortMedium
        IndexingEffort.HIGH -> Collections.IndexingEffort.IndexingEffortHigh
        IndexingEffort.XHIGH -> Collections.IndexingEffort.IndexingEffortXHigh
        IndexingEffort.UNKNOWN -> RequestMapping.refuseUnknown("IndexingEffort")
    }

    fun optimizersConfig(config: OptimizersConfig): Collections.OptimizersConfigDiff =
        Collections.OptimizersConfigDiff.newBuilder().apply {
            config.deletedThreshold?.let { deletedThreshold = it }
            config.vacuumMinVectorNumber?.let { vacuumMinVectorNumber = it.toLong() }
            config.defaultSegmentNumber?.let { defaultSegmentNumber = it.toLong() }
            config.maxSegmentSize?.let { maxSegmentSize = it.toLong() }
            config.memmapThreshold?.let { memmapThreshold = it.toLong() }
            config.indexingThreshold?.let { indexingThreshold = it.toLong() }
            config.flushIntervalSec?.let { flushIntervalSec = it.toLong() }
            config.maxOptimizationThreads?.let { maxOptimizationThreads = optimizationThreads(it) }
            config.preventUnoptimized?.let { preventUnoptimized = it }
        }.build()

    private fun optimizationThreads(count: Int): Collections.MaxOptimizationThreads =
        Collections.MaxOptimizationThreads.newBuilder().apply {
            if (count == OptimizersConfig.AUTO_THREADS) {
                setting = Collections.MaxOptimizationThreads.Setting.Auto
            } else {
                value = count.toLong()
            }
        }.build()

    fun optimizersConfigToModel(config: Collections.OptimizersConfigDiff): OptimizersConfig = OptimizersConfig(
        defaultSegmentNumber = config.takeIf { it.hasDefaultSegmentNumber() }
            ?.let { saturated(it.defaultSegmentNumber) },
        indexingThreshold = config.takeIf { it.hasIndexingThreshold() }?.let { saturated(it.indexingThreshold) },
        memmapThreshold = config.takeIf { it.hasMemmapThreshold() }?.let { saturated(it.memmapThreshold) },
        flushIntervalSec = config.takeIf { it.hasFlushIntervalSec() }?.let { saturated(it.flushIntervalSec) },
        maxOptimizationThreads = config.takeIf { it.hasMaxOptimizationThreads() }?.maxOptimizationThreads?.let {
            when (it.variantCase) {
                Collections.MaxOptimizationThreads.VariantCase.VALUE -> saturated(it.value)
                Collections.MaxOptimizationThreads.VariantCase.SETTING -> OptimizersConfig.AUTO_THREADS
                Collections.MaxOptimizationThreads.VariantCase.VARIANT_NOT_SET, null -> null
            }
        },
        deletedThreshold = config.takeIf { it.hasDeletedThreshold() }?.deletedThreshold,
        vacuumMinVectorNumber = config.takeIf { it.hasVacuumMinVectorNumber() }
            ?.let { saturated(it.vacuumMinVectorNumber) },
        maxSegmentSize = config.takeIf { it.hasMaxSegmentSize() }?.let { saturated(it.maxSegmentSize) },
        preventUnoptimized = config.takeIf { it.hasPreventUnoptimized() }?.preventUnoptimized,
    )

    fun walConfig(config: WalConfig): Collections.WalConfigDiff =
        Collections.WalConfigDiff.newBuilder().apply {
            config.capacityMb?.let { walCapacityMb = it.toLong() }
            config.segmentsAhead?.let { walSegmentsAhead = it.toLong() }
            config.retainClosed?.let { walRetainClosed = it.toLong() }
        }.build()

    fun walConfigToModel(config: Collections.WalConfigDiff): WalConfig = WalConfig(
        capacityMb = config.takeIf { it.hasWalCapacityMb() }?.let { saturated(it.walCapacityMb) },
        segmentsAhead = config.takeIf { it.hasWalSegmentsAhead() }?.let { saturated(it.walSegmentsAhead) },
        retainClosed = config.takeIf { it.hasWalRetainClosed() }?.let { saturated(it.walRetainClosed) },
    )

    fun sparseIndex(params: SparseIndexParams): Collections.SparseIndexConfig =
        Collections.SparseIndexConfig.newBuilder().apply {
            params.fullScanThreshold?.let { fullScanThreshold = it.toLong() }
            params.onDisk?.let { onDisk = it }
            params.datatype?.let { datatype = datatype(it) }
            params.memory?.let { memory = RequestMapping.memory(it) }
        }.build()

    fun sparseIndexToModel(config: Collections.SparseIndexConfig): SparseIndexParams = SparseIndexParams(
        fullScanThreshold = config.takeIf { it.hasFullScanThreshold() }?.let { saturated(it.fullScanThreshold) },
        onDisk = config.takeIf { it.hasOnDisk() }?.onDisk,
        datatype = config.takeIf { it.hasDatatype() }?.datatype?.let(::datatypeToModel),
        memory = config.takeIf { it.hasMemory() }?.memory?.let(::memoryToModel),
    )

    fun idTracker(params: IdTrackerParams): Collections.IdTrackerParams =
        Collections.IdTrackerParams.newBuilder().apply {
            params.memory?.let { memory = RequestMapping.memory(it) }
        }.build()

    fun idTrackerToModel(params: Collections.IdTrackerParams): IdTrackerParams =
        IdTrackerParams(memory = params.takeIf { it.hasMemory() }?.memory?.let(::memoryToModel))

    fun shardingMethod(method: ShardingMethod): Collections.ShardingMethod = when (method) {
        ShardingMethod.AUTO -> Collections.ShardingMethod.Auto
        ShardingMethod.CUSTOM -> Collections.ShardingMethod.Custom
        ShardingMethod.UNKNOWN -> RequestMapping.refuseUnknown("ShardingMethod")
    }

    fun shardingMethodToModel(method: Collections.ShardingMethod): ShardingMethod = when (method) {
        Collections.ShardingMethod.Auto -> ShardingMethod.AUTO
        Collections.ShardingMethod.Custom -> ShardingMethod.CUSTOM
        else -> ShardingMethod.UNKNOWN
    }

    fun rescoringStrategy(strategy: RescoringStrategy): Collections.RescoringStrategy = when (strategy) {
        RescoringStrategy.AUTO -> Collections.RescoringStrategy.RescoringAuto
        RescoringStrategy.BY_SEGMENT -> Collections.RescoringStrategy.RescoringBySegment
        RescoringStrategy.BY_SHARD -> Collections.RescoringStrategy.RescoringByShard
        RescoringStrategy.UNKNOWN -> RequestMapping.refuseUnknown("RescoringStrategy")
    }

    fun rescoringStrategyToModel(strategy: Collections.RescoringStrategy): RescoringStrategy = when (strategy) {
        Collections.RescoringStrategy.RescoringAuto -> RescoringStrategy.AUTO
        Collections.RescoringStrategy.RescoringBySegment -> RescoringStrategy.BY_SEGMENT
        Collections.RescoringStrategy.RescoringByShard -> RescoringStrategy.BY_SHARD
        else -> RescoringStrategy.UNKNOWN
    }

    /**
     * A limit the caller did not set stays unset here rather than being sent as a zero, which for a rate
     * limit would mean "no requests per minute".
     */
    fun strictModeConfig(config: StrictModeConfig): Collections.StrictModeConfig =
        Collections.StrictModeConfig.newBuilder().apply {
            config.enabled?.let { enabled = it }
            config.maxQueryLimit?.let { maxQueryLimit = it }
            config.maxTimeout?.let { maxTimeout = it }
            config.unindexedFilteringRetrieve?.let { unindexedFilteringRetrieve = it }
            config.unindexedFilteringUpdate?.let { unindexedFilteringUpdate = it }
            config.searchMaxHnswEf?.let { searchMaxHnswEf = it }
            config.searchAllowExact?.let { searchAllowExact = it }
            config.upsertMaxBatchSize?.let { upsertMaxBatchsize = it.toLong() }
            config.searchMaxBatchSize?.let { searchMaxBatchsize = it.toLong() }
            config.readRateLimit?.let { readRateLimit = it }
            config.writeRateLimit?.let { writeRateLimit = it }
            config.maxPointsCount?.let { maxPointsCount = it }
            config.filterMaxConditions?.let { filterMaxConditions = it.toLong() }
            // Qdrant 1.19 reserved the old per-collection disk ceiling in gRPC. Global quotas own
            // that policy now; retaining this model property keeps REST/older-server compatibility,
            // but it cannot be represented by the gRPC schema.
            config.maxResidentMemoryPercent?.let { maxResidentMemoryPercent = it }
            config.requireTenantFilter?.let { requireTenantFilter = it }
            config.searchMaxOversampling?.let { searchMaxOversampling = it.toFloat() }
            config.maxCollectionVectorSizeBytes?.let { maxCollectionVectorSizeBytes = it }
            config.maxCollectionPayloadSizeBytes?.let { maxCollectionPayloadSizeBytes = it }
            config.conditionMaxSize?.let { conditionMaxSize = it.toLong() }
            config.multivectorConfig?.let { multivectorConfig = strictMultivectors(it) }
            config.sparseConfig?.let { sparseConfig = strictSparse(it) }
            config.maxPayloadIndexCount?.let { maxPayloadIndexCount = it.toLong() }
        }.build()

    private fun strictMultivectors(limits: Map<String, StrictModeMultivector>) =
        Collections.StrictModeMultivectorConfig.newBuilder()
            .putAllMultivectorConfig(
                limits.mapValues { (_, limit) ->
                    Collections.StrictModeMultivector.newBuilder()
                        .apply { limit.maxVectors?.let { maxVectors = it.toLong() } }
                        .build()
                },
            )
            .build()

    private fun strictSparse(limits: Map<String, StrictModeSparse>) =
        Collections.StrictModeSparseConfig.newBuilder()
            .putAllSparseConfig(
                limits.mapValues { (_, limit) ->
                    Collections.StrictModeSparse.newBuilder()
                        .apply { limit.maxLength?.let { maxLength = it.toLong() } }
                        .build()
                },
            )
            .build()

    fun strictModeConfigToModel(config: Collections.StrictModeConfig): StrictModeConfig = StrictModeConfig(
        enabled = config.takeIf { it.hasEnabled() }?.enabled,
        maxQueryLimit = config.takeIf { it.hasMaxQueryLimit() }?.let { saturated(it.maxQueryLimit) },
        maxTimeout = config.takeIf { it.hasMaxTimeout() }?.let { saturated(it.maxTimeout) },
        unindexedFilteringRetrieve = config.takeIf { it.hasUnindexedFilteringRetrieve() }
            ?.unindexedFilteringRetrieve,
        unindexedFilteringUpdate = config.takeIf { it.hasUnindexedFilteringUpdate() }?.unindexedFilteringUpdate,
        searchMaxHnswEf = config.takeIf { it.hasSearchMaxHnswEf() }?.let { saturated(it.searchMaxHnswEf) },
        searchAllowExact = config.takeIf { it.hasSearchAllowExact() }?.searchAllowExact,
        upsertMaxBatchSize = config.takeIf { it.hasUpsertMaxBatchsize() }?.let { saturated(it.upsertMaxBatchsize) },
        searchMaxBatchSize = config.takeIf { it.hasSearchMaxBatchsize() }?.let { saturated(it.searchMaxBatchsize) },
        readRateLimit = config.takeIf { it.hasReadRateLimit() }?.let { saturated(it.readRateLimit) },
        writeRateLimit = config.takeIf { it.hasWriteRateLimit() }?.let { saturated(it.writeRateLimit) },
        maxPointsCount = config.takeIf { it.hasMaxPointsCount() }?.maxPointsCount,
        filterMaxConditions = config.takeIf { it.hasFilterMaxConditions() }
            ?.let { saturated(it.filterMaxConditions) },
        maxResidentMemoryPercent = config.takeIf { it.hasMaxResidentMemoryPercent() }?.maxResidentMemoryPercent,
        requireTenantFilter = config.takeIf { it.hasRequireTenantFilter() }?.requireTenantFilter,
        searchMaxOversampling = config.takeIf { it.hasSearchMaxOversampling() }?.searchMaxOversampling?.toDouble(),
        maxCollectionVectorSizeBytes = config.takeIf { it.hasMaxCollectionVectorSizeBytes() }
            ?.maxCollectionVectorSizeBytes,
        maxCollectionPayloadSizeBytes = config.takeIf { it.hasMaxCollectionPayloadSizeBytes() }
            ?.maxCollectionPayloadSizeBytes,
        conditionMaxSize = config.takeIf { it.hasConditionMaxSize() }?.let { saturated(it.conditionMaxSize) },
        multivectorConfig = config.takeIf { it.hasMultivectorConfig() }?.multivectorConfig?.multivectorConfigMap
            ?.mapValues { (_, limit) ->
                StrictModeMultivector(limit.takeIf { it.hasMaxVectors() }?.let { saturated(it.maxVectors) })
            },
        sparseConfig = config.takeIf { it.hasSparseConfig() }?.sparseConfig?.sparseConfigMap
            ?.mapValues { (_, limit) ->
                StrictModeSparse(limit.takeIf { it.hasMaxLength() }?.let { saturated(it.maxLength) })
            },
        maxPayloadIndexCount = config.takeIf { it.hasMaxPayloadIndexCount() }
            ?.let { saturated(it.maxPayloadIndexCount) },
    )
}
