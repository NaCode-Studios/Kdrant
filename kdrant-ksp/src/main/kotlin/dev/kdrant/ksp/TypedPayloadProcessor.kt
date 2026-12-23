package dev.kdrant.ksp

import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.processing.SymbolProcessorProvider
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration

/** Entry point KSP finds through `META-INF/services`. */
public class TypedPayloadProcessorProvider : SymbolProcessorProvider {
    override fun create(environment: SymbolProcessorEnvironment): SymbolProcessor =
        TypedPayloadProcessor(environment)
}

/** Writes one file of keys for each class annotated with `@TypedPayload`. */
internal class TypedPayloadProcessor(private val environment: SymbolProcessorEnvironment) : SymbolProcessor {

    override fun process(resolver: Resolver): List<KSAnnotated> {
        val (ready, waiting) = resolver.getSymbolsWithAnnotation(Names.TYPED_PAYLOAD)
            .filterIsInstance<KSClassDeclaration>()
            .partition { it.isResolved() }
        ready.forEach(::generate)
        // A type another processor has yet to write. KSP reports the ones that never turn up.
        return waiting
    }

    private fun generate(declaration: KSClassDeclaration) {
        val payload = PayloadReader(environment.logger).read(declaration) ?: return
        // One class in, one file out, so an edit elsewhere does not run this again.
        val source = Dependencies(aggregating = false, *listOfNotNull(declaration.containingFile).toTypedArray())
        environment.codeGenerator.createNewFile(source, payload.packageName, payload.keysName)
            .bufferedWriter().use { it.write(payload.toKotlin()) }
    }
}
