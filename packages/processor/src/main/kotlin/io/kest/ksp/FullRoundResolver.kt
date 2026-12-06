package io.kest.ksp

import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.symbol.KSFile
import com.google.devtools.ksp.symbol.KSFunctionDeclaration

/**
 * The resolver for a round that re-runs every contributor after [MappedTypesContributor] wrote classes. KSP reports only the files
 * generated in the last round as new, so without this the contributors would miss every class written by the user. Here every
 * source file counts as new and every annotated symbol is found.
 */
internal class FullRoundResolver(private val d: Resolver) : Resolver by d {
    override fun getNewFiles(): Sequence<KSFile> = d.getAllFiles()

    override fun getSymbolsWithAnnotation(annotationName: String, inDepth: Boolean): Sequence<KSAnnotated> =
        d.getAllFiles().flatMap { f -> f.declarations.flatMap { walk(it) } }.filter { s ->
            s.annotations.any { it.annotationType.resolve().declaration.qualifiedName?.asString() == annotationName }
        }

    /** The declaration, its parameters and everything nested in it. */
    private fun walk(decl: KSDeclaration): Sequence<KSAnnotated> = sequence {
        yield(decl)
        if (decl is KSClassDeclaration) {
            decl.primaryConstructor?.parameters?.forEach { yield(it) }
            decl.declarations.forEach { yieldAll(walk(it)) }
        }
        if (decl is KSFunctionDeclaration) decl.parameters.forEach { yield(it) }
    }
}
