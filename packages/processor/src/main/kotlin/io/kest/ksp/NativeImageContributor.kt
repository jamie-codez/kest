package io.kest.ksp

import com.google.devtools.ksp.getDeclaredProperties
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.Origin

/**
 * GraalVM native-image metadata, written as `META-INF/native-image/io/kest/generated/reflect-config.json` in the module's jar.
 *
 * A native binary only contains what it can see statically. The runtime finds the generated `<Module>_Kest`, `<Class>_Validator` and
 * `<Entity>_Entity` objects by name (`Class.forName`), so each one is registered with its `INSTANCE` field. The classes a route takes or
 * returns are read with kotlin-reflect and Jackson at run time, so every source type reachable from a handler's parameters and return
 * value (including type arguments and the properties of those types) is registered with all its members.
 *
 * Only types from this compilation are registered. Libraries ship their own metadata (Netty and Jackson are covered by the GraalVM
 * reachability-metadata repository, which the Gradle plugin uses by default). Runs last, after the contributors that record the names in
 * [Env.generatedLookups].
 */
class NativeImageContributor : Contributor {
    private var written = false

    override fun process(resolver: Resolver, env: Env) {
        if (written) return
        val lookups = env.generatedLookups.toSortedSet()
        val dtos = LinkedHashMap<String, KSClassDeclaration>()
        val seen = HashSet<String>()
        fun visit(t: KSType) {
            t.arguments.forEach { a -> a.type?.resolve()?.let { visit(it) } }
            val d = t.declaration as? KSClassDeclaration ?: return
            if (d.origin != Origin.KOTLIN && d.origin != Origin.JAVA) return   // only types compiled here
            if (!seen.add(binaryName(d))) return
            dtos[binaryName(d)] = d
            d.primaryConstructor?.parameters?.forEach { p -> visit(p.type.resolve()) }
            d.getDeclaredProperties().forEach { p -> visit(p.type.resolve()) }
        }
        resolver.getSymbolsWithAnnotation(CONTROLLER).filterIsInstance<KSClassDeclaration>().forEach { controller ->
            buildRoutes(controller) { }.forEach { route ->
                route.params.forEach { visit(it.type) }
                route.returnType?.let { visit(it) }
            }
        }
        if (lookups.isEmpty() && dtos.isEmpty()) return
        written = true

        val files = resolver.getAllFiles().toList().toTypedArray()
        env.codegen.createNewFile(Dependencies(true, *files), "META-INF/native-image/io/kest/generated", "reflect-config", "json").bufferedWriter().use {
            it.write(reflectConfigJson(lookups, dtos.keys))
        }
    }

    /** The JVM binary name: `pkg.Outer$Inner` for a nested class, which is the name reflect-config and `Class.forName` use. */
    private fun binaryName(d: KSClassDeclaration): String {
        val pkg = d.packageName.asString()
        val nested = generateSequence(d) { it.parentDeclaration as? KSClassDeclaration }.map { it.simpleName.asString() }.toList().asReversed().joinToString("$")
        return if (pkg.isEmpty()) nested else "$pkg.$nested"
    }

    private companion object {
        const val CONTROLLER = "io.kest.core.Controller"
    }
}

/**
 * The reflect-config.json for the given binary class names: [lookups] are the generated objects found by name (their `INSTANCE` field is read),
 * [types] are handler types with every member registered. Names are JSON strings, so a `$` in a nested class name is left as it is.
 */
internal fun reflectConfigJson(lookups: Collection<String>, types: Collection<String>): String {
    fun json(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    val entries = lookups.sorted().map { """{ "name": ${json(it)}, "fields": [ { "name": "INSTANCE" } ] }""" } +
        types.sorted().map { """{ "name": ${json(it)}, "allDeclaredConstructors": true, "allDeclaredFields": true, "allDeclaredMethods": true }""" }
    return entries.joinToString(",\n", "[\n", "\n]\n") { "  $it" }
}
