package io.kest.ksp

import com.google.devtools.ksp.getDeclaredFunctions
import com.google.devtools.ksp.isPublic
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration

private const val DISCOVERABLE = "io.kest.core.Discoverable"

/**
 * Lists the provider methods and class annotations marked `@Discoverable` (see io.kest.core.Discoverable) as an
 * `io.kest.core.Handlers` attachment. Packages that react to annotated methods read it with `container.methodsWith<...>()`.
 */
class HandlerAttachmentGenerator : AttachmentGenerator {

    private fun discoverable(a: KSAnnotation): Boolean =
        (a.annotationType.resolve().declaration as? KSClassDeclaration)?.annotation(DISCOVERABLE) != null

    private fun decorations(d: DecoratorInfo): String =
        (if (d.guards.isEmpty()) "" else ", guards = listOf(${d.guards.joinToString(", ")})") +
            (if (d.interceptors.isEmpty()) "" else ", interceptors = listOf(${d.interceptors.joinToString(", ")})") +
            (if (d.filters.isEmpty()) "" else ", filters = listOf(${d.filters.joinToString(", ")})") +
            (if (d.pipes.isEmpty()) "" else ", pipes = listOf(${d.pipes.joinToString(", ")})") +
            (if (d.metadata.isEmpty()) "" else ", metadata = listOf(${d.metadata.joinToString(", ")})")

    override fun generate(provider: ProviderInfo, indent: String): String? {
        val decl = provider.decl
        if (provider.factory != null) return null                      // generated repositories carry no handlers
        val classAnns = decl.annotations.filter(::discoverable).toList()
        val fns = decl.getDeclaredFunctions().filter { it.isPublic() && it.simpleName.asString() != "<init>" && it.annotations.any(::discoverable) }.toList()
        if (classAnns.isEmpty() && fns.isEmpty()) return null

        fun render(a: KSAnnotation): String? = renderAnnotationOrNull(a)
        val methods = fns.map { fn ->
            val anns = fn.annotations.filter(::discoverable).mapNotNull(::render).toList()
            val params = fn.parameters.map { p ->
                val t = p.type.resolve()
                val pa = p.annotations.filter(::discoverable).mapNotNull(::render).toList()
                "io.kest.core.ParamRef(${kstr(p.name?.asString() ?: "arg")}, kotlin.reflect.typeOf<${t.render()}>(), listOf(${pa.joinToString(", ")}))"
            }
            val ret = fn.returnType?.resolve()
            val retType = if (ret == null || ret.declaration.qualifiedName?.asString() == "kotlin.Unit" || !ret.isDenotable()) "null" else "kotlin.reflect.typeOf<${ret.render()}>()"
            val args = fn.parameters.mapIndexed { i, p -> "a[$i] as ${p.type.resolve().render()}" }.joinToString(", ")
            val d = decoratorsOf(fn) { }
            "io.kest.core.MethodRef(${kstr(fn.simpleName.asString())}, listOf(${params.joinToString(", ")}), $retType, listOf(${anns.joinToString(", ")})${decorations(d)}) " +
                "{ c, a -> (c as ${provider.fqn}).${fn.simpleName.asString()}($args) }"
        }
        val cls = classAnns.mapNotNull(::render).toList()
        return "io.kest.core.Handlers(${provider.fqn}::class, listOf(${cls.joinToString(", ")}), listOf(${methods.joinToString(", ")})${decorations(decoratorsOf(decl) { })})"
    }
}
