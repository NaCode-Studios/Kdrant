import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.util.Locale
import kotlin.math.abs

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.jmh)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    jmhImplementation(project(":kdrant-transport-rest"))
    // The gRPC engine, so the comparison can separate the protocol from the client. Without a
    // Kdrant-over-gRPC row, every gap against the official client is a gap against gRPC and nothing
    // can be concluded about either.
    jmhImplementation(project(":kdrant-transport-grpc"))
    jmhImplementation(libs.kotlinx.coroutines.core)

    // The competitor's artifact, so the comparison is run rather than argued. It is a benchmark
    // dependency and only that: this module publishes nothing, so it cannot reach a consumer's
    // classpath, and the check below fails the build if it ever appears anywhere else.
    jmhImplementation(libs.qdrant.client)
    jmhImplementation(libs.grpc.okhttp)
    // protobuf-java and Guava come in transitively but the Kotlin compiler needs them on the compile
    // classpath to see through the official client's generated message hierarchy.
    jmhImplementation(libs.protobuf.java)
    jmhImplementation(libs.guava)
}

// A dependency added for a measurement must not become a dependency of the library. The benchmark
// module is not published, which is the real guarantee; this is the check that says so out loud, on
// every build, so nobody has to remember why `io.qdrant:client` is in the version catalog.
val verifyCompetitorStaysInBenchmarks by tasks.registering {
    description = "Fails if the official Qdrant client reaches a configuration outside the benchmarks."
    group = "verification"
    doLast {
        require(!project.plugins.hasPlugin("com.vanniktech.maven.publish")) {
            "benchmarks publishes now, and it depends on io.qdrant:client. One of those has to change."
        }
    }
}
tasks.named("check") { dependsOn(verifyCompetitorStaysInBenchmarks) }

// What each client adds to an application, resolved rather than remembered. The README's comparison row is
// written from this, and `check` fails when a dependency bump has moved either figure out of the band.
fun footprintOf(name: String, dependency: Any): Provider<Map<String, Long>> {
    val classpath = configurations.create(name) {
        isCanBeConsumed = false
        attributes {
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
            attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
        }
    }
    dependencies.add(name, dependency)
    return classpath.elements.map { files -> files.associate { it.asFile.name to it.asFile.length() } }
}

val footprints = mapOf(
    "kdrant" to footprintOf("restFootprint", project(":kdrant-transport-rest")),
    "official" to footprintOf("officialFootprint", libs.qdrant.client),
)

/** The two cells of the README's row, each after its marker, so that writing them is a command and not an edit. */
val footprintCell = Regex("""(<!-- footprint:(\w+) -->)[^|]*""")

/** The part of each stack worth naming: what a Kotlin application has anyway, and what a gRPC one is made of. */
val footprintParts = mapOf(
    "kdrant" to ("the Kotlin standard library and coroutines" to listOf("kotlin-stdlib-", "kotlinx-coroutines-core-")),
    "official" to ("shaded Netty" to listOf("grpc-netty-shaded-")),
)

fun describeFootprint(client: String, jars: Map<String, Long>): String {
    val megabytes = { bytes: Long -> "%.1f MB".format(Locale.ROOT, bytes / 1e6) }
    val (what, prefixes) = footprintParts.getValue(client)
    val part = jars.filterKeys { jar -> prefixes.any(jar::startsWith) }.values.sum()
    return "${megabytes(jars.values.sum())} in ${jars.size} jars, ${megabytes(part)} of it $what"
}

val readme = rootProject.layout.projectDirectory.file("README.md")
val officialVersion = libs.versions.qdrantClient

tasks.register("updateFootprint") {
    description = "Writes the footprint row of the README's comparison from the two resolved classpaths."
    group = "verification"
    val sizes = footprints
    val file = readme.asFile
    val official = officialVersion
    inputs.files(configurations["restFootprint"], configurations["officialFootprint"])
    doLast {
        sizes.forEach { (client, jars) ->
            println("$client: ${describeFootprint(client, jars.get())}")
            jars.get().entries.sortedByDescending { it.value }.forEach { println("  ${it.value}\t${it.key}") }
        }
        val text = file.readText().replace(footprintCell) { cell ->
            "${cell.groupValues[1]} ${describeFootprint(cell.groupValues[2], sizes.getValue(cell.groupValues[2]).get())} "
        }
        file.writeText(text.replace(Regex("""io\.qdrant:client:[\d.]+"""), "io.qdrant:client:${official.get()}"))
    }
}

val verifyFootprint by tasks.registering {
    description = "Fails when a resolved classpath is more than 5% away from what the README says it weighs."
    group = "verification"
    val sizes = footprints
    val file = readme.asFile
    val official = officialVersion
    inputs.files(configurations["restFootprint"], configurations["officialFootprint"], file)
    doLast {
        val text = file.readText()
        val stated = footprintCell.findAll(text).associate { cell ->
            cell.groupValues[2] to Regex("""([\d.]+) MB""").find(cell.value)?.groupValues?.get(1)?.toDouble()
        }
        val wrong = sizes.mapNotNull { (client, jars) ->
            val resolved = jars.get().values.sum() / 1e6
            val said = stated[client]
            val fits = said != null && abs(resolved - said) <= said * 0.05
            if (fits) null else "$client resolves to %.1f MB and the README says %s".format(Locale.ROOT, resolved, said)
        }
        require(wrong.isEmpty() && "io.qdrant:client:${official.get()}" in text) {
            "run ./gradlew :benchmarks:updateFootprint and look at what changed. The README compares with " +
                "io.qdrant:client:${official.get()}. $wrong"
        }
    }
}
tasks.named("check") { dependsOn(verifyFootprint) }

// Short on purpose: the workflow repeats the harness on ten machines and takes the median, and a second minute
// on the same machine says less than the same minute on another.
jmh {
    warmupIterations.set(2)
    iterations.set(5)
    warmup.set("5s")
    timeOnIteration.set("5s")
    fork.set(1)
    resultFormat.set("JSON")
    // JMH leaves out a benchmark that threw and calls the run a success. Red, the machine can be run again alone.
    failOnError.set(true)
    providers.gradleProperty("jmh.includes").orNull?.let { includes.set(it.split(",")) }
}

/** The p50 of every benchmark, one value per machine, from the result files under a directory. */
fun p50PerMachine(results: File): Map<String, List<Double>> =
    results.walkTopDown().filter { it.name == "results.json" }.sorted()
        .flatMap { (JsonSlurper().parse(it) as List<*>).filterIsInstance<Map<*, *>>() }
        .groupBy(
            { (it["benchmark"] as String).removePrefix("dev.kdrant.benchmark.") },
            { ((it["primaryMetric"] as Map<*, *>)["scorePercentiles"] as Map<*, *>)["50.0"].toString().toDouble() },
        ).toSortedMap()

fun median(values: List<Double>): Double =
    values.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }

/**
 * How far apart two runs of the same code can land, from the machines of one run: every way of splitting them
 * into two halves is two runs that differ by nothing but the machines, and the band is the widest gap between
 * the medians of any such pair. A run has twice the machines a half has, so it errs towards staying quiet.
 */
fun bandOf(values: List<Double>): Double {
    val half = values.size / 2
    fun splits(from: Int, taken: List<Int>): Sequence<List<Int>> = sequence {
        if (taken.size == half) yield(taken)
        else for (next in from until values.size) yieldAll(splits(next + 1, taken + next))
    }
    return splits(0, emptyList()).maxOf { chosen ->
        val one = median(chosen.map(values::get))
        val other = median(values.indices.filterNot(chosen::contains).map(values::get))
        maxOf(one, other) / minOf(one, other) - 1
    }
}

tasks.register("compareBenchmarks") {
    description = "Compares the JMH results under -Pjmh.results with benchmarks/baseline.json, and reports what moved."
    group = "verification"
    val results = providers.gradleProperty("jmh.results").map { rootProject.file(it) }
    val described = listOf("run", "commit", "qdrant").associateWith { providers.gradleProperty("jmh.$it") }
    val baselineFile = layout.projectDirectory.file("baseline.json").asFile
    val reports = layout.buildDirectory.dir("reports/benchmarks")
    doLast {
        val measured = p50PerMachine(results.get())
        require(measured.isNotEmpty()) { "no results.json under ${results.get()}" }
        val machines = measured.values.maxOf { it.size }
        require(machines >= 4 && measured.values.all { it.size == machines }) {
            "a comparison takes the same benchmarks from at least four machines, and these gave " +
                measured.mapValues { it.value.size }
        }

        // What `acceptBaseline` would be if it were a task: the file, ready to be committed, naming its run.
        val candidate = described.mapValues { it.value.orNull } + mapOf(
            "machines" to machines,
            "p50" to measured.mapValues { (_, values) ->
                mapOf("ms" to median(values), "band" to bandOf(values), "perMachine" to values)
            },
        )
        val out = reports.get().asFile.apply { mkdirs() }
        out.resolve("baseline.json").writeText(JsonOutput.prettyPrint(JsonOutput.toJson(candidate)) + "\n")

        val baseline = baselineFile.takeIf { it.exists() }?.let { JsonSlurper().parse(it) as Map<*, *> }
        val before = (baseline?.get("p50") as? Map<*, *>).orEmpty()
        val milliseconds = { value: Double -> "%.2f ms".format(Locale.ROOT, value) }
        val percent = { value: Double -> "%+.1f%%".format(Locale.ROOT, value * 100) }
        val moved = mutableListOf<String>()
        val report = buildString {
            appendLine("| p50 | Baseline | This run | Change | Band | |")
            appendLine("| --- | --- | --- | --- | --- | --- |")
            (measured.keys + before.keys.map { it as String }).toSortedSet().forEach { name ->
                val old = before[name] as? Map<*, *>
                val now = measured[name]?.let(::median)
                if (old == null || now == null) {
                    appendLine("| `$name` | | ${now?.let(milliseconds) ?: ""} | | | ${if (old == null) "new" else "gone"} |")
                    return@forEach
                }
                val was = old["ms"].toString().toDouble()
                val band = maxOf(old["band"].toString().toDouble(), bandOf(measured.getValue(name)))
                val change = now / was - 1
                val outside = maxOf(now, was) / minOf(now, was) - 1 > band
                if (outside) moved += name
                appendLine(
                    "| `$name` | ${milliseconds(was)} | ${milliseconds(now)} | ${percent(change)} | " +
                        "${percent(band).replace('+', '±')} | ${if (outside) "**moved**" else ""} |",
                )
            }
            appendLine()
            appendLine(
                when {
                    baseline == null -> "There is no baseline yet to compare with."
                    moved.isEmpty() -> "Nothing moved out of its band, against ${baseline["run"]}."
                    else ->
                        "${moved.size} moved out of the band, against ${baseline["run"]}. Where the rows of the " +
                            "official client moved with the others, it was the machines or Qdrant and not Kdrant."
                },
            )
        }
        out.resolve("comparison.md").writeText(report)
        println(report)
    }
}

// Recall is a share and not a time, so it is a program rather than a JMH benchmark.
tasks.register<JavaExec>("recallStudy") {
    description = "Prints recall@10 for a set of index settings against the Qdrant at QDRANT_HOST:QDRANT_PORT."
    group = "verification"
    classpath = sourceSets["jmh"].runtimeClasspath
    mainClass = "dev.kdrant.benchmark.RecallStudyKt"
}
