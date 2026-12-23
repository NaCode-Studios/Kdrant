package dev.kdrant.inmemory

import dev.kdrant.testkit.QdrantClientContractSuite
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The contract every engine is held to. What this one refuses is listed, and the list is exact. */
class InMemoryContractTest {

    @Test
    fun everyCaseOfTheContractPassesOrIsRefusedByName() = runTest {
        val refused = mutableMapOf<String, String>()
        val failed = mutableListOf<String>()
        for ((name, run) in QdrantClientContractSuite(KdrantInMemory()).cases) {
            when (val error = runCatching { run() }.exceptionOrNull()) {
                null -> Unit
                is NotInMemoryException -> refused[name] = error.feature
                else -> failed += "$name\n    ${error::class.simpleName}: ${error.message}"
            }
        }
        assertEquals(emptyList(), failed)
        assertEquals(REFUSED, refused)
    }

    private companion object {
        val REFUSED = mapOf(
            "cluster info describes the collection's shards" to "a cluster",
            "a collection snapshot can be created, listed and deleted" to "a snapshot",
            "a whole-storage snapshot can be created, listed and deleted" to "a snapshot",
            "relevance feedback reranks the query it was given" to "a RelevanceFeedback query",
            "a stemmed text index matches a word by its stem" to "a text index that analyses its words",
            "a field scored by BM25 ranks the text that says most about the words asked for" to
                "a text index that analyses its words",
            "the code tokenizer finds a word inside an identifier" to "a text index that analyses its words",
            "a collection that requires a tenant filter refuses a search without one" to "strict mode",
            "every setting a collection is created with can be read back" to "strict mode",
            "a server says which version it runs" to "a server version",
            "the conditions named as unindexed are the ones strict mode refuses" to "strict mode",
            "a prefix is served by an index built for prefixes, and a substring by none" to "strict mode",
            "recall is measured against the exact search" to "a Sample query",
        )
    }
}
