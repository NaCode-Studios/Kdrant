import org.gradle.api.tasks.testing.logging.TestExceptionFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.dokka)
    alias(libs.plugins.dokka.javadoc)
    alias(libs.plugins.maven.publish)
}

kotlin {
    jvmToolchain(17)
    explicitApi()
}

dependencies {
    // No dependency on the core: the processor names its classes in the code it writes, and a build tool that
    // brought the client onto the processor path would tie the version of one to the version of the other.
    implementation(libs.ksp.api)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    // KSP and the compiler, run on real source: the generated code has to compile, and a call site that uses
    // the old name of a property has to stop compiling.
    testImplementation(libs.ksp.embeddable)
    testImplementation(libs.ksp.common.deps)
    testImplementation(libs.kotlin.compiler.embeddable)
    testRuntimeOnly(libs.kotlin.serialization.compiler)
    testImplementation(project(":kdrant-core"))
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = TestExceptionFormat.FULL
    }
}

mavenPublishing {
    publishToMavenCentral(automaticRelease = true)
    signAllPublications()
    coordinates("io.github.nacode-studios", "kdrant-ksp", version.toString())
    pom {
        name.set("Kdrant typed payload keys")
        description.set(
            "A KSP processor for Kdrant, the coroutine-first Kotlin client for the Qdrant vector database: " +
                "generates the payload keys, index declarations and typed filter entries of a data class, " +
                "so renaming a property fails the build where a filter used it. The processor runs on the JVM, " +
                "and what it generates compiles for every target kdrant-core has.",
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
