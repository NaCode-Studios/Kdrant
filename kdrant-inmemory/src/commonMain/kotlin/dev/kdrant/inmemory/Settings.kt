package dev.kdrant.inmemory

import dev.kdrant.KdrantException
import dev.kdrant.kdrantJson
import dev.kdrant.model.CollectionConfig
import dev.kdrant.model.CreateCollectionRequest
import dev.kdrant.model.Modifier
import dev.kdrant.model.NamedVectorConfig
import dev.kdrant.model.PayloadIndexParams
import dev.kdrant.model.SparseIndexParams
import dev.kdrant.model.SparseVectorParams
import dev.kdrant.model.StrictModeConfig
import dev.kdrant.model.Tokenizer
import dev.kdrant.model.UpdateCollectionRequest
import dev.kdrant.model.VectorDatatype
import dev.kdrant.model.VectorParams
import dev.kdrant.model.VectorsConfig
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * The settings of a collection, kept as the JSON `getCollection` reports them in. Only the vectors among them
 * are acted on. The rest decide where data lives and how fast a search is, so they are reported back as they
 * were given and change nothing.
 */
internal class Settings private constructor(private val json: JsonObject) {

    val config: CollectionConfig = kdrantJson.decodeFromJsonElement(CollectionConfig.serializer(), json)

    /** The vectors by name, the unnamed one under the empty string. */
    val vectors: Map<String, VectorKind> = buildMap {
        when (val dense = config.params?.vectors) {
            is VectorsConfig.Single -> put("", dense.params.kind())
            is VectorsConfig.Named -> dense.vectors.forEach { (name, params) -> put(name, params.kind()) }
            null -> Unit
        }
        config.params?.sparseVectors?.forEach { (name, params) -> put(name, params.kind()) }
    }

    fun updated(request: UpdateCollectionRequest): Settings {
        request.strictModeConfig.refuseStrictMode()
        val change = kdrantJson.encodeToJsonElement(UpdateCollectionRequest.serializer(), request).jsonObject
        val params = json.section("params").merged(change.section("params"))
        val vectors = change.section("vectors").entries.fold(params.section("vectors")) { all, (name, diff) ->
            if (name.isEmpty() && "size" in all) all.merged(diff.jsonObject) else all.changed(name, diff.jsonObject)
        }
        val sparse = change.section("sparse_vectors").entries.fold(params.section("sparse_vectors")) {
                all,
                (name, diff),
            ->
            all.changed(name, diff.jsonObject)
        }
        return Settings(
            json.merged(JsonObject(change.filterKeys { it in MERGED }.mapKeys { RENAMED[it.key] ?: it.key }))
                .with("metadata", json.section("metadata").replaced(change.section("metadata")))
                .with("params", params.with("vectors", vectors).with("sparse_vectors", sparse)),
        )
    }

    fun withVector(name: String, config: NamedVectorConfig): Settings {
        val params = json.section("params")
        return Settings(
            json.with(
                "params",
                when (config) {
                    is NamedVectorConfig.Dense -> params.with(
                        "vectors",
                        params.section("vectors").named().with(
                            name,
                            encoded(
                                VectorParams.serializer(),
                                VectorParams(
                                    size = config.size,
                                    distance = config.distance,
                                    multivectorConfig = config.multivectorConfig,
                                    datatype = config.datatype,
                                ),
                            ),
                        ),
                    )
                    is NamedVectorConfig.Sparse -> params.with(
                        "sparse_vectors",
                        params.section("sparse_vectors").with(
                            name,
                            encoded(SparseVectorParams.serializer(), config.asParams()),
                        ),
                    )
                },
            ),
        )
    }

    fun withoutVector(name: String): Settings {
        val params = json.section("params")
        val left = listOf("vectors", "sparse_vectors").fold(params) { all, section ->
            if (name in all.section(section)) all.with(section, JsonObject(all.section(section) - name)) else all
        }
        return Settings(json.with("params", left))
    }

    companion object {
        /** Where a create request and a collection's description disagree on the name of a section. */
        private val RENAMED = mapOf("optimizers_config" to "optimizer_config")
        private val MERGED = setOf("optimizers_config", "hnsw_config", "quantization_config", "rescoring_strategy")
        private val PARAMS = setOf(
            "vectors", "sparse_vectors", "shard_number", "replication_factor", "write_consistency_factor",
            "on_disk_payload", "payload", "id_tracker",
        )

        fun of(request: CreateCollectionRequest): Settings {
            request.strictModeConfig.refuseStrictMode()
            if (request.shardingMethod != null) throw NotInMemoryException("a sharding method")
            val json = kdrantJson.encodeToJsonElement(CreateCollectionRequest.serializer(), request).jsonObject
            return Settings(
                JsonObject(json.filterKeys { it !in PARAMS }.mapKeys { RENAMED[it.key] ?: it.key })
                    .with("params", JsonObject(json.filterKeys { it in PARAMS })),
            )
        }
    }
}

private fun NamedVectorConfig.Sparse.asParams() =
    SparseVectorParams(modifier = modifier, index = datatype?.let { SparseIndexParams(datatype = it) })

/** Strict mode refuses requests, and a refusal that never comes is what a test would be written to find. */
private fun StrictModeConfig?.refuseStrictMode() {
    if (this?.enabled == true) throw NotInMemoryException("strict mode")
}

private fun VectorParams.kind(): VectorKind {
    datatype.refuseWholeNumbers()
    return VectorKind.Dense(size.toInt(), distance, multi = multivectorConfig != null)
}

private fun SparseVectorParams.kind(): VectorKind {
    index?.datatype.refuseWholeNumbers()
    return VectorKind.Sparse(idf = modifier == Modifier.IDF)
}

/** The other types round a value, and this one drops everything after the point. */
private fun VectorDatatype?.refuseWholeNumbers() {
    if (this == VectorDatatype.UINT8) throw NotInMemoryException("a vector of uint8 values")
}

/** An index is recorded and never read, so one that decides what a word is cannot be honoured. */
internal fun PayloadIndexParams.refuseWhatChangesAnswers() {
    if (this !is PayloadIndexParams.Text) return
    val plain = (tokenizer ?: Tokenizer.WORD) == Tokenizer.WORD && lowercase != false && asciiFolding != true
    if (!plain || listOf(minTokenLen, maxTokenLen, stemmer, stopwords, scoring).any { it != null }) {
        throw NotInMemoryException("a text index that analyses its words")
    }
}

// --- JSON ----------------------------------------------------------------------------------------

private fun <T> encoded(serializer: KSerializer<T>, value: T): JsonElement =
    kdrantJson.encodeToJsonElement(serializer, value)

private fun JsonObject.section(name: String): JsonObject = this[name] as? JsonObject ?: JsonObject(emptyMap())

private fun JsonObject.with(name: String, value: JsonElement): JsonObject =
    if (value is JsonObject && value.isEmpty() && name !in this) this else JsonObject(this + (name to value))

/** Merges field by field, except for a quantization, which is one choice among several and replaced whole. */
private fun JsonObject.merged(change: JsonObject): JsonObject = change.entries.fold(this) { all, (name, value) ->
    val before = all[name]
    val merge = before is JsonObject && value is JsonObject && name != "quantization_config"
    all.with(name, if (merge) before.merged(value) else value)
}

private fun JsonObject.changed(name: String, diff: JsonObject): JsonObject {
    val before = this[name] ?: throw KdrantException.InvalidRequest("Not existing vector name error: $name")
    return with(name, before.jsonObject.merged(diff))
}

/** Metadata is replaced key by key, and a key set to null is a key removed. */
private fun JsonObject.replaced(change: JsonObject): JsonObject =
    JsonObject((this + change).filterValues { it !== JsonNull })

/** A single unnamed vector is described by its parameters alone until another one joins it. */
private fun JsonObject.named(): JsonObject =
    if (this["size"] is JsonPrimitive) JsonObject(mapOf("" to this)) else this
