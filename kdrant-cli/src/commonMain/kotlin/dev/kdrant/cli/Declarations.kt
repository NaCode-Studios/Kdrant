package dev.kdrant.cli

import dev.kdrant.QdrantClient
import dev.kdrant.migrate.CollectionDeclaration
import dev.kdrant.migrate.CollectionPlan
import dev.kdrant.migrate.applyPlan
import dev.kdrant.migrate.planCollection

/**
 * A collection against the file that describes it.
 *
 * Both commands end in 0 only when the collection is what the file says, so `plan` in a scheduled job is
 * what notices a change somebody made by hand.
 */
internal object Declarations {

    /** Prints what differs and changes nothing. */
    suspend fun plan(client: QdrantClient, arguments: Arguments, files: Files, out: (String) -> Unit): Int {
        val plan = read(client, arguments, files, "plan")
        if (!plan.exists) out("${plan.collection} does not exist, and apply would create it")
        plan.differences.forEach { out(it.toString()) }
        undeclared(plan, out)
        if (plan.matches) out("${plan.collection} is what the file declares")
        return if (plan.matches) 0 else 1
    }

    /** Makes every change Qdrant can make in place, then reads the collection back and says what is left. */
    suspend fun apply(client: QdrantClient, arguments: Arguments, files: Files, out: (String) -> Unit): Int {
        val before = read(client, arguments, files, "apply")
        val after = client.applyPlan(before)
        if (!before.exists) out("created ${before.collection}")

        val left = after.differences.associateBy { it.setting }
        before.changes.filter { it.setting !in left }.forEach { out("changed $it") }
        after.refusals.forEach { out(it.toString()) }
        after.changes.forEach { out("$it, not kept: this Qdrant accepted the setting and ignored it") }
        undeclared(after, out)
        if (after.matches) out("${after.collection} is what the file declares")
        return if (after.matches) 0 else 1
    }

    private suspend fun read(
        client: QdrantClient,
        arguments: Arguments,
        files: Files,
        command: String,
    ): CollectionPlan {
        val collection = arguments.require(1, "a collection name: kdrant $command <collection> <file>")
        val path = arguments.require(2, "a file that declares it: kdrant $command $collection <file>")
        val json = files.read(path) ?: fail("could not read $path")
        return client.planCollection(collection, CollectionDeclaration.fromJson(json))
    }

    private fun undeclared(plan: CollectionPlan, out: (String) -> Unit) {
        plan.undeclared.forEach { out("$it is not in the file, and is left alone") }
    }
}
