package dev.kdrant.dsl

import dev.kdrant.KdrantDsl
import dev.kdrant.model.AcornSearchParams
import dev.kdrant.model.Bm25Options
import dev.kdrant.model.ContextPair
import dev.kdrant.model.Direction
import dev.kdrant.model.Expression
import dev.kdrant.model.FeedbackItem
import dev.kdrant.model.FeedbackStrategy
import dev.kdrant.model.Filter
import dev.kdrant.model.IdfParams
import dev.kdrant.model.InferenceInput
import dev.kdrant.model.LookupLocation
import dev.kdrant.model.Mmr
import dev.kdrant.model.PointId
import dev.kdrant.model.Prefetch
import dev.kdrant.model.QuantizationSearchParams
import dev.kdrant.model.QueryInterface
import dev.kdrant.model.RecommendStrategy
import dev.kdrant.model.SearchParams
import dev.kdrant.model.SearchRequest
import dev.kdrant.model.ShardKey
import dev.kdrant.model.VectorInput
import dev.kdrant.model.WithPayload
import dev.kdrant.model.WithVector
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * DSL for `search` (`/points/query`). Provide a [query] (vector, id, fusion, order-by, sample) and/or
 * one or more [prefetch] sub-requests, plus a positive [limit].
 */
@KdrantDsl
public class SearchBuilder {
    private var query: QueryInterface? = null
    private var mmr: Mmr? = null
    private var withVectors: WithVector? = null
    private var filter: Filter? = null
    private var params: SearchParams? = null
    private var prefetch: MutableList<Prefetch>? = null
    private var lookupFrom: LookupLocation? = null

    /** Maximum number of hits to return. */
    public var limit: Int = 10

    /** Number of hits to skip (paging; costly for large offsets). */
    public var offset: Int? = null

    /** Name of the vector to search when the collection has named vectors. */
    public var using: String? = null

    /** Drop hits scoring below this threshold. */
    public var scoreThreshold: Double? = null

    /** Which payload to return (defaults to the server's behavior). */
    public var withPayload: WithPayload? = null

    /** Whether to return the stored vectors. */
    public var withVector: Boolean? = null

    /**
     * Return the score each prefetch gave a point, in [dev.kdrant.model.ScoredPoint.prefetch], which is
     * how to see what a fusion did. Qdrant 1.21 and later.
     */
    public var withPrefetchScores: Boolean? = null

    /** Search only the shards holding this key. `null` (default) searches every shard. */
    public var shardKey: ShardKey? = null

    /**
     * Stable token sent as `X-Qdrant-Route-Affinity`, so reads carrying the same one are served by the
     * same replica: a user id, a session id, a hashed api key. The thing that should be sticky is one
     * reader's session rather than the whole application, which is why this is per request and not on
     * the client.
     *
     * It is the light answer to read-your-own-writes. A write replicates asynchronously, so a read
     * issued straight after one can land on a replica that has not caught up, and the other lever
     * available is `wait = true` on the write, which blocks the writer to fix a reader.
     *
     * Qdrant 1.19 and later; an older server ignores the header. It is a hint rather than a guarantee:
     * the replica it pins to can go away, and the read is then served by another.
     */
    public var routeAffinity: String? = null

    /** Return only the stored vectors with these names. Overrides [withVector]. */
    public fun withVectors(vararg names: String) {
        withVectors = WithVector.Include(names.toList())
    }

    /** Search by an explicit dense query vector. */
    public fun query(values: List<Float>) { query = QueryInterface.Vector(values) }

    /** Search by an explicit dense query vector. */
    public fun query(vararg values: Float) { query = QueryInterface.VectorArray(values) }

    /** Search by the stored vector of an existing point (a "more like this" query). */
    public fun query(id: PointId) { query = QueryInterface.ById(id) }

    /** Search by a sparse query vector (set [using] to the sparse vector's name). */
    public fun querySparse(indices: List<Int>, values: List<Float>) {
        query = QueryInterface.Sparse(indices, values)
    }

    /** Search by a multi-vector / late-interaction (ColBERT) query. */
    public fun queryMulti(vectors: List<List<Float>>) { query = QueryInterface.MultiVector(vectors) }

    /** Set the query directly (e.g. a prebuilt [QueryInterface]). */
    public fun query(query: QueryInterface) { this.query = query }

    /**
     * Search by [text] the **server** embeds with [model], instead of by a vector the caller computed.
     * Needs a Qdrant with an inference provider configured. See [InferenceInput].
     */
    public fun queryDocument(text: String, model: String, options: Map<String, JsonElement>? = null) {
        query = QueryInterface.Inference(InferenceInput.Document(text, model, options))
    }

    /**
     * Search [field] by keyword: BM25 over its full-text index, which needs `scoring = TextScoring.BM25`.
     * Qdrant 1.20 and later. See [QueryInterface.Text].
     *
     * ```kotlin
     * search("docs") { queryText("connection reset", field = "body"); limit = 10 }
     * ```
     */
    public fun queryText(text: String, field: String, k: Float? = null, b: Float? = null) {
        query = QueryInterface.Text(text, k, b)
        using = field
    }

    /**
     * Search by [text] turned into a BM25 sparse vector by Qdrant itself, with no inference provider. Set
     * [using] to the sparse vector's name. See [Bm25Options].
     */
    public fun queryBm25(text: String, options: Bm25Options = Bm25Options()) {
        query = QueryInterface.Inference(InferenceInput.bm25(text, options))
    }

    /** Reciprocal Rank Fusion over the [prefetch] sources — hybrid search. */
    public fun rrf(k: Int? = null, weights: List<Float>? = null) {
        query = QueryInterface.Fusion.rrf(k, weights)
    }

    /** Distribution-Based Score Fusion over the [prefetch] sources. */
    public fun dbsf() { query = QueryInterface.Fusion.dbsf }

    /** Distribution-Based Score Fusion with one weight per [prefetch]. Qdrant 1.20.3 and later. */
    public fun dbsf(weights: List<Float>) { query = QueryInterface.Fusion.dbsf(weights) }

    /** Order points by a payload [key]. */
    public fun orderBy(key: String, direction: Direction? = null) {
        query = QueryInterface.OrderBy(key, direction)
    }

    /** Return a random sample of points. */
    public fun sample() { query = QueryInterface.Sample }

    /**
     * Rerank with Maximal Marginal Relevance, trading some relevance for variety. Applies to a vector
     * query and is rejected on any other kind, because MMR needs the query vector to measure
     * dissimilarity against.
     *
     * ```kotlin
     * qdrant.search("docs") { query(queryVector); mmr(diversity = 0.7f); limit = 10 }
     * ```
     *
     * @param diversity 0 favours relevance, 1 favours dissimilarity; Qdrant defaults to 0.5.
     * @param candidatesLimit how many candidates to rerank; the query's [limit] when null.
     */
    public fun mmr(diversity: Float? = null, candidatesLimit: Int? = null) {
        mmr = Mmr(diversity, candidatesLimit)
    }

    /**
     * Rescore the candidates with an arithmetic formula rather than by distance. Pair it with
     * [prefetch] to narrow the candidates first: a formula over the whole collection is a full scan.
     *
     * ```kotlin
     * search("products") {
     *     prefetch { query(queryVector); limit = 100 }
     *     formula(Expression.sum(Expression.score, Expression.key("popularity")))
     *     limit = 10
     * }
     * ```
     *
     * @param defaults values substituted for payload keys a candidate does not have; without an entry
     *   a missing key fails the query rather than counting as zero.
     */
    public fun formula(expression: Expression, defaults: Map<String, JsonPrimitive> = emptyMap()) {
        query = QueryInterface.Formula(expression, defaults)
    }

    /** Recommend points close to positive examples and far from negative ones. */
    public fun recommend(configure: RecommendBuilder.() -> Unit) {
        query = RecommendBuilder().apply(configure).build()
    }

    /** Guided (discovery) search: rank by a target, constrained by context example pairs. */
    public fun discover(configure: DiscoverBuilder.() -> Unit) {
        query = DiscoverBuilder().apply(configure).build()
    }

    /** Context search: steer results by positive/negative example pairs, without a target. */
    public fun context(configure: ContextBuilder.() -> Unit) {
        query = ContextBuilder().apply(configure).build()
    }

    /**
     * Rerank an original query from scored relevance feedback supplied by a downstream evaluator.
     *
     * The points named in the feedback are **not** returned. That suits the loop this exists in, where
     * the judged results have already been shown to whoever judged them, and it is not what "rerank"
     * suggests, so it is worth knowing before wiring this into a pager.
     */
    public fun relevanceFeedback(configure: RelevanceFeedbackBuilder.() -> Unit) {
        query = RelevanceFeedbackBuilder().apply(configure).build()
    }

    /** Restrict the search to points matching this filter. */
    public fun filter(configure: FilterBuilder.() -> Unit) {
        filter = FilterBuilder().apply(configure).build()
    }

    /** Restrict the search to points matching an already-built [Filter] — for filters produced by a translator. */
    public fun filter(filter: Filter) {
        this.filter = filter
    }

    /** Tune the accuracy/speed trade-off. */
    public fun params(configure: SearchParamsBuilder.() -> Unit) {
        params = SearchParamsBuilder().apply(configure).build()
    }

    /** Add a prefetch sub-request (repeatable; prefetches may nest for multi-stage retrieval). */
    public fun prefetch(configure: PrefetchBuilder.() -> Unit) {
        prefetch = (prefetch ?: mutableListOf()).apply { add(PrefetchBuilder().apply(configure).build()) }
    }

    /** Look up query-by-id vectors from another collection, in the shards holding [shardKey] if it is set. */
    public fun lookupFrom(collection: String, vector: String? = null, shardKey: ShardKey? = null) {
        lookupFrom = LookupLocation(collection, vector, shardKey)
    }

    /** Turns this into the exact search the indexed one stands in for, keeping its filter and its vector. */
    internal fun readExactly() {
        check(prefetch.isNullOrEmpty()) {
            "recall compares one search with its exact version, and a search with a prefetch has no such version"
        }
        params = (params ?: SearchParams()).copy(
            exact = true,
            indexedOnly = null,
            quantization = QuantizationSearchParams(ignore = true),
            acorn = null,
            maxSparseDims = null,
        )
    }

    internal fun build(): SearchRequest {
        val q = query
        val pf = prefetch
        require(q != null || !pf.isNullOrEmpty()) {
            "search requires a query (query(...), rrf(), orderBy(...), ...) or at least one prefetch { }"
        }
        when (q) {
            is QueryInterface.Vector ->
                require(q.values.isNotEmpty()) { "search requires a non-empty query vector" }
            is QueryInterface.VectorArray ->
                require(q.values.isNotEmpty()) { "search requires a non-empty query vector" }
            is QueryInterface.Sparse ->
                require(q.values.isNotEmpty() && q.indices.size == q.values.size) {
                    "a sparse query needs matching, non-empty indices and values"
                }
            else -> {}
        }
        require(limit > 0) { "search limit must be > 0, was $limit" }
        val reranked = mmr?.let {
            require(q is VectorInput) {
                "mmr reranks a vector query, so it needs query(...) rather than ${q?.let { k -> k::class.simpleName }}"
            }
            QueryInterface.Nearest(q, it)
        } ?: q
        return SearchRequest(
            prefetch = pf,
            query = reranked,
            using = using,
            filter = filter,
            limit = limit,
            offset = offset,
            withPayload = withPayload,
            withVector = withVector,
            scoreThreshold = scoreThreshold,
            params = params,
            lookupFrom = lookupFrom,
            shardKey = shardKey,
            routeAffinity = routeAffinity,
            withPrefetchScores = withPrefetchScores,
            withVectors = withVectors,
        )
    }
}

/**
 * DSL for a [Prefetch] sub-request. Like [SearchBuilder] but without response-shaping options
 * (`offset`, `with_payload`, `with_vector`), which apply only to the outer request.
 */
@KdrantDsl
public class PrefetchBuilder {
    private var query: QueryInterface? = null
    private var filter: Filter? = null
    private var params: SearchParams? = null
    private var prefetch: MutableList<Prefetch>? = null
    private var lookupFrom: LookupLocation? = null

    /** Maximum number of candidates this prefetch contributes. */
    public var limit: Int? = null

    /** Name of the vector to search when the collection has named vectors. */
    public var using: String? = null

    /** Drop candidates scoring below this threshold. */
    public var scoreThreshold: Double? = null

    /** Search by an explicit dense query vector. */
    public fun query(values: List<Float>) { query = QueryInterface.Vector(values) }

    /** Search by an explicit dense query vector. */
    public fun query(vararg values: Float) { query = QueryInterface.VectorArray(values) }

    /** Search by the stored vector of an existing point. */
    public fun query(id: PointId) { query = QueryInterface.ById(id) }

    /** Search by a sparse query vector (set [using] to the sparse vector's name). */
    public fun querySparse(indices: List<Int>, values: List<Float>) {
        query = QueryInterface.Sparse(indices, values)
    }

    /** Search by a multi-vector / late-interaction (ColBERT) query. */
    public fun queryMulti(vectors: List<List<Float>>) { query = QueryInterface.MultiVector(vectors) }

    /** Set the query directly (e.g. a prebuilt [QueryInterface]). */
    public fun query(query: QueryInterface) { this.query = query }

    /**
     * Search by [text] the **server** embeds with [model], instead of by a vector the caller computed.
     * Needs a Qdrant with an inference provider configured. See [InferenceInput].
     */
    public fun queryDocument(text: String, model: String, options: Map<String, JsonElement>? = null) {
        query = QueryInterface.Inference(InferenceInput.Document(text, model, options))
    }

    /**
     * Search [field] by keyword: BM25 over its full-text index, which needs `scoring = TextScoring.BM25`.
     * Qdrant 1.20 and later. See [QueryInterface.Text].
     *
     * ```kotlin
     * search("docs") { queryText("connection reset", field = "body"); limit = 10 }
     * ```
     */
    public fun queryText(text: String, field: String, k: Float? = null, b: Float? = null) {
        query = QueryInterface.Text(text, k, b)
        using = field
    }

    /**
     * Search by [text] turned into a BM25 sparse vector by Qdrant itself, with no inference provider. Set
     * [using] to the sparse vector's name. See [Bm25Options].
     */
    public fun queryBm25(text: String, options: Bm25Options = Bm25Options()) {
        query = QueryInterface.Inference(InferenceInput.bm25(text, options))
    }

    /** Restrict this prefetch to points matching the filter. */
    public fun filter(configure: FilterBuilder.() -> Unit) {
        filter = FilterBuilder().apply(configure).build()
    }

    /** Restrict this prefetch to points matching an already-built [Filter]. */
    public fun filter(filter: Filter) {
        this.filter = filter
    }

    /** Tune the accuracy/speed trade-off. */
    public fun params(configure: SearchParamsBuilder.() -> Unit) {
        params = SearchParamsBuilder().apply(configure).build()
    }

    /** Add a nested prefetch sub-request. */
    public fun prefetch(configure: PrefetchBuilder.() -> Unit) {
        prefetch = (prefetch ?: mutableListOf()).apply { add(PrefetchBuilder().apply(configure).build()) }
    }

    /** Look up query-by-id vectors from another collection, in the shards holding [shardKey] if it is set. */
    public fun lookupFrom(collection: String, vector: String? = null, shardKey: ShardKey? = null) {
        lookupFrom = LookupLocation(collection, vector, shardKey)
    }

    internal fun build(): Prefetch = Prefetch(
        prefetch = prefetch,
        query = query,
        using = using,
        filter = filter,
        limit = limit,
        scoreThreshold = scoreThreshold,
        params = params,
        lookupFrom = lookupFrom,
    )
}

/** DSL for [SearchParams]. */
@KdrantDsl
public class SearchParamsBuilder {
    public var hnswEf: Int? = null
    public var exact: Boolean? = null
    public var indexedOnly: Boolean? = null

    /** Compute sparse-vector IDF statistics over this corpus instead of the whole collection. */
    public var idfCorpus: Filter? = null

    /** Build the sparse-vector IDF corpus inline. */
    public fun idfCorpus(configure: FilterBuilder.() -> Unit) {
        idfCorpus = FilterBuilder().apply(configure).build()
    }

    /** How to read a quantized collection. See [QuantizationSearchParams]. */
    public var quantization: QuantizationSearchParams? = null

    /**
     * Re-score the top candidates against the original vectors, optionally preselecting
     * [oversampling] times the limit from the quantized index first.
     *
     * The shorthand exists because this is the setting a quantized collection is usually read wrong
     * without, and a caller should not have to name a type to ask for accuracy.
     */
    public fun rescore(oversampling: Double? = null) {
        quantization = QuantizationSearchParams(rescore = true, oversampling = oversampling)
    }

    /**
     * Keep only this many dimensions of a sparse query. Faster, and no longer exact. See
     * [SearchParams.maxSparseDims].
     */
    public var maxSparseDims: Int? = null

    private var acorn: AcornSearchParams? = null

    /**
     * Search with ACORN, for filters that exclude most of the collection. See [AcornSearchParams].
     *
     * @param maxSelectivity use it only when the filter matches at most this share of the collection.
     */
    public fun acorn(maxSelectivity: Double? = null) {
        acorn = AcornSearchParams(enable = true, maxSelectivity = maxSelectivity)
    }

    internal fun build(): SearchParams = SearchParams(
        hnswEf = hnswEf,
        exact = exact,
        indexedOnly = indexedOnly,
        idf = idfCorpus?.let(::IdfParams),
        quantization = quantization,
        acorn = acorn,
        maxSparseDims = maxSparseDims,
    )
}

/** DSL for a recommend query: [positive] / [negative] examples plus an optional [strategy]. */
@KdrantDsl
public class RecommendBuilder {
    private val positive = mutableListOf<VectorInput>()
    private val negative = mutableListOf<VectorInput>()

    /** How positive/negative examples are combined (default: average-vector). */
    public var strategy: RecommendStrategy? = null

    /** A positive example: a dense vector. */
    public fun positive(values: List<Float>) { positive += QueryInterface.Vector(values) }

    /** A positive example: an existing point's stored vector. */
    public fun positive(id: PointId) { positive += QueryInterface.ById(id) }

    /** A positive example: any [VectorInput] (e.g. sparse). */
    public fun positive(input: VectorInput) { positive += input }

    /** A negative example: a dense vector. */
    public fun negative(values: List<Float>) { negative += QueryInterface.Vector(values) }

    /** A negative example: an existing point's stored vector. */
    public fun negative(id: PointId) { negative += QueryInterface.ById(id) }

    /** A negative example: any [VectorInput]. */
    public fun negative(input: VectorInput) { negative += input }

    internal fun build(): QueryInterface.Recommend =
        QueryInterface.Recommend(positive.toList(), negative.toList(), strategy)
}

/** DSL for a discovery query: a [target] plus [context] example pairs. */
@KdrantDsl
public class DiscoverBuilder {
    private var target: VectorInput? = null
    private val contextPairs = mutableListOf<ContextPair>()

    /** The target to rank by: a dense vector. */
    public fun target(values: List<Float>) { target = QueryInterface.Vector(values) }

    /** The target to rank by: an existing point's stored vector. */
    public fun target(id: PointId) { target = QueryInterface.ById(id) }

    /** The target to rank by: any [VectorInput]. */
    public fun target(input: VectorInput) { target = input }

    /** Add a positive/negative context pair that constrains the search region. */
    public fun context(positive: VectorInput, negative: VectorInput) {
        contextPairs += ContextPair(positive, negative)
    }

    internal fun build(): QueryInterface.Discover {
        val target = requireNotNull(target) { "discover requires a target(...)" }
        return QueryInterface.Discover(target, contextPairs.toList())
    }
}

/** DSL for a context query: [pair]s of positive/negative examples. */
@KdrantDsl
public class ContextBuilder {
    private val pairs = mutableListOf<ContextPair>()

    /** Add a positive/negative example pair. */
    public fun pair(positive: VectorInput, negative: VectorInput) {
        pairs += ContextPair(positive, negative)
    }

    internal fun build(): QueryInterface.Context = QueryInterface.Context(pairs.toList())
}

/** DSL for Qdrant's relevance-feedback query. */
@KdrantDsl
public class RelevanceFeedbackBuilder {
    private var target: VectorInput? = null
    private val feedback = mutableListOf<FeedbackItem>()
    private var strategy: FeedbackStrategy? = null

    /** The dense vector used for the original query. */
    public fun target(values: List<Float>) { target = QueryInterface.Vector(values) }

    /** The stored vector used for the original query. */
    public fun target(id: PointId) { target = QueryInterface.ById(id) }

    /** The original query as any supported vector input. */
    public fun target(input: VectorInput) { target = input }

    /** Add one result and its relevance score from the feedback provider. */
    public fun feedback(example: VectorInput, score: Float) {
        feedback += FeedbackItem(example, score)
    }

    /** Use Qdrant's built-in linear strategy and its trained coefficients. */
    public fun naive(a: Float, b: Float, c: Float) {
        strategy = FeedbackStrategy.Naive(a, b, c)
    }

    internal fun build(): QueryInterface.RelevanceFeedback = QueryInterface.RelevanceFeedback(
        target = requireNotNull(target) { "relevanceFeedback requires target(...)" },
        feedback = feedback.toList().also { require(it.isNotEmpty()) { "relevanceFeedback requires feedback(...)" } },
        strategy = requireNotNull(strategy) { "relevanceFeedback requires naive(a, b, c)" },
    )
}

/** DSL for `searchBatch`: accumulate several searches to run in a single request. */
@KdrantDsl
public class BatchSearchBuilder {
    private val searches = mutableListOf<SearchRequest>()

    /** Add one search to the batch. */
    public fun search(configure: SearchBuilder.() -> Unit) {
        searches += SearchBuilder().apply(configure).build()
    }

    internal fun build(): List<SearchRequest> {
        require(searches.isNotEmpty()) { "searchBatch needs at least one search { }" }
        return searches.toList()
    }
}
