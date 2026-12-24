import com.google.protobuf.gradle.id
import org.gradle.api.tasks.testing.logging.TestExceptionFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.protobuf)
    alias(libs.plugins.dokka)
    alias(libs.plugins.dokka.javadoc)
    alias(libs.plugins.maven.publish)
}

kotlin {
    jvmToolchain(17)
    explicitApi()

    // This module compiles in one unit with the stubs protoc generates from the vendored `.proto`
    // files, and Qdrant marks its own superseded RPCs — Search, Recommend, Discover and their batch
    // and group variants — `option deprecated = true`. The generated Kotlin carries the annotation
    // through, so the repository-wide `allWarningsAsErrors` fails on eight functions this engine
    // deliberately never calls, in code nobody here wrote.
    //
    // The alternative would be to edit the vendored proto, which is the one thing
    // `src/main/proto/README.md` forbids: an edited vendored file cannot be diffed against upstream,
    // and `verifyVendoredQdrant` now enforces that. So the diagnostic is dropped rather than the
    // policy: every other warning class still fails this module's build.
    compilerOptions {
        freeCompilerArgs.add("-Xwarning-level=DEPRECATION:disabled")
    }
}

dependencies {
    api(project(":kdrant-core"))

    // grpc-kotlin generates suspend functions and Flows, which is why the stubs are generated here
    // rather than taken from io.qdrant:client: adapting ListenableFuture back into coroutines is the
    // shape this library exists to avoid.
    api(libs.grpc.protobuf)
    api(libs.grpc.stub)
    api(libs.grpc.kotlin.stub)
    api(libs.protobuf.kotlin)
    // OkHttp rather than netty-shaded. The shaded Netty jar is roughly 9 MB on its own, most of what
    // the README's footprint table charges to the official client.
    implementation(libs.grpc.okhttp)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.grpc.inprocess)
    // Certificates made in memory for the trust tests. Test-only: it must never reach a published POM.
    testImplementation(libs.ktor.network.tls.certificates)

    // The shared client contract, run here against the same real Qdrant the REST engine is held to.
    testImplementation(project(":kdrant-testkit"))
    testImplementation(platform(libs.testcontainers.bom))
    testImplementation(libs.testcontainers.qdrant)
}

// Resolved before the protobuf { } block: inside it the extension receiver shadows the catalog accessor.
val protocArtifact = libs.protobuf.protoc.get().toString()
val grpcJavaPlugin = libs.protoc.gen.grpc.java.get().toString()
val grpcKotlinPlugin = "${libs.protoc.gen.grpc.kotlin.get()}:jdk8@jar"

protobuf {
    protoc { artifact = protocArtifact }
    plugins {
        id("grpc") { artifact = grpcJavaPlugin }
        id("grpckt") { artifact = grpcKotlinPlugin }
    }
    generateProtoTasks {
        all().forEach { task ->
            task.plugins {
                id("grpc")
                id("grpckt")
            }
            task.builtins {
                id("kotlin")
            }
        }
    }
}

tasks.test {
    useJUnitPlatform()
    // Each integration class starts its own Qdrant on its own ports, so classes can overlap. Methods
    // stay in order: the cluster suite stops a node partway through and cannot share it.
    systemProperty("junit.jupiter.execution.parallel.enabled", "true")
    systemProperty("junit.jupiter.execution.parallel.mode.default", "same_thread")
    systemProperty("junit.jupiter.execution.parallel.mode.classes.default", "concurrent")
    systemProperty("junit.jupiter.execution.parallel.config.strategy", "fixed")
    systemProperty("junit.jupiter.execution.parallel.config.fixed.parallelism", "4")
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = TestExceptionFormat.FULL
    }
}

mavenPublishing {
    publishToMavenCentral(automaticRelease = true)
    signAllPublications()
    coordinates("io.github.nacode-studios", "kdrant-transport-grpc", version.toString())
    pom {
        name.set("Kdrant gRPC transport")
        description.set(
            "The opt-in gRPC engine for Kdrant, the coroutine-first Kotlin client for the Qdrant vector " +
                "database. REST remains the default; reach for this when throughput or streaming is the " +
                "bottleneck. JVM only, because it is built on grpc-java.",
        )
        inceptionYear.set("2026")
        url.set("https://github.com/NaCode-Studios/Kdrant")
        licenses {
            license {
                name.set("The Apache License, Version 2.0")
                url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
            }
        }
        developers {
            developer {
                id.set("NaCode-Studios")
                name.set("NaCode Studios")
                url.set("https://github.com/NaCode-Studios")
            }
        }
        scm {
            url.set("https://github.com/NaCode-Studios/Kdrant")
            connection.set("scm:git:https://github.com/NaCode-Studios/Kdrant.git")
            developerConnection.set("scm:git:ssh://git@github.com/NaCode-Studios/Kdrant.git")
        }
    }
}
