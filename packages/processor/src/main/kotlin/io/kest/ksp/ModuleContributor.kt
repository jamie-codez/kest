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
            // a handler parameter type that is still unresolved would be written as an error type: wait for the next round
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
     * The parameters of the `@Discoverable` handlers of [decl] whose types cannot be written yet: a parameter that is not denotable (an
     * error type, e.g. a class not generated so far). Return types are not checked. An error return type is written as `null`, which is
     * harmless where the return type is unused (an advice, a plain HTTP route), so deferring on it would fail builds that pass today.
     */
    private fun unresolvedHandlerTypes(decl: KSClassDeclaration): List<String> =
        decl.getDeclaredFunctions().filter { fn ->
            fn.isPublic() && fn.annotations.any { a -> (a.annotationType.resolve().declaration as? KSClassDeclaration)?.annotation(DISCOVERABLE) != null }
        }.flatMap { fn ->
            val where = "${decl.simpleName.asString()}.${fn.simpleName.asString()}"
            fn.parameters.filter { p -> !p.type.resolve().isDenotable() }.map { p -> "$where parameter '${p.name?.asString() ?: "?"}'" }
        }.toList()
}

private const val DISCOVERABLE = "io.kest.core.Discoverable"
