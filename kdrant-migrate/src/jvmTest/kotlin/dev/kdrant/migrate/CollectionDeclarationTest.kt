package dev.kdrant.migrate

import dev.kdrant.model.PayloadIndexParams
import dev.kdrant.model.VectorsConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A setting that is misspelt and skipped would be reported as applied, so none is skipped. */
class CollectionDeclarationTest {

    @Test
    fun `reads Qdrant's own body and the indexes next to it`() {
        val declared = CollectionDeclaration.fromJson(
            """{"vectors":{"size":4,"distance":"Dot","on_disk":null},
               "payload_indexes":{"lang":"keyword","n":{"type":"integer","range":false}}}""",
        )

        assertEquals(4L, (declared.config.vectors as VectorsConfig.Single).params.size)
        assertEquals(PayloadIndexParams.Keyword(), declared.payloadIndexes["lang"])
        assertEquals(PayloadIndexParams.Integer(range = false), declared.payloadIndexes["n"])
    }

    @Test
    fun `names whatever it cannot place`() {
        refuses("""{"hnsw":{"m":4}}""", "hnsw")
        refuses("""{"hnsw_config":{"mm":4}}""", "mm")
        refuses("""{"vectors":{"size":4,"distance":"Dot","quantization_config":{"scalr":{}}}}""", "vectors.quantization_config")
        refuses("""{"payload_indexes":{"lang":"keywrd"}}""", "keywrd")
        refuses("""{"payload_indexes":{"lang":{"type":"keyword","tenant":true}}}""", "tenant")
        refuses("""{"payload_indexes":{"body":{"type":"text","stopwords":7}}}""", "payload_indexes.body.stopwords")
        refuses("""{"payload_indexes":["lang"]}""", "payload_indexes")
        refuses("""{"rescoring_strategy":"by_magic"}""", "RescoringStrategy")
        refuses("""[]""", "JSON object")
        refuses("""{""", "declaration")
    }

    private fun refuses(json: String, naming: String) {
        val message = assertThrows(IllegalArgumentException::class.java) { CollectionDeclaration.fromJson(json) }.message
        assertTrue(naming in message.orEmpty(), "$json was refused with: $message")
    }
}
