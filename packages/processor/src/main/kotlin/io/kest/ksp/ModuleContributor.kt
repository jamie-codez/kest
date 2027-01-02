package io.kest.ksp

import com.google.devtools.ksp.getDeclaredFunctions
import com.google.devtools.ksp.isPublic
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSType

/** @Module graph validation + `<Module>_Kest` descriptors (providers, controllers, routes). */
class ModuleContributor : Contributor {
    private val done = HashSet<String>()

    override fun process(resolver: Resolver, env: Env) {
        val sources = resolver.getSymbolsWithAnnotation(MODULE)
            .filterIsInstance<KSClassDeclaration>()
            .filter { it.fqn !in done }
            .toList()
        if (sources.isEmpty()) return

        val report: (String, KSClassDeclaration?) -> Unit = { msg, at -> env.logger.error(msg, at) }

        val nested = sources.filter { it.parentDeclaration != null }
        nested.forEach { report("@Module ${it.fqn} must be a top-level class", it) }

        val graph = ModuleGraph.load(sources, report)
        val valid = validate(graph, sources.map { it.fqn }.toSet(), report) && nested.isEmpty()
        if (!valid) return // errors are already logged; the build fails after this round

        val files = sources.mapNotNull { it.containingFile }.toTypedArray()
        val deps = Dependencies(aggregating = true, *files)   // output depends on imported modules too, so be conservative
        for (decl in sources) {
            val info = graph.modules[decl.fqn]
            if (info == null) {
                env.logger.error("@Module ${decl.fqn} is missing from the module graph, so no descriptor was written", decl)
                continue
            }
            // a handler type that is still unresolved would be written as an error type (or as no return type): wait for the next round
            val unresolved = info.allProviders.flatMap { unresolvedHandlerTypes(it.decl) }
            if (unresolved.isNotEmpty()) {
                val why = "a handler has a type KSP cannot resolve yet: ${unresolved.joinToString()}"
                env.logger.warn("@Module ${decl.fqn} waits for the next round: $why", decl)
                env.waiting[decl.fqn] = decl to why
                env.deferred += decl
                continue
            }
            env.waiting.remove(decl.fqn)
            val name = decl.simpleName.asString() + "_Kest"
            env.generatedLookups += decl.fqn + "_Kest"
            env.codegen.createNewFile(deps, decl.packageName.asString(), name).bufferedWriter().use {
                it.write(generateDescriptor(info, graph))
            }
            done += decl.fqn
        }
    }

    /**
     * The types of the `@Discoverable` handlers of [decl] that cannot be written yet: a parameter that is not denotable (an error type,
     * e.g. a class not generated so far), or a return type that contains an error type. A return type of `Publisher<Order>` that KSP
     * cannot resolve became `null` in the descriptor, so the schema later reported "has no return type".
     */
    private fun unresolvedHandlerTypes(decl: KSClassDeclaration): List<String> =
        decl.getDeclaredFunctions().filter { fn ->
            fn.isPublic() && fn.annotations.any { a -> (a.annotationType.resolve().declaration as? KSClassDeclaration)?.annotation(DISCOVERABLE) != null }
        }.flatMap { fn ->
            val where = "${decl.simpleName.asString()}.${fn.simpleName.asString()}"
            val params = fn.parameters.filter { p -> !p.type.resolve().isDenotable() }.map { p -> "$where parameter '${p.name?.asString() ?: "?"}'" }
            val result = if (fn.returnType?.resolve()?.hasErrorType() == true) listOf("$where return type") else emptyList()
            params + result
        }.toList()
}

/** True when the type, or a type argument of it, is one KSP could not resolve. A type parameter is not an error, so it stays as it was. */
private fun KSType.hasErrorType(): Boolean = isError || arguments.any { it.type?.resolve()?.hasErrorType() == true }

private const val DISCOVERABLE = "io.kest.core.Discoverable"
