package io.kest.ksp

import com.google.devtools.ksp.getDeclaredFunctions
import com.google.devtools.ksp.isPublic
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.KSClassDeclaration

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
            // a handler parameter whose type is still unresolved would be written as an error type: wait for the next round
            val unresolved = info.allProviders.filter { unresolvedHandlerParam(it.decl) }
            if (unresolved.isNotEmpty()) {
                env.logger.warn("@Module ${decl.fqn} waits for the next round: a handler in ${unresolved.joinToString { it.decl.simpleName.asString() }} has a parameter type KSP cannot resolve yet", decl)
                env.deferred += decl
                continue
            }
            val name = decl.simpleName.asString() + "_Kest"
            env.generatedLookups += decl.fqn + "_Kest"
            env.codegen.createNewFile(deps, decl.packageName.asString(), name).bufferedWriter().use {
                it.write(generateDescriptor(info, graph))
            }
            done += decl.fqn
        }
    }

    /** True when a `@Discoverable` handler of [decl] takes a parameter whose type cannot be written yet (an error type, e.g. a class not generated so far). */
    private fun unresolvedHandlerParam(decl: KSClassDeclaration): Boolean =
        decl.getDeclaredFunctions().any { fn ->
            fn.isPublic() &&
                fn.annotations.any { a -> (a.annotationType.resolve().declaration as? KSClassDeclaration)?.annotation(DISCOVERABLE) != null } &&
                fn.parameters.any { p -> !p.type.resolve().isDenotable() }
        }
}

private const val DISCOVERABLE = "io.kest.core.Discoverable"
