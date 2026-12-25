package io.kest.ksp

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
            val info = graph.modules[decl.fqn] ?: continue
            val name = decl.simpleName.asString() + "_Kest"
            env.generatedLookups += decl.fqn + "_Kest"
            env.codegen.createNewFile(deps, decl.packageName.asString(), name).bufferedWriter().use {
                it.write(generateDescriptor(info, graph))
            }
            done += decl.fqn
        }
    }
}
