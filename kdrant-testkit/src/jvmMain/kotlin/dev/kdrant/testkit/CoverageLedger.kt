package dev.kdrant.testkit

/**
 * What Qdrant accepts and this client deliberately does not send, one `key: reason` per line.
 *
 * The file is a ledger rather than a filter. An entry has to name something Qdrant really has, that no
 * scenario really sends, and say why; [problems] reports whichever of the three stops being true. So
 * the list cannot hide a field that was since implemented, or one that Qdrant has since removed.
 */
class CoverageLedger(text: String) {

    private val entries: Map<String, String> = buildMap {
        text.lineSequence().map(String::trim).filter { it.isNotEmpty() && !it.startsWith("#") }.forEach { line ->
            val key = line.substringBefore(": ")
            require(put(key, line.substringAfter(": ", "").trim()) == null) { "$key is listed twice" }
        }
    }

    /** The keys left out on purpose. */
    val excluded: Set<String> get() = entries.keys

    /**
     * Every disagreement between what Qdrant [accepts], what the scenarios [sent] and this file.
     *
     * [accepts] is everything Qdrant has, the excluded entries included.
     */
    fun problems(accepts: Set<String>, sent: Set<String>): List<String> = buildList {
        (accepts - sent - excluded).sorted().forEach { add("not sent and not excluded: $it") }
        (excluded - accepts).sorted().forEach { add("excluded, but Qdrant has no such thing: $it") }
        (excluded intersect sent).sorted().forEach { add("excluded, but a scenario sends it: $it") }
        entries.filterValues(String::isBlank).keys.sorted().forEach { add("excluded without a reason: $it") }
    }
}
