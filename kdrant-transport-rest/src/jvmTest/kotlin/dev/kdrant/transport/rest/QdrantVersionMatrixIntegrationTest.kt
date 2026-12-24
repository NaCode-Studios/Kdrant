package dev.kdrant.transport.rest

import dev.kdrant.testkit.QdrantClientContractSuite
import dev.kdrant.testkit.QdrantServer
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors

/**
 * The client contract, run against several Qdrant versions instead of one.
 *
 * A vector-database client is chosen on which servers it works with, because the server is already
 * running and the client is the part being added. Every question a chooser asks starts there — we are
 * on 1.17, can we use this — and until this existed the only evidence in the repository was a single
 * pinned image in a Testcontainers setup.
 *
 * ### Why this does not fail the build
 *
 * A cell that fails against an older server is the information this exists to publish. Failing the
 * build on it would mean the matrix quietly loses the versions that are interesting, until it reports
 * only green and has stopped saying anything. The blocking check is elsewhere: `qdrant-compat` in CI
 * runs the same contract against the pinned version and against `latest`, and that one is red when it
 * should be.
 *
 * What is asserted here is only that the run produced a result for every version, so a matrix with a hole
 * in it cannot pass. Where no Qdrant can be started at all it is skipped, like every other integration test.
 *
 * ### Writing the table
 *
 * With `KDRANT_UPDATE_COMPAT=1` the run rewrites the block between the compatibility markers in
 * `README.md`. That is the whole point of generating it: a table maintained by hand is a table that
 * describes the release before last.
 *
 * ```bash
 * KDRANT_UPDATE_COMPAT=1 ./gradlew :kdrant-transport-rest:jvmTest --tests '*QdrantVersionMatrix*'
 * ```
 */
class QdrantVersionMatrixIntegrationTest {

    private data class Result(val version: String, val passed: Int, val failed: List<String>)

    @TestFactory
    fun `the client contract, against every supported Qdrant version`(): List<DynamicTest> {
        val results = mutableListOf<Result>()
        // Side by side, each against a server of its own: they share nothing, and one after the other
        // they take as many times longer as there are versions.
        val pool = Executors.newFixedThreadPool(VERSIONS.size)
        val runs = VERSIONS.associateWith { version -> pool.submit(Callable { runContract(version) }) }
        pool.shutdown()
        val tests = runs.map { (version, run) ->
            DynamicTest.dynamicTest("qdrant $version") {
                results += try {
                    run.get()
                } catch (e: ExecutionException) {
                    throw e.cause ?: e
                }
            }
        }
        return tests + DynamicTest.dynamicTest("the matrix is published") {
            assumeTrue(results.isNotEmpty(), "no Qdrant could be started here, so there is no matrix to publish")
            assertTrue(
                results.size == VERSIONS.size,
                "the matrix ran ${results.size} of ${VERSIONS.size} versions; a table with a hole in it " +
                    "is worse than no table",
            )
            val table = renderTable(results)
            println(table)
            // Also to a file, because Gradle does not show a test's stdout by default and a table that
            // exists only in a swallowed println is a table nobody can read off a CI run. The workflow
            // uploads this and puts it in the run summary.
            writeReport(table)
            if (System.getenv("KDRANT_UPDATE_COMPAT") == "1") writeIntoReadme(table)
        }
    }

    /** Runs every behaviour, counting rather than throwing: one failure must not hide the rest. */
    private fun runContract(version: String): Result = QdrantServer.startOrSkip("qdrant/qdrant:$version").use {
        Kdrant(host = it.host, port = it.restPort).use { client ->
            val suite = QdrantClientContractSuite(client, namePrefix = "matrix")
            val failed = mutableListOf<String>()
            suite.cases.forEach { (name, run) ->
                runCatching { runBlocking { run() } }.onFailure { failed += name }
            }
            Result(version, suite.cases.size - failed.size, failed)
        }
    }

    /** How much passes on each version, and then only the behaviours that some version lacks. */
    private fun renderTable(results: List<Result>): String = buildString {
        appendLine(row(listOf("The shared client contract") + results.map { "`${it.version}`" }))
        appendLine(row(listOf("---") + results.map { ":---:" }))
        appendLine(row(listOf("**Behaviours that pass**") + results.map { "**${it.passed}/${it.passed + it.failed.size}**" }))
        results.flatMap { it.failed }.distinct().forEach { behaviour ->
            appendLine(row(listOf(behaviour) + results.map { if (behaviour in it.failed) "no" else "yes" }))
        }
    }

    private fun row(cells: List<String>): String = cells.joinToString(" | ", prefix = "| ", postfix = " |")

    /** Writes the table where a CI run can upload it and a person can read it. */
    private fun writeReport(table: String) {
        val target = File("build/reports/qdrant-matrix.md")
        target.parentFile.mkdirs()
        target.writeText(table)
        println("wrote the compatibility table to ${target.absolutePath}")
    }

    /**
     * Replaces the block between the markers, leaving the prose around it alone. A missing marker is a
     * failure rather than an append: silently adding a second table would be worse than not updating.
     */
    private fun writeIntoReadme(table: String) {
        val readme = File(System.getProperty("user.dir")).resolveSibling("README.md")
            .takeIf { it.exists() }
            ?: File("README.md").takeIf { it.exists() }
            ?: error("README.md not found from ${System.getProperty("user.dir")}")
        val text = readme.readText()
        val start = text.indexOf(START_MARKER)
        val end = text.indexOf(END_MARKER)
        check(start >= 0 && end > start) { "the compatibility markers are missing from ${readme.path}" }
        readme.writeText(
            text.substring(0, start + START_MARKER.length) + "\n" + table + text.substring(end),
        )
        println("wrote the compatibility table into ${readme.path}")
    }

    private companion object {
        const val START_MARKER = "<!-- qdrant-matrix:start -->"
        const val END_MARKER = "<!-- qdrant-matrix:end -->"

        /**
         * The four most recent minors, newest first. Overridable so a release can widen the window
         * without a code change.
         */
        val VERSIONS: List<String> = System.getenv("KDRANT_QDRANT_VERSIONS")
            ?.split(',')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?: listOf("v1.21.0", "v1.20.4", "v1.19.2", "v1.18.3")
    }
}
