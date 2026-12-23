plugins {
    // Java and nothing else: a Kotlin plugin here would hide what a Java project has to bring.
    java
}

java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(17)) }
}

dependencies {
    implementation(project(":kdrant-transport-rest"))
    // The bridge itself. `future` was published as kotlinx-coroutines-jdk8 until it moved into the core.
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(project(":kdrant-inmemory"))
    testImplementation(project(":kdrant-testkit"))
}

tasks.withType<JavaCompile>().configureEach {
    // Without `try`, which warns that a client's `close()` is declared to throw anything, as AutoCloseable's is.
    options.compilerArgs.addAll(listOf("-Xlint:all,-processing,-classfile,-try", "-Werror"))
}

tasks.test {
    useJUnitPlatform()
}
