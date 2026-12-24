package dev.kdrant.dsl

import dev.kdrant.KdrantDsl
import dev.kdrant.model.CollectionParamsDiff
import dev.kdrant.model.CreateCollectionRequest
import dev.kdrant.model.Distance
import dev.kdrant.model.HnswConfig
import dev.kdrant.model.IdTrackerParams
import dev.kdrant.model.Memory
import dev.kdrant.model.Modifier
import dev.kdrant.model.MultiVectorComparator
import dev.kdrant.model.MultiVectorConfig
import dev.kdrant.model.OptimizersConfig
import dev.kdrant.model.PayloadStorageParams
import dev.kdrant.model.QuantizationConfig
import dev.kdrant.model.RescoringStrategy
import dev.kdrant.model.ShardingMethod
import dev.kdrant.model.SparseIndexParams
import dev.kdrant.model.SparseVectorParams
import dev.kdrant.model.StrictModeConfig
import dev.kdrant.model.UpdateCollectionRequest
import dev.kdrant.model.VectorDatatype
import dev.kdrant.model.VectorParams
import dev.kdrant.model.VectorParamsDiff
import dev.kdrant.model.VectorsConfig
import dev.kdrant.model.WalConfig
import kotlinx.serialization.json.JsonObject

/** DSL for `createCollection`. Configure exactly one of a single vector or one-or-more named vectors. */
@KdrantDsl
public class CreateCollectionBuilder {

    private var singleVector: VectorParams? = null
    private val namedVectors: MutableMap<String, VectorParams> = linkedMapOf()
    private val sparseVectors: MutableMap<String, SparseVectorParams> = linkedMapOf()

    /** Store payloads on disk instead of RAM. */
    public var onDiskPayload: Boolean? = null

    /** Memory placement of payload values. Overrides [onDiskPayload] when both are set. */
    public var payloadMemory: Memory? = null

    /** Collection-wide HNSW index tuning. */
    public var hnswConfig: HnswConfig? = null

    /** Number of shards to split the collection into. */
    public var shardNumber: Int? = null

    /** How many replicas of each shard to keep. */
    public var replicationFactor: Int? = null

    /** Optimizer tuning. */
    public var optimizers: OptimizersConfig? = null

    /** Vector quantization, to shrink the collection's memory footprint. */
    public var quantization: QuantizationConfig? = null

    /** Server-enforced limits on what this collection will accept. See [StrictModeConfig]. */
    public var strictMode: StrictModeConfig? = null

    /**
     * How points are assigned to shards. [ShardingMethod.CUSTOM] is what lets
     * [createShardKey][dev.kdrant.QdrantClient.createShardKey] work, and it can only be chosen here.
     */
    public var shardingMethod: ShardingMethod? = null

    /** Replicas that have to acknowledge a write for it to count. */
    public var writeConsistencyFactor: Int? = null

    /** Write-ahead log settings, which can only be chosen here. */
    public var wal: WalConfig? = null

    /** The application's own notes about the collection, returned by `getCollection`. */
    public var metadata: JsonObject? = null

    /** Memory placement of the id tracker. Qdrant 1.19.2 and later. */
    public var idTrackerMemory: Memory? = null

    /** How a quantized search splits its rescoring. Qdrant 1.21 and later. */
    public var rescoringStrategy: RescoringStrategy? = null

    /** Configure a single anonymous vector. Mutually exclusive with [namedVector]. */
    public fun vector(configure: VectorParamsBuilder.() -> Unit) {
        singleVector = VectorParamsBuilder().apply(configure).build()
    }

    /** Add a named vector. Repeatable. Mutually exclusive with [vector]. */
    public fun namedVector(name: String, configure: VectorParamsBuilder.() -> Unit) {
        namedVectors[name] = VectorParamsBuilder().apply(configure).build()
    }

    /** Add a named sparse vector. Repeatable; may coexist with dense/named vectors (hybrid search). */
    public fun sparseVector(name: String, configure: SparseVectorParamsBuilder.() -> Unit = {}) {
        sparseVectors[name] = SparseVectorParamsBuilder().apply(configure).build()
    }

    internal fun build(): CreateCollectionRequest {
        val single = singleVector
        require(single == null || namedVectors.isEmpty()) {
            "Use either vector { } (a single anonymous vector) or namedVector(...), not both"
        }
        val vectors: VectorsConfig? = when {
            single != null -> VectorsConfig.Single(single)
            namedVectors.isNotEmpty() -> VectorsConfig.Named(namedVectors.toMap())
            else -> null
        }
        require(vectors != null || sparseVectors.isNotEmpty()) {
            "A collection needs at least one vector: call vector { }, namedVector(...), or sparseVector(...)"
        }
        shardNumber?.let { require(it > 0) { "shardNumber must be > 0, was $it" } }
        replicationFactor?.let { require(it > 0) { "replicationFactor must be > 0, was $it" } }
        return CreateCollectionRequest(
            vectors = vectors,
            sparseVectors = sparseVectors.takeIf { it.isNotEmpty() },
            hnswConfig = hnswConfig,
            onDiskPayload = onDiskPayload,
            payload = payloadMemory?.let(::PayloadStorageParams),
            shardNumber = shardNumber,
            replicationFactor = replicationFactor,
            optimizersConfig = optimizers,
            quantizationConfig = quantization,
            strictModeConfig = strictMode,
            shardingMethod = shardingMethod,
            writeConsistencyFactor = writeConsistencyFactor,
            walConfig = wal,
            metadata = metadata,
            idTracker = idTrackerMemory?.let(::IdTrackerParams),
            rescoringStrategy = rescoringStrategy,
        )
    }
}

/** DSL for `updateCollection`. All fields optional; omitted ones keep the collection's current value. */
@KdrantDsl
public class UpdateCollectionBuilder {
    /** Optimizer tuning. */
    public var optimizers: OptimizersConfig? = null

    /** HNSW index tuning. */
    public var hnsw: HnswConfig? = null

    /** Vector quantization. */
    public var quantization: QuantizationConfig? = null

    /** Server-enforced limits on what this collection will accept. See [StrictModeConfig]. */
    public var strictMode: StrictModeConfig? = null

    /** Replicas the cluster maintains per shard. */
    public var replicationFactor: Int? = null

    /** Replicas that have to acknowledge a write for it to count. */
    public var writeConsistencyFactor: Int? = null

    /** Extra remote nodes every read is also sent to, answering with the first response back. */
    public var readFanOutFactor: Int? = null

    /**
     * Memory placement of payload values.
     *
     * This is the reason the update request grew `params`: placement could be chosen at creation and not
     * changed, so moving a collection from `cold` to `cached` meant recreating it.
     */
    public var payloadMemory: Memory? = null

    /** How long a read waits before it is also sent to another replica, in milliseconds. */
    public var readFanOutDelayMs: Long? = null

    /** Memory placement of the id tracker. Qdrant 1.19.2 and later. */
    public var idTrackerMemory: Memory? = null

    /** Notes to merge into the collection's metadata. A key set to JSON `null` is removed. */
    public var metadata: JsonObject? = null

    /** How a quantized search splits its rescoring. Qdrant 1.21 and later. */
    public var rescoringStrategy: RescoringStrategy? = null

    private val vectors: MutableMap<String, VectorParamsDiff> = linkedMapOf()
    private val sparseVectors: MutableMap<String, SparseVectorParams> = linkedMapOf()

    /** Change the settings of the collection's single anonymous vector. */
    public fun vector(configure: VectorParamsDiffBuilder.() -> Unit) {
        vectors[""] = VectorParamsDiffBuilder().apply(configure).build()
    }

    /** Change the settings of the vector called [name]. Repeatable. */
    public fun namedVector(name: String, configure: VectorParamsDiffBuilder.() -> Unit) {
        vectors[name] = VectorParamsDiffBuilder().apply(configure).build()
    }

    /** Change the settings of the sparse vector called [name]. Repeatable. */
    public fun sparseVector(name: String, configure: SparseVectorParamsBuilder.() -> Unit) {
        sparseVectors[name] = SparseVectorParamsBuilder().apply(configure).build()
    }

    internal fun build(): UpdateCollectionRequest = UpdateCollectionRequest(
        optimizersConfig = optimizers,
        hnswConfig = hnsw,
        quantizationConfig = quantization,
        strictModeConfig = strictMode,
        // Omitted entirely when nothing asked for it: Qdrant leaves a field out of the diff unchanged,
        // and sending an empty object would be a request to change nothing that still takes the lock.
        params = collectionParams(),
        vectors = vectors.takeIf { it.isNotEmpty() },
        sparseVectors = sparseVectors.takeIf { it.isNotEmpty() },
        metadata = metadata,
        rescoringStrategy = rescoringStrategy,
    )

    private fun collectionParams(): CollectionParamsDiff? {
        val asked = listOf(
            replicationFactor,
            writeConsistencyFactor,
            readFanOutFactor,
            readFanOutDelayMs,
            payloadMemory,
            idTrackerMemory,
        )
        if (asked.all { it == null }) return null
        return CollectionParamsDiff(
            replicationFactor = replicationFactor,
            writeConsistencyFactor = writeConsistencyFactor,
            readFanOutFactor = readFanOutFactor,
            readFanOutDelayMs = readFanOutDelayMs,
            payload = payloadMemory?.let(::PayloadStorageParams),
            idTracker = idTrackerMemory?.let(::IdTrackerParams),
        )
    }
}

/** DSL for a single vector's parameters. */
@KdrantDsl
public class VectorParamsBuilder {
    /** Vector dimensionality. Required. */
    public var size: Long? = null

    /** Distance metric used for search. Required. */
    public var distance: Distance? = null

    /** Store this vector on disk instead of RAM. */
    public var onDisk: Boolean? = null

    /** Memory placement of original vector storage. Overrides [onDisk] when both are set. */
    public var memory: Memory? = null

    /** Element storage datatype (defaults to float32). */
    public var datatype: VectorDatatype? = null

    /** Per-vector HNSW index tuning. */
    public var hnswConfig: HnswConfig? = null

    /** Enable multi-vector (late-interaction / ColBERT) storage with this comparator. */
    public var multivector: MultiVectorComparator? = null

    /** Quantization of this vector, overriding the collection's. */
    public var quantization: QuantizationConfig? = null

    internal fun build(): VectorParams {
        val size = requireNotNull(size) { "vector 'size' is required" }
        val distance = requireNotNull(distance) { "vector 'distance' is required" }
        require(size > 0) { "vector 'size' must be > 0, was $size" }
        return VectorParams(
            size = size,
            distance = distance,
            onDisk = onDisk,
            datatype = datatype,
            hnswConfig = hnswConfig,
            multivectorConfig = multivector?.let(::MultiVectorConfig),
            memory = memory,
            quantizationConfig = quantization,
        )
    }
}

/** DSL for the settings of a vector that can change after it exists. Omitted ones keep their value. */
@KdrantDsl
public class VectorParamsDiffBuilder {
    /** Per-vector HNSW index tuning. */
    public var hnswConfig: HnswConfig? = null

    /** Quantization of this vector. [QuantizationConfig.Disabled] removes it. */
    public var quantization: QuantizationConfig? = null

    /** Serve this vector from disk. */
    public var onDisk: Boolean? = null

    /** Memory placement of the original vectors. Overrides [onDisk] when both are set. */
    public var memory: Memory? = null

    internal fun build(): VectorParamsDiff = VectorParamsDiff(
        hnswConfig = hnswConfig,
        quantizationConfig = quantization,
        onDisk = onDisk,
        memory = memory,
    )
}

/** DSL for a sparse vector's parameters. */
@KdrantDsl
public class SparseVectorParamsBuilder {
    /** Query-time value modification (e.g. [Modifier.IDF] for BM25-style scoring). */
    public var modifier: Modifier? = null

    /** How the inverted index is stored. */
    public var index: SparseIndexParams? = null

    internal fun build(): SparseVectorParams = SparseVectorParams(modifier, index)
}
