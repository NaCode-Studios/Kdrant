import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.dokka)
    alias(libs.plugins.maven.publish)
}

kotlin {
    explicitApi()

    // Built for every target the core is, because the code under test runs there too. It depends on the core
    // and on nothing else: a test double that brings an HTTP client along is one more thing to exclude.
    jvm {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    iosArm64()
    iosSimulatorArm64()
    iosX64()
    macosArm64()
    macosX64()
    linuxArm64()
    linuxX64()
    mingwX64()

    sourceSets {
        commonMain.dependencies {
            api(project(":kdrant-core"))
        }
        // The client contract without its JUnit wrapper, so a native test binary walks the same cases.
        commonTest.dependencies {
            implementation(project(":kdrant-testkit"))
            implementation(libs.kotlinx.coroutines.test)
        }
        jvmTest.dependencies {
            implementation(project.dependencies.platform(libs.junit.bom))
            implementation(libs.junit.jupiter)
            runtimeOnly(libs.junit.platform.launcher)
            // A server to disagree with.
            implementation(project(":kdrant-transport-rest"))
            implementation(project.dependencies.platform(libs.testcontainers.bom))
            implementation(libs.testcontainers.qdrant)
        }
    }
}

java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(17)) }
}

tasks.named<Test>("jvmTest") {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = TestExceptionFormat.FULL
    }
}

mavenPublishing {
    publishToMavenCentral(automaticRelease = true)
    signAllPublications()
    coordinates("io.github.nacode-studios", "kdrant-inmemory", version.toString())
    pom {
        name.set("Kdrant in memory")
        description.set(
            "An in-memory transport for Kdrant, the coroutine-first Kotlin client for the Qdrant vector " +
                "database: tests that upsert, filter, search and scroll with nothing running. Held to the " +
                "client contract the real engines are held to, and refuses by name what it does not do. Runs on " +
                "the JVM, iOS, macOS, Linux and Windows.",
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
