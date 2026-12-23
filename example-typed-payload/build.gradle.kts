import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

// Not published. It shows how a multiplatform build runs the processor, and it is the proof that what comes out
// compiles for every target the core is published for: the list below is the core's own.
kotlin {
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
        commonMain {
            // Where the processor writes the keys of the classes in commonMain.
            kotlin.srcDir(layout.buildDirectory.dir("generated/ksp/metadata/commonMain/kotlin"))
            dependencies {
                implementation(project(":kdrant-core"))
            }
        }
        commonTest.dependencies {
            implementation(project(":kdrant-inmemory"))
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(17)) }
}

dependencies {
    // Once, over the common code. Running it for each target would write the same keys nine times, in source
    // sets the common code cannot see.
    add("kspCommonMainMetadata", project(":kdrant-ksp"))
}

// Everything that reads the sources of commonMain waits for the keys to be among them.
val generateKeys = "kspCommonMainKotlinMetadata"
tasks.configureEach {
    val reads = this is KotlinCompilationTask<*> || name.startsWith("ksp") || name.startsWith("runKtlint")
    if (reads && name != generateKeys) dependsOn(generateKeys)
}
