package dev.kdrant.ksp

import com.google.devtools.ksp.impl.KotlinSymbolProcessing
import com.google.devtools.ksp.processing.KSPJvmConfig
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.symbol.KSNode
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSourceLocation
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.jetbrains.kotlin.config.Services
import java.io.File
import java.net.URLClassLoader

/** What a build of some source came to: the keys KSP wrote, and what either of the two had to say. */
internal class Build(val generated: String, val errors: List<String>, private val classes: File) {

    /** Calls the top-level function [name] of `Source.kt`, which takes nothing and returns a string. */
    fun call(name: String): String =
        URLClassLoader(arrayOf(classes.toURI().toURL()), javaClass.classLoader).use {
            it.loadClass("shop.SourceKt").getMethod(name).invoke(null) as String
        }
}

/** Runs KSP and then the compiler over one file in the package `shop`, as Gradle would in a module of its own. */
internal fun build(directory: File, source: String): Build {
    val sources = File(directory, "src").apply { mkdirs() }
    File(sources, "Source.kt").writeText("package shop\n\n$IMPORTS\n$source")
    val generated = File(directory, "generated").apply { mkdirs() }
    val classes = File(directory, "classes").apply { mkdirs() }
    val errors = mutableListOf<String>()
    process(directory, sources, generated, errors)
    if (errors.isEmpty()) compile(listOf(sources, generated), classes, errors)
    val written = generated.walk().filter { it.isFile }.sorted().joinToString("\n") { it.readText() }
    return Build(written, errors, classes)
}

private fun process(directory: File, sources: File, generated: File, errors: MutableList<String>) {
    val config = KSPJvmConfig.Builder().apply {
        moduleName = "shop"
        sourceRoots = listOf(sources)
        libraries = CLASSPATH
        jdkHome = File(System.getProperty("java.home"))
        jvmTarget = "17"
        languageVersion = "2.2"
        apiVersion = "2.2"
        projectBaseDir = directory
        outputBaseDir = File(directory, "ksp")
        cachesDir = File(directory, "caches")
        classOutputDir = File(directory, "ksp/classes")
        javaOutputDir = File(directory, "ksp/java")
        resourceOutputDir = File(directory, "ksp/resources")
        kotlinOutputDir = generated
    }.build()
    val logger = object : KSPLogger {
        override fun error(message: String, symbol: KSNode?) {
            errors += message
        }
        override fun exception(e: Throwable) {
            errors += e.stackTraceToString()
        }
        override fun info(message: String, symbol: KSNode?) = Unit
        override fun logging(message: String, symbol: KSNode?) = Unit
        override fun warn(message: String, symbol: KSNode?) = Unit
    }
    KotlinSymbolProcessing(config, listOf(TypedPayloadProcessorProvider()), logger).execute()
}

/** Warnings count as errors: a consumer may build that way, and cannot edit what is generated. */
private fun compile(sources: List<File>, classes: File, errors: MutableList<String>) {
    val collector = object : MessageCollector {
        override fun clear() = Unit
        override fun hasErrors(): Boolean = errors.isNotEmpty()
        override fun report(
            severity: CompilerMessageSeverity,
            message: String,
            location: CompilerMessageSourceLocation?,
        ) {
            val counts = severity.isError || severity == CompilerMessageSeverity.WARNING
            if (counts) errors += "${location?.lineContent?.trim().orEmpty()}: $message"
        }
    }
    val arguments = K2JVMCompilerArguments().apply {
        freeArgs = sources.map { it.path }
        destination = classes.path
        classpath = CLASSPATH.joinToString(File.pathSeparator)
        pluginClasspaths = CLASSPATH.map { it.path }.filter { "kotlin-serialization-compiler" in it }.toTypedArray()
        jvmTarget = "17"
        noStdlib = true
        noReflect = true
        explicitApi = "strict"
    }
    K2JVMCompiler().exec(collector, Services.EMPTY, arguments)
}

private val CLASSPATH = System.getProperty("java.class.path").split(File.pathSeparator).map(::File).filter { it.exists() }

private val IMPORTS = """
    import dev.kdrant.dsl.filter
    import dev.kdrant.kdrantJson
    import dev.kdrant.model.Filter
    import dev.kdrant.model.GeoPoint
    import dev.kdrant.payload.IndexType
    import dev.kdrant.payload.Indexed
    import dev.kdrant.payload.TypedPayload
    import kotlinx.serialization.SerialName
    import kotlinx.serialization.Serializable
    import kotlinx.serialization.Transient
    import kotlinx.serialization.encodeToString
    import kotlinx.serialization.json.jsonObject
""".trimIndent()
