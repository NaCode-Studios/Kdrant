plugins {
    `java-platform`
    alias(libs.plugins.maven.publish)
}

// group and version are inherited from the root `subprojects { }` block.

dependencies {
    constraints {
        api("io.github.nacode-studios:kdrant-core:${project.version}")
        // kdrant-core is multiplatform: a Gradle consumer resolves the right variant from the
        // kdrant-core coordinate, but a Maven consumer names the JVM artifact directly and would
        // otherwise get no constraint from this platform.
        api("io.github.nacode-studios:kdrant-core-jvm:${project.version}")
        // kdrant-transport-rest is multiplatform from 2.1.0, for the same reason kdrant-core is:
        // a Maven consumer names the JVM artifact directly and gets no constraint from the root one.
        api("io.github.nacode-studios:kdrant-transport-rest:${project.version}")
        api("io.github.nacode-studios:kdrant-transport-rest-jvm:${project.version}")
        api("io.github.nacode-studios:kdrant-transport-grpc:${project.version}")
        api("io.github.nacode-studios:kdrant-spring-boot-starter:${project.version}")
        api("io.github.nacode-studios:kdrant-spring-ai:${project.version}")
        api("io.github.nacode-studios:kdrant-langchain4j:${project.version}")
        api("io.github.nacode-studios:kdrant-micrometer:${project.version}")
        api("io.github.nacode-studios:kdrant-otel:${project.version}")
        api("io.github.nacode-studios:kdrant-koog:${project.version}")
        api("io.github.nacode-studios:kdrant-migrate:${project.version}")
        api("io.github.nacode-studios:kdrant-migrate-jvm:${project.version}")
        api("io.github.nacode-studios:kdrant-inmemory:${project.version}")
        api("io.github.nacode-studios:kdrant-inmemory-jvm:${project.version}")
        api("io.github.nacode-studios:kdrant-ksp:${project.version}")
    }
}

mavenPublishing {
    publishToMavenCentral(automaticRelease = true)
    signAllPublications()
    coordinates("io.github.nacode-studios", "kdrant-bom", version.toString())
    pom {
        name.set("Kdrant BOM")
        description.set(
            "Bill of Materials for Kdrant, the coroutine-first Kotlin client for the Qdrant vector " +
                "database: import it to keep every Kdrant module on a single, aligned version.",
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
