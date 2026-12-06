package io.kest.ksp

import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSClassDeclaration

/** Everything reachable from the @Module classes being compiled (source modules plus compiled libs). */
class ModuleGraph(val modules: Map<String, ModuleInfo>) {
    private val exportedCache = HashMap<String, Set<String>>()

    /** Type names a module's importers can see: its exported providers, plus whatever re-exported modules export. */
    fun exportedKeys(m: ModuleInfo, guard: MutableSet<String> = HashSet()): Set<String> {
        exportedCache[m.fqn]?.let { return it }
        if (!guard.add(m.fqn)) return emptySet()
        val out = LinkedHashSet<String>()
        // framework convention: a global module that lists no exports makes every one of its providers global
        if (m.global && m.exports.isEmpty()) out += ownKeys(m)
        for (e in m.exports) {
            val asModule = modules[e.fqn]
            if (asModule != null) out += exportedKeys(asModule, guard) else out += e.fqn
        }
        exportedCache[m.fqn] = out
        return out
    }

    fun ownKeys(m: ModuleInfo): Set<String> = m.allProviders.flatMap { p -> p.keys.map { it.fqn } }.toSet()

    private val configurableMemo = HashMap<String, Boolean>()

    /**
     * True when a module imports, directly or through its imports, a `ConfigurableModule`: its definition is built at run time, so the
     * processor cannot know what it exports. Such a module's exports and dependencies are checked by the container when it starts instead.
     */
    fun reachesConfigurable(m: ModuleInfo, guard: MutableSet<String> = HashSet()): Boolean {
        configurableMemo[m.fqn]?.let { return it }
        if (!guard.add(m.fqn)) return false
        val reaches = (m.imports + m.forwardImports).any { i -> isConfigurable(i) || modules[i.fqn]?.let { reachesConfigurable(it, guard) } == true }
        configurableMemo[m.fqn] = reaches
        return reaches
    }

    private fun isConfigurable(d: KSClassDeclaration): Boolean =
        d.superTypes.any { it.resolve().declaration.qualifiedName?.asString() == "io.kest.core.ConfigurableModule" }

    fun globalKeys(): Set<String> = modules.values.filter { it.global }.flatMap { exportedKeys(it) }.toSet()

    fun visibleTo(m: ModuleInfo): Set<String> {
        val v = LinkedHashSet<String>()
        v += ownKeys(m)
        (m.imports + m.forwardImports).forEach { i -> modules[i.fqn]?.let { v += exportedKeys(it) } }
        v += globalKeys()
        return v
    }

    companion object {
        fun load(roots: List<KSClassDeclaration>, report: (String, KSClassDeclaration?) -> Unit): ModuleGraph {
            val loaded = LinkedHashMap<String, ModuleInfo>()
            val queue = ArrayDeque(roots)
            while (queue.isNotEmpty()) {
                val decl = queue.removeFirst()
                if (decl.fqn in loaded) continue
                val info = loadModule(decl) { report(it, decl) }
                if (info == null) { report("'${decl.fqn}' is imported as a module but is not annotated with @Module", null); continue }
                loaded[info.fqn] = info
                queue += info.imports; queue += info.forwardImports
            }
            return ModuleGraph(loaded)
        }
    }
}

/** Reports readable errors. Returns true if the graph is valid. */
fun validate(graph: ModuleGraph, sourceModules: Set<String>, report: (String, KSClassDeclaration?) -> Unit): Boolean {
    var ok = true
    fun fail(msg: String, at: KSClassDeclaration?) { ok = false; report(msg, at) }

    // 1) module import cycles
    val state = HashMap<String, Int>() // 1 = visiting, 2 = done
    fun dfs(m: ModuleInfo, path: List<String>) {
        when (state[m.fqn]) { 2 -> return; 1 -> { fail("Circular module import: ${(path + m.decl.simpleName.asString()).joinToString(" -> ")}", m.decl); return } }
        state[m.fqn] = 1
        m.imports.forEach { i -> graph.modules[i.fqn]?.let { dfs(it, path + m.decl.simpleName.asString()) } }
        state[m.fqn] = 2
    }
    graph.modules.values.forEach { dfs(it, emptyList()) }
    if (!ok) return false // visibility maths below assumes an acyclic graph

    // 2) provider classes must be constructible; one provider per key across the whole graph
    val owner = HashMap<String, Pair<ProviderInfo, ModuleInfo>>()
    for (m in graph.modules.values) for (p in m.allProviders) {
        if (p.factory == null && (p.decl.classKind != ClassKind.CLASS || p.decl.modifiers.any { it.name == "ABSTRACT" })) {
            fail("${p.fqn} (in ${m.decl.simpleName.asString()}) must be a concrete class to be a provider", m.decl)
        }
        for (k in p.keys) {
            val prev = owner[k.fqn]
            if (prev != null && prev.first.fqn != p.fqn) {
                fail("Both ${prev.first.fqn} (module ${prev.second.decl.simpleName.asString()}) and ${p.fqn} (module ${m.decl.simpleName.asString()}) " +
                    "are registered as ${k.fqn}. A type may have one provider; remove one, or bind them to different types.", m.decl)
            } else owner[k.fqn] = p to m
        }
    }

    // 3) exports must be something the module owns or an imported module (re-export)
    for (m in graph.modules.values) {
        val own = graph.ownKeys(m)
        val imported = (m.imports + m.forwardImports).map { it.fqn }.toSet()
        for (e in m.exports) {
            if (e.fqn !in own && e.fqn !in imported && !graph.reachesConfigurable(m)) {
                fail("${m.decl.simpleName.asString()} exports ${e.simpleName.asString()}, but does not provide it and does not import it as a module.", m.decl)
            }
        }
    }

    // 4) every dependency must be visible from the module that declares the provider
    for (m in graph.modules.values) {
        if (graph.reachesConfigurable(m)) continue          // what a ConfigurableModule provides is known only when the container starts
        val visible = graph.visibleTo(m)
        for (p in m.allProviders) for (d in p.deps) {
            if (d.type.fqn in visible || d.optional || d.token != null || d.expr != null || d.type.annotation(PROVIDED) != null) continue
            fail(missingDependencyMessage(graph, m, p, d), m.decl)
        }
    }

    // 5) constructor-injection cycles (`by inject()` is lazy, so it may legitimately form cycles)
    val byKey = HashMap<String, ProviderInfo>()
    graph.modules.values.forEach { m -> m.allProviders.forEach { p -> p.keys.forEach { byKey[it.fqn] = p } } }
    val vstate = HashMap<String, Int>()
    fun walk(p: ProviderInfo, path: List<String>) {
        when (vstate[p.fqn]) {
            2 -> return
            1 -> { fail("Circular constructor dependency: ${(path + p.decl.simpleName.asString()).joinToString(" -> ")}. Break it with `by inject()` on one side.", p.decl); return }
        }
        vstate[p.fqn] = 1
        p.deps.filter { !it.lazy && !it.forward }.forEach { d -> byKey[d.type.fqn]?.let { walk(it, path + p.decl.simpleName.asString()) } }
        vstate[p.fqn] = 2
    }
    byKey.values.distinct().forEach { walk(it, emptyList()) }

    // 6) routes: path variables must exist, one body, no duplicate method+path inside a module.
    // Two modules may reuse a path because `routeModule(...)` can serve them under different prefixes; a real clash between them is reported when the server starts.
    val varRegex = Regex("\\{([^/}]+)}")
    for (m in graph.modules.values) { val seen = HashMap<String, String>(); for (c in m.controllers) {
        for (r in c.routes) {
            val full = joinPaths(c.basePath ?: "", r.path)
            val where = "${c.decl.simpleName.asString()}.${r.fn.simpleName.asString()}"
            val vars = varRegex.findAll(full).map { it.groupValues[1] }.toSet()
            r.params.filter { it.kind == "PARAM" && it.name !in vars }.forEach {
                fail("$where: @PathParam '${it.name}' does not match any variable in the route path $full" +
                    (if (vars.isEmpty()) "." else " (variables: ${vars.joinToString { v -> "{$v}" }})."), m.decl)
            }
            if (r.params.count { it.kind == "BODY" && it.name.isEmpty() } > 1) fail("$where: only one whole @Body parameter is allowed (use @Body(\"field\") to take single properties).", m.decl)
            // Routes that serve different @Version values may share a path; overlapping versions are caught when the server starts.
            val versions = decoratorsOf(r.fn) { }.versions.ifEmpty { decoratorsOf(c.decl) { }.versions }
            val shape = r.method + " " + (if (c.host.isNotEmpty()) "[" + c.host + "] " else "") + varRegex.replace(full, "{}") + (if (versions.isEmpty()) "" else " @v" + versions.sorted().joinToString(","))
            val prev = seen.put(shape, where)
            if (prev != null && prev != where) fail("Duplicate route $shape: declared by both $prev and $where.", m.decl)
        }
    } }

    return ok
}

private fun missingDependencyMessage(graph: ModuleGraph, m: ModuleInfo, p: ProviderInfo, d: Dep): String {
    val mName = m.decl.simpleName.asString()
    val head = "${p.decl.simpleName.asString()} (in $mName) needs ${d.type.simpleName.asString()}, but it is not visible in $mName."
    val providers = graph.modules.values.filter { d.type.fqn in graph.ownKeys(it) }
    if (providers.isEmpty()) {
        return "$head\n  No module in the graph provides it. Add ${d.type.simpleName.asString()} to the `providers` of the module that should own it."
    }
    val hints = providers.joinToString("\n") { owner ->
        val oName = owner.decl.simpleName.asString()
        val imported = (m.imports + m.forwardImports).any { it.fqn == owner.fqn }
        when {
            imported -> "  Provided by $oName, which $mName imports, but $oName does not export it.\n  Fix: add ${d.type.simpleName.asString()} to $oName's `exports`."
            else -> "  Provided by $oName, which $mName does not import.\n  Fix: add $oName to $mName's `imports` (and make sure it exports ${d.type.simpleName.asString()})."
        }
    }
    return "$head\n$hints"
}
