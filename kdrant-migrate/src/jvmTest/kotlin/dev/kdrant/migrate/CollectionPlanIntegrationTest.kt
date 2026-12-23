package dev.kdrant.migrate

import dev.kdrant.QdrantClient
import dev.kdrant.model.PayloadIndexParams
import dev.kdrant.testkit.QdrantServer
import dev.kdrant.transport.rest.Kdrant
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance

/** A declaration against a real Qdrant: what differs, what applying it changes, and what it refuses. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CollectionPlanIntegrationTest {

    private lateinit var server: QdrantServer
    private lateinit var client: QdrantClient

    @BeforeAll
    fun startQdrant() {
        server = QdrantServer.startOrSkip()
        client = Kdrant(host = server.host, port = server.restPort)
    }

    @AfterAll
    fun stopQdrant() {
        if (::client.isInitialized) client.close()
        if (::server.isInitialized) server.close()
    }

    @Test
    fun `a missing collection is created whole, and then nothing is left to do`() = runBlocking {
        val declared = CollectionDeclaration.fromJson(EVERYTHING)
        val plan = client.planCollection("created", declared)

        assertFalse(plan.exists)
        assertFalse(plan.matches)
        val after = client.applyPlan(plan)

        assertEquals(emptyList<String>(), after.differences.map { it.toString() })
        assertEquals(emptyList<String>(), after.undeclared)
        assertTrue(after.matches)
    }

    /** The case the tool exists for: a bare collection somebody made a year ago, and today's declaration. */
    @Test
    fun `a bare collection is brought to its declaration in place`() = runBlocking {
        client.createCollection("bare") { vector { size = 4; distance = dev.kdrant.model.Distance.COSINE } }
        client.upsert("bare", wait = true) { point(1) { vector(1f, 0f, 0f, 0f) } }
        val declared = CollectionDeclaration.fromJson(IN_PLACE)

        val plan = client.planCollection("bare", declared)
        assertEquals(IN_PLACE_SETTINGS, plan.changes.map { it.setting }.toSet())
        assertEquals(emptyList<Difference>(), plan.refusals)

        val after = client.applyPlan(plan)
        assertEquals(emptyList<String>(), after.differences.map { it.toString() })
        assertEquals(1L, client.count("bare"))
    }

    /**
     * Two declarations that disagree about every setting that can change in place, applied in turn to one
     * collection. A setting missing from the update request, or one the server reads back differently from
     * how it was written, leaves a difference behind.
     */
    @Test
    fun `every setting that changes in place can be changed and changed back`() = runBlocking {
        client.applyPlan(client.planCollection("both", declaration(ONE_WAY)))

        listOf(OTHER_WAY, ONE_WAY).forEach { declared ->
            val plan = client.planCollection("both", declaration(declared))
            assertEquals(emptyList<String>(), plan.refusals.map { it.toString() })
            assertEquals(EVERY_SETTING, plan.changes.size)
            assertEquals(emptyList<String>(), client.applyPlan(plan).differences.map { it.toString() })
        }
    }

    @Test
    fun `what would need a rebuild is refused by name and left alone`() = runBlocking {
        client.applyPlan(client.planCollection("refused", declaration("""{"vectors":{"size":4,"distance":"Cosine"}}""")))
        val declared = declaration(
            """{"vectors":{"size":8,"distance":"Dot","datatype":"float16","multivector_config":{"comparator":"max_sim"}},
               "shard_number":3,"sharding_method":"custom","wal_config":{"wal_capacity_mb":64},
               "hnsw_config":{"m":32}}""",
        )

        val after = client.applyPlan(client.planCollection("refused", declared))

        assertEquals(
            setOf(
                "vectors.size", "vectors.distance", "vectors.datatype", "vectors.multivector_config",
                "shard_number", "sharding_method", "wal_config.wal_capacity_mb",
            ),
            after.refusals.map { it.setting }.toSet(),
        )
        assertEquals(emptyList<Difference>(), after.changes)
        assertTrue("Embed the points again" in after.refusals.first { it.setting == "vectors.size" }.refusal!!)
        assertEquals(32, client.getCollection("refused").config?.hnswConfig?.m)
    }

    @Test
    fun `what nobody declared is reported and never dropped`() = runBlocking {
        client.applyPlan(
            client.planCollection(
                "undeclared",
                declaration(
                    """{"vectors":{"title":{"size":4,"distance":"Dot"},"old":{"size":2,"distance":"Dot"}},
                       "sparse_vectors":{"words":{}},"quantization_config":{"scalar":{"type":"int8"}},
                       "payload_indexes":{"lang":"keyword","year":"integer"}}""",
                ),
            ),
        )
        val declared = declaration(
            """{"vectors":{"title":{"size":4,"distance":"Dot"}},"payload_indexes":{"lang":"keyword"}}""",
        )

        val plan = client.planCollection("undeclared", declared)

        assertTrue(plan.matches)
        assertEquals(
            listOf("vectors.old", "sparse_vectors.words", "quantization_config", "payload_indexes.year"),
            plan.undeclared,
        )
        assertEquals(setOf("lang", "year"), client.applyPlan(plan).let { client.getCollection("undeclared").payloadSchema.keys })
    }

    /** `memory` wins over `on_disk`, so a declaration of the flag alone would look applied and be ignored. */
    @Test
    fun `a flag that a memory placement overrides is refused`() = runBlocking {
        client.applyPlan(
            client.planCollection(
                "placement",
                declaration("""{"vectors":{"size":4,"distance":"Dot","memory":"cached"},"payload":{"memory":"cold"}}"""),
            ),
        )
        val agreeing = """{"vectors":{"size":4,"distance":"Dot","on_disk":false},"on_disk_payload":true}"""
        val contradicting = """{"vectors":{"size":4,"distance":"Dot","on_disk":true},"on_disk_payload":false}"""

        assertTrue(client.planCollection("placement", declaration(agreeing)).matches)
        assertEquals(
            listOf("vectors.on_disk", "on_disk_payload"),
            client.planCollection("placement", declaration(contradicting)).refusals.map { it.setting },
        )
    }

    /** Dropping `is_tenant` is what applying a bare `keyword` would do, so the plan has to say so first. */
    @Test
    fun `an index is compared whole, and its written-out defaults are not a difference`() = runBlocking {
        client.applyPlan(
            client.planCollection(
                "indexes",
                declaration(
                    """{"vectors":{"size":4,"distance":"Dot"},
                       "payload_indexes":{"tenant":{"type":"keyword","is_tenant":true},
                         "body":{"type":"text","tokenizer":"word","lowercase":true},
                         "price":{"type":"integer","lookup":true,"range":true}}}""",
                ),
            ),
        )
        val declared = declaration(
            """{"payload_indexes":{"tenant":"keyword","body":"text","price":"integer","lang":"keyword"}}""",
        )

        val plan = client.planCollection("indexes", declared)

        assertEquals(listOf("payload_indexes.tenant", "payload_indexes.lang"), plan.changes.map { it.setting })
        assertNull(plan.differences.last().live)
        assertTrue(client.applyPlan(plan).matches)
        assertEquals(
            null,
            (client.getCollection("indexes").payloadSchema.getValue("tenant").params as? PayloadIndexParams.Keyword)?.isTenant,
        )
    }

    private fun declaration(json: String) = CollectionDeclaration.fromJson(json)

    private companion object {
        /** Settings every supported server keeps, so that the test means the same on all of them. */
        const val EVERYTHING = """{
            "vectors": {
                "title": {"size": 4, "distance": "Cosine", "on_disk": false, "datatype": "float32",
                          "hnsw_config": {"m": 24}, "quantization_config": {"scalar": {"type": "int8", "quantile": 0.99}}},
                "pages": {"size": 2, "distance": "Dot", "multivector_config": {"comparator": "max_sim"}}
            },
            "sparse_vectors": {"words": {"modifier": "idf", "index": {"on_disk": false, "full_scan_threshold": 77}}, "plain": {}},
            "hnsw_config": {"m": 32, "ef_construct": 128, "on_disk": false},
            "optimizers_config": {"deleted_threshold": 0.3, "indexing_threshold": 7000},
            "quantization_config": {"binary": {"always_ram": true}},
            "strict_mode_config": {"enabled": true, "max_query_limit": 100, "sparse_config": {"words": {"max_length": 64}}},
            "shard_number": 2, "sharding_method": "auto", "replication_factor": 1, "write_consistency_factor": 1,
            "on_disk_payload": true, "wal_config": {"wal_capacity_mb": 16},
            "rescoring_strategy": "auto",
            "metadata": {"owner": "search", "tiers": [1, 2], "eu": {"on": true}, "none": null},
            "payload_indexes": {
                "lang": "keyword", "id": {"type": "uuid"}, "at": {"type": "datetime", "is_principal": true},
                "price": {"type": "float", "on_disk": true}, "n": {"type": "integer", "lookup": true, "range": false},
                "body": {"type": "text", "stopwords": "english", "min_token_len": 2}, "ok": "bool", "where": "geo"
            }
        }"""

        const val ONE_WAY = """{
            "vectors": {"title": {"size": 4, "distance": "Cosine", "on_disk": true, "memory": "cold",
                "hnsw_config": {"m": 8, "memory": "cold"}, "quantization_config": {"scalar": {"type": "int8",
                "quantile": 0.95}}}},
            "sparse_vectors": {"words": {"modifier": "idf", "index": {"on_disk": true, "full_scan_threshold": 77,
                "datatype": "float16", "memory": "cold"}}},
            "hnsw_config": {"m": 20, "ef_construct": 111, "full_scan_threshold": 5000, "max_indexing_threads": 1,
                "on_disk": true, "payload_m": 4, "memory": "cold", "inline_storage": false},
            "optimizers_config": {"deleted_threshold": 0.3, "vacuum_min_vector_number": 500,
                "default_segment_number": 2, "max_segment_size": 70000, "memmap_threshold": 3000,
                "indexing_threshold": 7000, "flush_interval_sec": 6, "max_optimization_threads": 1,
                "prevent_unoptimized": false},
            "quantization_config": {"binary": {"always_ram": true}},
            "strict_mode_config": {"enabled": true, "max_query_limit": 100, "max_timeout": 10,
                "unindexed_filtering_retrieve": true, "unindexed_filtering_update": true,
                "search_max_hnsw_ef": 256, "search_allow_exact": true, "search_max_oversampling": 2.5,
                "upsert_max_batchsize": 500, "search_max_batchsize": 32,
                "max_collection_vector_size_bytes": 10000000, "max_collection_payload_size_bytes": 10000000,
                "read_rate_limit": 6000, "write_rate_limit": 6000, "max_points_count": 100000,
                "filter_max_conditions": 16, "condition_max_size": 100, "max_payload_index_count": 32,
                "sparse_config": {"words": {"max_length": 64}}},
            "replication_factor": 1,
            "write_consistency_factor": 1,
            "on_disk_payload": true,
            "payload": {"memory": "cold"},
            "id_tracker": {"memory": "cold"},
            "rescoring_strategy": "by_shard",
            "metadata": {"owner": "search", "eu": {"on": true}},
            "payload_indexes": {"lang": "keyword", "n": "integer", "body": {"type": "text",
                "scoring": {"type": "bm25"}}}
        }"""

        const val OTHER_WAY = """{
            "vectors": {"title": {"size": 4, "distance": "Cosine", "on_disk": false, "memory": "cached",
                "hnsw_config": {"m": 24, "memory": "pinned"}, "quantization_config": {"turbo": {"bits": "bits2"}}}},
            "sparse_vectors": {"words": {"modifier": "none", "index": {"on_disk": false, "full_scan_threshold": 99,
                "datatype": "uint8", "memory": "pinned"}}},
            "hnsw_config": {"m": 28, "ef_construct": 222, "full_scan_threshold": 6000, "max_indexing_threads": 2,
                "on_disk": false, "payload_m": 12, "memory": "cached", "inline_storage": true},
            "optimizers_config": {"deleted_threshold": 0.4, "vacuum_min_vector_number": 600,
                "default_segment_number": 3, "max_segment_size": 80000, "memmap_threshold": 4000,
                "indexing_threshold": 8000, "flush_interval_sec": 7, "max_optimization_threads": 2,
                "prevent_unoptimized": true},
            "quantization_config": {"product": {"compression": "x16"}},
            "strict_mode_config": {"enabled": false, "max_query_limit": 200, "max_timeout": 20,
                "unindexed_filtering_retrieve": false, "unindexed_filtering_update": false,
                "search_max_hnsw_ef": 512, "search_allow_exact": false, "search_max_oversampling": 3.5,
                "upsert_max_batchsize": 600, "search_max_batchsize": 64,
                "max_collection_vector_size_bytes": 20000000, "max_collection_payload_size_bytes": 20000000,
                "read_rate_limit": 7000, "write_rate_limit": 7000, "max_points_count": 200000,
                "filter_max_conditions": 32, "condition_max_size": 200, "max_payload_index_count": 64,
                "sparse_config": {"words": {"max_length": 128}}},
            "replication_factor": 2,
            "write_consistency_factor": 2,
            "on_disk_payload": false,
            "payload": {"memory": "cached"},
            "id_tracker": {"memory": "pinned"},
            "rescoring_strategy": "by_segment",
            "metadata": {"owner": "platform", "eu": {"on": false}},
            "payload_indexes": {"lang": {"type": "keyword", "is_tenant": true}, "n": {"type": "float",
                "on_disk": true}, "body": {"type": "text", "lowercase": false}}
        }"""

        /** How many settings the two above disagree on. */
        const val EVERY_SETTING = 58

        const val IN_PLACE = """{
            "vectors": {"size": 4, "distance": "Cosine", "on_disk": true, "hnsw_config": {"m": 24},
                        "quantization_config": {"scalar": {"type": "int8"}}},
            "sparse_vectors": {"words": {"modifier": "idf", "index": {"on_disk": true}}},
            "hnsw_config": {"m": 32, "ef_construct": 128},
            "optimizers_config": {"deleted_threshold": 0.3, "indexing_threshold": 7000},
            "quantization_config": {"binary": {}},
            "strict_mode_config": {"enabled": true, "max_query_limit": 100},
            "write_consistency_factor": 2, "on_disk_payload": false,
            "metadata": {"owner": "search", "eu": {"on": true}},
            "payload_indexes": {"lang": "keyword"}
        }"""

        val IN_PLACE_SETTINGS = setOf(
            "vectors.on_disk", "vectors.hnsw_config.m", "vectors.quantization_config", "sparse_vectors.words",
            "hnsw_config.m", "hnsw_config.ef_construct", "optimizers_config.deleted_threshold",
            "optimizers_config.indexing_threshold", "quantization_config", "strict_mode_config.enabled",
            "strict_mode_config.max_query_limit", "write_consistency_factor", "on_disk_payload",
            "metadata.owner", "metadata.eu", "payload_indexes.lang",
        )
    }
}
