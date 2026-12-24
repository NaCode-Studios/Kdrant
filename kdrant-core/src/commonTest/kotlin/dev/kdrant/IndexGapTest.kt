package dev.kdrant

import dev.kdrant.dsl.filter
import dev.kdrant.model.CollectionInfo
import dev.kdrant.model.PayloadIndexInfo
import dev.kdrant.model.PayloadIndexParams
import kotlin.test.Test
import kotlin.test.assertEquals

/** What the report says. Whether it agrees with a server is the shared contract's question. */
class IndexGapTest {

    private val byWord = filter { must { "lang" eq "it" } }
    private val byYear = filter { must { "lang" gte 2020 } }
    private val byPhrase = filter { must { matchPhrase("body", "open source") } }
    private val bySubstring = filter { must { matchSubstring("lang", "t") } }
    private val byPresence = filter { mustNot { isEmpty("body") } }

    @Test
    fun aGapSaysWhatIsFilteredWhatIsThereAndWhatIsNeeded() {
        val info = collection("lang" to "keyword", "body" to "text")

        assertEquals(emptyList(), info.indexGaps(byWord))
        assertEquals(
            "'lang' is filtered by range and has a keyword index, which cannot answer it. " +
                "It needs an integer index that serves ranges or a float index.",
            info.indexGaps(byYear).single().toString(),
        )
        assertEquals(
            "'body' is filtered by phrase match and has a text index, which cannot answer it. " +
                "It needs a text index with phrase matching.",
            info.indexGaps(byPhrase).single().toString(),
        )
        assertEquals(
            "'lang' is filtered by substring match and has a keyword index, which cannot answer it. No index can.",
            info.indexGaps(bySubstring).single().toString(),
        )
        assertEquals(
            "'body' is filtered by is_empty and has no index. Any index would.",
            collection().indexGaps(byPresence).single().toString(),
        )
    }

    @Test
    fun aFieldFilteredTwiceTheSameWayIsReportedOnce() {
        val twice = filter {
            must { "lang" eq "it" }
            should { "lang" eq "en"; "lang" gte 3 }
        }
        assertEquals(listOf("match", "range"), collection().indexGaps(twice).map { it.condition })
    }

    @Test
    fun anIndexOfATypeFromTheFutureIsLeftAlone() {
        assertEquals(emptyList(), collection("lang" to "trigram").indexGaps(bySubstring))
    }

    @Test
    fun theFixIsPartOfTheReport() {
        assertEquals(listOf<PayloadIndexParams>(PayloadIndexParams.Keyword()), collection().indexGaps(byWord).single().needs)
    }

    private fun collection(vararg indexes: Pair<String, String>): CollectionInfo =
        CollectionInfo(payloadSchema = indexes.associate { (field, type) -> field to PayloadIndexInfo(dataType = type) })
}
