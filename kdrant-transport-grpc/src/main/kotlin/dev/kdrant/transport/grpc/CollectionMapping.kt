@file:Suppress("DEPRECATION") // Qdrant 1.19 marks legacy fields deprecated; Kdrant keeps them source-compatible.

package dev.kdrant.transport.grpc

import com.google.protobuf.Timestamp
import dev.kdrant.model.AliasOperation
import dev.kdrant.model.ClusterOperation
import dev.kdrant.model.CollectionConfig
import dev.kdrant.model.CollectionInfo
import dev.kdrant.model.CollectionParams
import dev.kdrant.model.CollectionParamsDiff
import dev.kdrant.model.CollectionStatus
import dev.kdrant.model.CollectionWarning
import dev.kdrant.model.CreateCollectionRequest
import dev.kdrant.model.Distance
import dev.kdrant.model.Modifier
import dev.kdrant.model.MultiVectorComparator
import dev.kdrant.model.MultiVectorConfig
import dev.kdrant.model.NamedVectorConfig
import dev.kdrant.model.OptimizerStatus
import dev.kdrant.model.PayloadIndexInfo
import dev.kdrant.model.PayloadSchemaType
import dev.kdrant.model.PayloadStorageParams
import dev.kdrant.model.ReplicaState
import dev.kdrant.model.ShardTransferMethod
import dev.kdrant.model.SnapshotDescription
import dev.kdrant.model.SparseVectorParams
import dev.kdrant.model.UpdateCollectionRequest
import dev.kdrant.model.UpdateQueueInfo
import dev.kdrant.model.VectorParams
import dev.kdrant.model.VectorParamsDiff
import dev.kdrant.model.VectorsConfig
import qdrant.Collections
import qdrant.Points
import qdrant.SnapshotsService
import java.time.Instant

/**
 * Collection configuration and the read-back of it.
 *
 * The asymmetry worth knowing about: `CreateCollection` takes whole config messages, while
 * `UpdateCollection` takes `*Diff` messages of the same shape. Kdrant's models are already diffs —
 * every field is nullable and an unset field means "leave it alone" — so the two directions differ
 * only in which protobuf type they build, not in what they read.
 *
 * The settings themselves are in [SettingsMapping], [QuantizationMapping] and [IndexMapping].
 */
internal object CollectionMapping {

    fun createCollection(
        name: String,
        request: CreateCollectionRequest,
        timeout: Long?,
    ): Collections.CreateCollection =
        Collections.CreateCollection.newBuilder().apply {
            collectionName = name
            timeout?.let { this.timeout = it }
            request.vectors?.let { vectorsConfig = vectorsConfig(it) }
            request.sparseVectors?.let { sparseVectorsConfig = sparseVectorConfig(it) }
            request.hnswConfig?.let { hnswConfig = SettingsMapping.hnswConfig(it) }
            request.onDiskPayload?.let { onDiskPayload = it }
            request.payload?.let { payload = payloadStorage(it) }
            request.shardNumber?.let { shardNumber = it }
            request.replicationFactor?.let { replicationFactor = it }
            request.optimizersConfig?.let { optimizersConfig = SettingsMapping.optimizersConfig(it) }
            request.quantizationConfig?.let { quantizationConfig = QuantizationMapping.toProto(it) }
            request.strictModeConfig?.let { strictModeConfig = SettingsMapping.strictModeConfig(it) }
            request.shardingMethod?.let { shardingMethod = SettingsMapping.shardingMethod(it) }
            request.writeConsistencyFactor?.let { writeConsistencyFactor = it }
            request.walConfig?.let { walConfig = SettingsMapping.walConfig(it) }
            request.metadata?.let { putAllMetadata(PayloadMapping.toProto(it)) }
            request.idTracker?.let { idTracker = SettingsMapping.idTracker(it) }
            request.rescoringStrategy?.let { rescoringStrategy = SettingsMapping.rescoringStrategy(it) }
        }.build()

    fun updateCollection(
        name: String,
        request: UpdateCollectionRequest,
        timeout: Long?,
    ): Collections.UpdateCollection =
        Collections.UpdateCollection.newBuilder().apply {
            collectionName = name
            timeout?.let { this.timeout = it }
            request.optimizersConfig?.let { optimizersConfig = SettingsMapping.optimizersConfig(it) }
            request.hnswConfig?.let { hnswConfig = SettingsMapping.hnswConfig(it) }
            request.quantizationConfig?.let { quantizationConfig = QuantizationMapping.toDiff(it) }
            request.strictModeConfig?.let { strictModeConfig = SettingsMapping.strictModeConfig(it) }
            request.params?.let { params = collectionParamsDiff(it) }
            request.vectors?.let { vectorsConfig = vectorsConfigDiff(it) }
            request.sparseVectors?.let { sparseVectorsConfig = sparseVectorConfig(it) }
            request.metadata?.let { putAllMetadata(PayloadMapping.toProto(it)) }
            request.rescoringStrategy?.let { rescoringStrategy = SettingsMapping.rescoringStrategy(it) }
        }.build()

    /** The unnamed vector, which the model and REST call `""`, has a variant of its own here. */
    private fun vectorsConfigDiff(vectors: Map<String, VectorParamsDiff>): Collections.VectorsConfigDiff =
        Collections.VectorsConfigDiff.newBuilder().apply {
            val unnamed = vectors[""]
            if (unnamed != null && vectors.size == 1) {
                params = vectorParamsDiff(unnamed)
            } else {
                paramsMap = Collections.VectorParamsDiffMap.newBuilder()
                    .putAllMap(vectors.mapValues { (_, diff) -> vectorParamsDiff(diff) })
                    .build()
            }
        }.build()

    private fun vectorParamsDiff(diff: VectorParamsDiff): Collections.VectorParamsDiff =
        Collections.VectorParamsDiff.newBuilder().apply {
            diff.hnswConfig?.let { hnswConfig = SettingsMapping.hnswConfig(it) }
            diff.quantizationConfig?.let { quantizationConfig = QuantizationMapping.toDiff(it) }
            diff.onDisk?.let { onDisk = it }
            diff.memory?.let { memory = RequestMapping.memory(it) }
        }.build()

    private fun collectionParamsDiff(diff: CollectionParamsDiff): Collections.CollectionParamsDiff =
        Collections.CollectionParamsDiff.newBuilder().apply {
            diff.replicationFactor?.let { replicationFactor = it }
            diff.writeConsistencyFactor?.let { writeConsistencyFactor = it }
            diff.readFanOutFactor?.let { readFanOutFactor = it }
            diff.readFanOutDelayMs?.let { readFanOutDelayMs = it }
            diff.onDiskPayload?.let { onDiskPayload = it }
            diff.payload?.memory?.let {
                payload = Collections.PayloadStorageParams.newBuilder()
                    .setMemory(RequestMapping.memory(it))
                    .build()
            }
            diff.idTracker?.let { idTracker = SettingsMapping.idTracker(it) }
        }.build()

    fun collectionInfo(info: Collections.CollectionInfo): CollectionInfo = CollectionInfo(
        status = status(info.status),
        pointsCount = info.takeIf { it.hasPointsCount() }?.pointsCount,
        indexedVectorsCount = info.takeIf { it.hasIndexedVectorsCount() }?.indexedVectorsCount,
        segmentsCount = info.segmentsCount.toInt(),
        config = if (info.hasConfig()) collectionConfig(info.config) else null,
        payloadSchema = info.payloadSchemaMap.mapValues { (_, schema) -> payloadIndexInfo(schema) },
        optimizerStatus = info.takeIf { it.hasOptimizerStatus() }?.optimizerStatus?.let {
            OptimizerStatus(ok = it.ok, error = it.error.takeIf { _ -> !it.ok })
        },
        warnings = info.warningsList.map { CollectionWarning(it.message) },
        updateQueue = info.takeIf { it.hasUpdateQueue() }?.updateQueue?.let { queue ->
            UpdateQueueInfo(queue.length, queue.takeIf { it.hasDeferredPoints() }?.deferredPoints)
        },
        createdAt = info.takeIf { it.hasCreatedAt() }?.createdAt?.let(::timestamp),
    )

    /** The wire carries an instant; the model carries the RFC 3339 text REST returns. */
    private fun timestamp(value: Timestamp): String =
        Instant.ofEpochSecond(value.seconds, value.nanos.toLong()).toString()

    fun snapshotDescription(description: SnapshotsService.SnapshotDescription): SnapshotDescription =
        SnapshotDescription(
            name = description.name,
            creationTime = description.takeIf { it.hasCreationTime() }?.creationTime?.let(::timestamp),
            size = description.size,
            checksum = description.takeIf { it.hasChecksum() }?.checksum,
        )

    fun payloadSchemaType(type: PayloadSchemaType): Collections.PayloadSchemaType = when (type) {
        PayloadSchemaType.KEYWORD -> Collections.PayloadSchemaType.Keyword
        PayloadSchemaType.INTEGER -> Collections.PayloadSchemaType.Integer
        PayloadSchemaType.FLOAT -> Collections.PayloadSchemaType.Float
        PayloadSchemaType.GEO -> Collections.PayloadSchemaType.Geo
        PayloadSchemaType.TEXT -> Collections.PayloadSchemaType.Text
        PayloadSchemaType.BOOL -> Collections.PayloadSchemaType.Bool
        PayloadSchemaType.DATETIME -> Collections.PayloadSchemaType.Datetime
        PayloadSchemaType.UUID -> Collections.PayloadSchemaType.Uuid
    }

    fun aliasOperation(operation: AliasOperation): Collections.AliasOperations =
        Collections.AliasOperations.newBuilder().apply {
            when (operation) {
                is AliasOperation.Create -> createAlias = Collections.CreateAlias.newBuilder()
                    .setCollectionName(operation.collectionName)
                    .setAliasName(operation.aliasName)
                    .build()
                is AliasOperation.Delete -> deleteAlias = Collections.DeleteAlias.newBuilder()
                    .setAliasName(operation.aliasName)
                    .build()
                is AliasOperation.Rename -> renameAlias = Collections.RenameAlias.newBuilder()
                    .setOldAliasName(operation.oldAliasName)
                    .setNewAliasName(operation.newAliasName)
                    .build()
            }
        }.build()

    /** [timeout] is in seconds, as everywhere else on the seam. */
    fun clusterSetup(
        name: String,
        operation: ClusterOperation,
        timeout: Long?,
    ): Collections.UpdateCollectionClusterSetupRequest =
        Collections.UpdateCollectionClusterSetupRequest.newBuilder().apply {
            collectionName = name
            timeout?.let { this.timeout = it }
            when (operation) {
                is ClusterOperation.MoveShard -> moveShard = moveShard(operation)
                is ClusterOperation.ReplicateShard -> replicateShard = replicateShard(operation)
                is ClusterOperation.AbortTransfer -> abortTransfer = Collections.AbortShardTransfer.newBuilder()
                    .setShardId(operation.shardId)
                    .setFromPeerId(operation.fromPeerId)
                    .setToPeerId(operation.toPeerId)
                    .build()
                is ClusterOperation.RestartTransfer -> restartTransfer = Collections.RestartTransfer.newBuilder()
                    .setShardId(operation.shardId)
                    .setFromPeerId(operation.fromPeerId)
                    .setToPeerId(operation.toPeerId)
                    .setMethod(transferMethod(operation.method))
                    .build()
                is ClusterOperation.DropReplica -> dropReplica = Collections.Replica.newBuilder()
                    .setShardId(operation.shardId)
                    .setPeerId(operation.peerId)
                    .build()
                is ClusterOperation.ReplicatePoints -> replicatePoints = replicatePoints(operation)
                is ClusterOperation.StartResharding, ClusterOperation.AbortResharding ->
                    throw UnsupportedOperationException(
                        "resharding has no gRPC equivalent: Qdrant serves it over HTTP only. Use the REST " +
                            "engine (kdrant-transport-rest) for it.",
                    )
            }
        }.build()

    private fun moveShard(operation: ClusterOperation.MoveShard): Collections.MoveShard =
        Collections.MoveShard.newBuilder().apply {
            shardId = operation.shardId
            fromPeerId = operation.fromPeerId
            toPeerId = operation.toPeerId
            operation.method?.let { method = transferMethod(it) }
        }.build()

    private fun replicateShard(operation: ClusterOperation.ReplicateShard): Collections.ReplicateShard =
        Collections.ReplicateShard.newBuilder().apply {
            shardId = operation.shardId
            fromPeerId = operation.fromPeerId
            toPeerId = operation.toPeerId
            operation.method?.let { method = transferMethod(it) }
        }.build()

    private fun replicatePoints(operation: ClusterOperation.ReplicatePoints): Collections.ReplicatePoints =
        Collections.ReplicatePoints.newBuilder().apply {
            fromShardKey = RequestMapping.shardKey(operation.fromShardKey)
            toShardKey = RequestMapping.shardKey(operation.toShardKey)
            operation.filter?.let { filter = FilterMapping.toProto(it) }
        }.build()

    private fun transferMethod(method: ShardTransferMethod): Collections.ShardTransferMethod = when (method) {
        ShardTransferMethod.STREAM_RECORDS -> Collections.ShardTransferMethod.StreamRecords
        ShardTransferMethod.SNAPSHOT -> Collections.ShardTransferMethod.Snapshot
        ShardTransferMethod.WAL_DELTA -> Collections.ShardTransferMethod.WalDelta
        ShardTransferMethod.RESHARDING_STREAM_RECORDS -> Collections.ShardTransferMethod.ReshardingStreamRecords
        ShardTransferMethod.UNKNOWN -> RequestMapping.refuseUnknown("ShardTransferMethod")
    }

    fun denseVector(config: NamedVectorConfig.Dense): Points.DenseVectorCreationConfig =
        Points.DenseVectorCreationConfig.newBuilder().apply {
            size = config.size
            distance = distance(config.distance)
            config.multivectorConfig?.let { multivectorConfig = multiVectorConfig(it) }
            config.datatype?.let { datatype = SettingsMapping.datatype(it) }
        }.build()

    fun sparseVector(config: NamedVectorConfig.Sparse): Points.SparseVectorCreationConfig =
        Points.SparseVectorCreationConfig.newBuilder().apply {
            config.modifier?.let { modifier = modifier(it) }
            config.datatype?.let { datatype = SettingsMapping.datatype(it) }
        }.build()

    fun replicaState(state: ReplicaState): Collections.ReplicaState = when (state) {
        ReplicaState.ACTIVE -> Collections.ReplicaState.Active
        ReplicaState.DEAD -> Collections.ReplicaState.Dead
        ReplicaState.PARTIAL -> Collections.ReplicaState.Partial
        ReplicaState.INITIALIZING -> Collections.ReplicaState.Initializing
        ReplicaState.LISTENER -> Collections.ReplicaState.Listener
        ReplicaState.PARTIAL_SNAPSHOT -> Collections.ReplicaState.PartialSnapshot
        ReplicaState.RECOVERY -> Collections.ReplicaState.Recovery
        ReplicaState.RESHARDING -> Collections.ReplicaState.Resharding
        ReplicaState.RESHARDING_SCALE_DOWN -> Collections.ReplicaState.ReshardingScaleDown
        ReplicaState.ACTIVE_READ -> Collections.ReplicaState.ActiveRead
        ReplicaState.MANUAL_RECOVERY -> Collections.ReplicaState.ManualRecovery
        ReplicaState.UNKNOWN -> RequestMapping.refuseUnknown("ReplicaState")
    }

    fun replicaState(state: Collections.ReplicaState): ReplicaState = when (state) {
        Collections.ReplicaState.Active -> ReplicaState.ACTIVE
        Collections.ReplicaState.Dead -> ReplicaState.DEAD
        Collections.ReplicaState.Partial -> ReplicaState.PARTIAL
        Collections.ReplicaState.Initializing -> ReplicaState.INITIALIZING
        Collections.ReplicaState.Listener -> ReplicaState.LISTENER
        Collections.ReplicaState.PartialSnapshot -> ReplicaState.PARTIAL_SNAPSHOT
        Collections.ReplicaState.Recovery -> ReplicaState.RECOVERY
        Collections.ReplicaState.Resharding -> ReplicaState.RESHARDING
        Collections.ReplicaState.ReshardingScaleDown -> ReplicaState.RESHARDING_SCALE_DOWN
        Collections.ReplicaState.ActiveRead -> ReplicaState.ACTIVE_READ
        Collections.ReplicaState.ManualRecovery -> ReplicaState.MANUAL_RECOVERY
        // A state a newer Qdrant added. The model already decodes an unrecognized state to UNKNOWN
        // rather than failing the whole cluster-info response; the same tolerance applies here.
        else -> ReplicaState.UNKNOWN
    }

    private fun collectionConfig(config: Collections.CollectionConfig): CollectionConfig = CollectionConfig(
        params = if (config.hasParams()) collectionParams(config.params) else null,
        hnswConfig = config.takeIf { it.hasHnswConfig() }?.hnswConfig?.let(SettingsMapping::hnswConfigToModel),
        optimizersConfig = config.takeIf { it.hasOptimizerConfig() }?.optimizerConfig
            ?.let(SettingsMapping::optimizersConfigToModel),
        walConfig = config.takeIf { it.hasWalConfig() }?.walConfig?.let(SettingsMapping::walConfigToModel),
        quantizationConfig = config.takeIf { it.hasQuantizationConfig() }?.quantizationConfig
            ?.let(QuantizationMapping::toModel),
        strictModeConfig = config.takeIf { it.hasStrictModeConfig() }?.strictModeConfig
            ?.let(SettingsMapping::strictModeConfigToModel),
        metadata = config.metadataMap.takeIf { it.isNotEmpty() }?.let(PayloadMapping::toJson),
        rescoringStrategy = config.takeIf { it.hasRescoringStrategy() }?.rescoringStrategy
            ?.let(SettingsMapping::rescoringStrategyToModel),
    )

    private fun collectionParams(params: Collections.CollectionParams): CollectionParams = CollectionParams(
        vectors = if (params.hasVectorsConfig()) vectorsConfigToModel(params.vectorsConfig) else null,
        sparseVectors = params.takeIf { it.hasSparseVectorsConfig() }
            ?.sparseVectorsConfig
            ?.mapMap
            ?.mapValues { (_, value) -> sparseVectorParamsToModel(value) },
        shardNumber = params.shardNumber,
        replicationFactor = params.takeIf { it.hasReplicationFactor() }?.replicationFactor,
        writeConsistencyFactor = params.takeIf { it.hasWriteConsistencyFactor() }?.writeConsistencyFactor,
        onDiskPayload = params.onDiskPayload,
        payload = params.takeIf { it.hasPayload() }?.payload?.let(::payloadStorageToModel),
        shardingMethod = params.takeIf { it.hasShardingMethod() }?.shardingMethod
            ?.let(SettingsMapping::shardingMethodToModel),
        readFanOutFactor = params.takeIf { it.hasReadFanOutFactor() }?.readFanOutFactor,
        readFanOutDelayMs = params.takeIf { it.hasReadFanOutDelayMs() }?.readFanOutDelayMs,
        idTracker = params.takeIf { it.hasIdTracker() }?.idTracker?.let(SettingsMapping::idTrackerToModel),
    )

    private fun payloadStorage(params: PayloadStorageParams): Collections.PayloadStorageParams =
        Collections.PayloadStorageParams.newBuilder().apply {
            params.memory?.let { memory = RequestMapping.memory(it) }
        }.build()

    private fun payloadStorageToModel(params: Collections.PayloadStorageParams): PayloadStorageParams =
        PayloadStorageParams(
            memory = params.takeIf { it.hasMemory() }?.memory?.let(SettingsMapping::memoryToModel),
        )

    /**
     * The index type is kept as its wire string rather than as the enum, matching the REST engine: an
     * index type a newer Qdrant adds decodes to a name this client does not know instead of failing
     * the whole `getCollection` response.
     */
    private fun payloadIndexInfo(schema: Collections.PayloadSchemaInfo): PayloadIndexInfo = PayloadIndexInfo(
        dataType = schema.dataType.name.lowercase().takeUnless { it == "unknowntype" },
        points = schema.takeIf { it.hasPoints() }?.points,
        params = schema.takeIf { it.hasParams() }?.params?.let(IndexMapping::toModel),
    )

    private fun status(status: Collections.CollectionStatus): CollectionStatus = when (status) {
        Collections.CollectionStatus.Green -> CollectionStatus.GREEN
        Collections.CollectionStatus.Yellow -> CollectionStatus.YELLOW
        Collections.CollectionStatus.Red -> CollectionStatus.RED
        Collections.CollectionStatus.Grey -> CollectionStatus.GREY
        else -> CollectionStatus.UNKNOWN
    }

    private fun vectorsConfig(config: VectorsConfig): Collections.VectorsConfig =
        Collections.VectorsConfig.newBuilder().apply {
            when (config) {
                is VectorsConfig.Single -> params = vectorParams(config.params)
                is VectorsConfig.Named -> paramsMap = Collections.VectorParamsMap.newBuilder()
                    .putAllMap(config.vectors.mapValues { (_, params) -> vectorParams(params) })
                    .build()
            }
        }.build()

    private fun vectorsConfigToModel(config: Collections.VectorsConfig): VectorsConfig? =
        when (config.configCase) {
            Collections.VectorsConfig.ConfigCase.PARAMS -> VectorsConfig.Single(vectorParamsToModel(config.params))
            Collections.VectorsConfig.ConfigCase.PARAMS_MAP -> VectorsConfig.Named(
                config.paramsMap.mapMap.mapValues { (_, params) -> vectorParamsToModel(params) },
            )
            Collections.VectorsConfig.ConfigCase.CONFIG_NOT_SET, null -> null
        }

    private fun vectorParams(params: VectorParams): Collections.VectorParams =
        Collections.VectorParams.newBuilder().apply {
            size = params.size
            distance = distance(params.distance)
            params.onDisk?.let { onDisk = it }
            params.datatype?.let { datatype = SettingsMapping.datatype(it) }
            params.hnswConfig?.let { hnswConfig = SettingsMapping.hnswConfig(it) }
            params.multivectorConfig?.let { multivectorConfig = multiVectorConfig(it) }
            params.memory?.let { memory = RequestMapping.memory(it) }
            params.quantizationConfig?.let { quantizationConfig = QuantizationMapping.toProto(it) }
        }.build()

    private fun vectorParamsToModel(params: Collections.VectorParams): VectorParams = VectorParams(
        size = params.size,
        distance = distanceToModel(params.distance),
        onDisk = params.takeIf { it.hasOnDisk() }?.onDisk,
        datatype = params.takeIf { it.hasDatatype() }?.datatype?.let(SettingsMapping::datatypeToModel),
        hnswConfig = params.takeIf { it.hasHnswConfig() }?.hnswConfig?.let(SettingsMapping::hnswConfigToModel),
        multivectorConfig = params.takeIf { it.hasMultivectorConfig() }?.let {
            MultiVectorConfig(
                when (it.multivectorConfig.comparator) {
                    Collections.MultiVectorComparator.MaxSim -> MultiVectorComparator.MAX_SIM
                    else -> MultiVectorComparator.UNKNOWN
                },
            )
        },
        memory = params.takeIf { it.hasMemory() }?.memory?.let(SettingsMapping::memoryToModel),
        quantizationConfig = params.takeIf { it.hasQuantizationConfig() }?.quantizationConfig
            ?.let(QuantizationMapping::toModel),
    )

    private fun sparseVectorConfig(vectors: Map<String, SparseVectorParams>): Collections.SparseVectorConfig =
        Collections.SparseVectorConfig.newBuilder()
            .putAllMap(
                vectors.mapValues { (_, params) ->
                    Collections.SparseVectorParams.newBuilder().apply {
                        params.modifier?.let { modifier = modifier(it) }
                        params.index?.let { index = SettingsMapping.sparseIndex(it) }
                    }.build()
                },
            )
            .build()

    private fun sparseVectorParamsToModel(params: Collections.SparseVectorParams): SparseVectorParams =
        SparseVectorParams(
            modifier = params.takeIf { it.hasModifier() }?.modifier?.let {
                when (it) {
                    Collections.Modifier.None -> Modifier.NONE
                    Collections.Modifier.Idf -> Modifier.IDF
                    else -> Modifier.UNKNOWN
                }
            },
            index = params.takeIf { it.hasIndex() }?.index?.let(SettingsMapping::sparseIndexToModel),
        )

    private fun modifier(modifier: Modifier): Collections.Modifier = when (modifier) {
        Modifier.NONE -> Collections.Modifier.None
        Modifier.IDF -> Collections.Modifier.Idf
        Modifier.UNKNOWN -> RequestMapping.refuseUnknown("Modifier")
    }

    private fun multiVectorConfig(config: MultiVectorConfig): Collections.MultiVectorConfig =
        Collections.MultiVectorConfig.newBuilder()
            .setComparator(
                when (config.comparator) {
                    MultiVectorComparator.MAX_SIM -> Collections.MultiVectorComparator.MaxSim
                    MultiVectorComparator.UNKNOWN -> RequestMapping.refuseUnknown("MultiVectorComparator")
                },
            )
            .build()

    private fun distance(distance: Distance): Collections.Distance = when (distance) {
        Distance.COSINE -> Collections.Distance.Cosine
        Distance.DOT -> Collections.Distance.Dot
        Distance.EUCLID -> Collections.Distance.Euclid
        Distance.MANHATTAN -> Collections.Distance.Manhattan
        Distance.UNKNOWN -> RequestMapping.refuseUnknown("Distance")
    }

    private fun distanceToModel(distance: Collections.Distance): Distance = when (distance) {
        Collections.Distance.Cosine -> Distance.COSINE
        Collections.Distance.Dot -> Distance.DOT
        Collections.Distance.Euclid -> Distance.EUCLID
        Collections.Distance.Manhattan -> Distance.MANHATTAN
        // The field is a read-back of a collection someone else made, so a metric this client does not
        // know is reported as unknown. Naming a known one here would be a wrong answer about how the
        // collection scores.
        else -> Distance.UNKNOWN
    }
}
