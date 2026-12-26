package io.kest.ksp

import com.google.devtools.ksp.getDeclaredFunctions
import com.google.devtools.ksp.getDeclaredProperties
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.Origin

/**
 * GraalVM native-image metadata, written as `META-INF/native-image/io/kest/generated/reflect-config.json` in the module's jar.
 *
 * A native binary only contains what it can see statically. The runtime finds the generated `<Module>_Kest`, `<Class>_Validator` and
 * `<Entity>_Entity` objects by name (`Class.forName`), so each one is registered with its `INSTANCE` field. The classes a route takes or
 * returns are read with kotlin-reflect and Jackson at run time, so every source type reachable from a handler's parameters and return
 * value (including type arguments and the properties of those types) is registered with all its members. Kest's own response types
 * (`io.kest.core.Page`, `Slice`, `Sort`) are part of that graph too, because Jackson serialises them through their getters.
 *
 * Classes that annotations name are built by reflection as well (a custom decorator's resolver, a guard, interceptor, filter or pipe, a
 * `@Transform` serializer), so each one is registered with its constructors. See [helperClasses].
 *
 * Other libraries ship their own metadata (Netty and Jackson are covered by the GraalVM reachability-metadata repository, which the Gradle
 * plugin uses by default). Runs last, after the contributors that record the names in [Env.generatedLookups].
 */
class NativeImageContributor : Contributor {
    private var written = false

    override fun process(resolver: Resolver, env: Env) {
        if (written) return
        val lookups = env.generatedLookups.toSortedSet()
        val types = LinkedHashMap<String, KSClassDeclaration>()     // binary name -> class, for everything registered with all its members
        fun register(d: KSClassDeclaration) { types.putIfAbsent(binaryName(d), d) }
        val visited = HashSet<String>()
        fun visit(t: KSType) {
            t.arguments.forEach { a -> a.type?.resolve()?.let { visit(it) } }
            val d = t.declaration as? KSClassDeclaration ?: return
            if (!isHandlerType(d)) return
            if (!visited.add(binaryName(d))) return
            register(d)
            // a `@get:Transform` sits on the getter, and a Java getter is a method: both are members Jackson reads, so both are scanned
            val members = listOf<KSAnnotated>(d).plus(d.primaryConstructor?.parameters.orEmpty()).plus(d.getDeclaredProperties())
                .plus(d.getDeclaredProperties().mapNotNull { it.getter }).plus(d.getDeclaredFunctions())
            members.forEach { s ->
                helperClasses(s).forEach(::register)
            }
            d.primaryConstructor?.parameters?.forEach { p -> visit(p.type.resolve()) }
            d.getDeclaredProperties().forEach { p -> visit(p.type.resolve()) }
        }
        resolver.getSymbolsWithAnnotation(CONTROLLER).filterIsInstance<KSClassDeclaration>().forEach { controller ->
            helperClasses(controller).forEach(::register)
            buildRoutes(controller) { }.forEach { route ->
                helperClasses(route.fn).forEach(::register)
                route.fn.parameters.forEach { p -> helperClasses(p).forEach(::register) }
                route.params.forEach { visit(it.type) }
                route.returnType?.let { visit(it) }
            }
        }
        if (lookups.isEmpty() && types.isEmpty()) return
        written = true

        val files = resolver.getAllFiles().toList().toTypedArray()
        env.codegen.createNewFile(Dependencies(true, *files), "META-INF/native-image/io/kest/generated", "reflect-config", "json").bufferedWriter().use {
            it.write(reflectConfigJson(lookups, types.keys + RUNTIME_CLASSES))
        }
    }

    /**
     * A type whose members the runtime reads: a class compiled in this module, or one of Kest's own response types (`io.kest.core.*`),
     * which Jackson walks through their getters. Other library types are left to their own metadata.
     */
    private fun isHandlerType(d: KSClassDeclaration): Boolean {
        if (d.origin == Origin.KOTLIN || d.origin == Origin.JAVA) return true
        return d.qualifiedName?.asString()?.startsWith(KEST_CORE_PREFIX) == true
    }

    /**
     * The classes that Kest constructs by reflection because an annotation names them: a custom decorator's resolver
     * (`@ParamDecorator`), guards, interceptors, filters and pipes (`@UseGuards`, `@PathParam(..., ParseIntPipe::class)`), and the
     * `@Transform` serializer. They are found in the class-valued arguments of the annotations on [target], and one level down in the
     * annotations on those annotations' classes, where `@Guarded`, `@Intercepted` and `@ParamDecorator` sit.
     */
    private fun helperClasses(target: KSAnnotated): List<KSClassDeclaration> {
        val found = LinkedHashMap<String, KSClassDeclaration>()
        scanAnnotations(target.annotations, 0, found)
        return found.values.toList()
    }

    private fun scanAnnotations(annotations: Sequence<KSAnnotation>, depth: Int, found: MutableMap<String, KSClassDeclaration>) {
        for (a in annotations) {
            for (arg in a.arguments) scanValue(arg.value, depth, found)
            val decl = a.annotationType.resolve().declaration as? KSClassDeclaration ?: continue
            if (depth < 2) scanAnnotations(decl.annotations, depth + 1, found)
        }
    }

    private fun scanValue(v: Any?, depth: Int, found: MutableMap<String, KSClassDeclaration>) {
        when (v) {
            is KSType -> (v.declaration as? KSClassDeclaration)?.let { found.putIfAbsent(binaryName(it), it) }
            is KSAnnotation -> scanAnnotations(sequenceOf(v), depth, found)     // a repeated decorator arrives in its container
            is List<*> -> v.forEach { scanValue(it, depth, found) }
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
        const val KEST_CORE_PREFIX = "io.kest.core."

        /**
         * Kotlin stdlib classes that a response holds at run time without any source type naming them: an empty list, map or set in a
         * handler's result (a `Page` with no sort, say) is one of these objects, and kotlin-reflect, which Jackson uses, must resolve it.
         */
        val RUNTIME_CLASSES = listOf("kotlin.collections.EmptyList", "kotlin.collections.EmptyMap", "kotlin.collections.EmptySet")
    }
}

/**
 * The reflect-config.json for the given binary class names: [lookups] are the generated objects found by name (their `INSTANCE` field is read),
 * [types] are classes with every member registered (handler types, response wrappers, and classes an annotation constructs). Names are JSON
 * strings, so a `$` in a nested class name is left as it is.
 */
internal fun reflectConfigJson(lookups: Collection<String>, types: Collection<String>): String {
    fun json(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    val entries = lookups.sorted().map { """{ "name": ${json(it)}, "fields": [ { "name": "INSTANCE" } ] }""" } +
        types.sorted().map { """{ "name": ${json(it)}, "allDeclaredConstructors": true, "allDeclaredFields": true, "allDeclaredMethods": true }""" }
    return entries.joinToString(",\n", "[\n", "\n]\n") { "  $it" }
}
