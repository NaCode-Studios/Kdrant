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

jmh {
    warmupIterations.set(3)
    iterations.set(5)
    fork.set(1)
}

// Recall is a share and not a time, so it is a program rather than a JMH benchmark.
tasks.register<JavaExec>("recallStudy") {
    description = "Prints recall@10 for a set of index settings against the Qdrant at QDRANT_HOST:QDRANT_PORT."
    group = "verification"
    classpath = sourceSets["jmh"].runtimeClasspath
    mainClass = "dev.kdrant.benchmark.RecallStudyKt"
}
