package io.kest.ksp

import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSType

private const val USE_GUARDS = "io.kest.http.UseGuards"
private const val GUARDED = "io.kest.http.Guarded"
private const val METADATA = "io.kest.http.Metadata"

/** What a controller or handler declares through decorators: guards, interceptors, filters and pipes to run, versions, and annotation instances they can read. */
class DecoratorInfo(
    val guards: List<String>, val metadata: List<String>,
    val interceptors: List<String> = emptyList(), val filters: List<String> = emptyList(), val pipes: List<String> = emptyList(),
    val versions: List<String> = emptyList(),
)

/**
 * Decorators on [target]: `@UseGuards(A, B)`, plus any annotation whose own declaration carries `@Guarded(G)`
 * (adds G and keeps the annotation readable) or `@Metadata` (readable only). This is how custom decorators work.
 */
fun decoratorsOf(target: KSAnnotated, report: (String) -> Unit): DecoratorInfo = decoratorsOf(target, report, HashSet())

/**
 * The annotations on [target], with the container of a repeated decorator replaced by the annotations it holds:
 * `@UseGuards(A) @UseGuards(B)` arrives as one container, and this returns both `UseGuards` entries in order.
 */
private fun expandedAnnotations(target: KSAnnotated): List<KSAnnotation> = target.annotations.flatMap { a ->
    val qn = (a.annotationType.resolve().declaration as? KSClassDeclaration)?.qualifiedName?.asString() ?: ""
    val held = a.arg("value") as? List<*>
    if (qn.endsWith(".Container") && held != null && held.all { it is KSAnnotation }) held.filterIsInstance<KSAnnotation>() else listOf(a)
}.toList()

/** The annotations of [fqn] on this declaration, repeated ones included. */
private fun KSAnnotated.annotationsNamed(fqn: String): List<KSAnnotation> =
    expandedAnnotations(this).filter { (it.annotationType.resolve().declaration as? KSClassDeclaration)?.qualifiedName?.asString() == fqn }

private fun decoratorsOf(target: KSAnnotated, report: (String) -> Unit, visiting: MutableSet<String>): DecoratorInfo {
    val guards = LinkedHashSet<String>()
    val interceptors = LinkedHashSet<String>()
    val filters = LinkedHashSet<String>()
    val pipes = LinkedHashSet<String>()
    val versions = ArrayList<String>()
    val metadata = ArrayList<String>()
    for (a in expandedAnnotations(target)) {
        val decl = a.annotationType.resolve().declaration as? KSClassDeclaration ?: continue
        when (decl.qualifiedName?.asString()) {
            USE_GUARDS -> { a.classList("value").forEach { guards += "${it.fqn}::class" }; continue }
            "io.kest.http.UseInterceptors" -> { a.classList("value").forEach { interceptors += "${it.fqn}::class" }; continue }
            "io.kest.http.UseFilters" -> { a.classList("value").forEach { filters += "${it.fqn}::class" }; continue }
            "io.kest.http.UsePipes" -> { a.classList("value").forEach { pipes += "${it.fqn}::class" }; continue }
            "io.kest.http.Version" -> { versions += a.strings("value"); continue }
        }
        val guarded = decl.annotationsNamed(GUARDED)
        val intercepted = decl.annotationsNamed("io.kest.http.Intercepted")
        val readable = decl.annotation(METADATA) != null
        // A composite decorator: your own annotation that carries other decorators (NestJS `applyDecorators`). Everything written on it applies.
        val qn = decl.qualifiedName?.asString() ?: ""
        if (!qn.startsWith("kotlin.") && !qn.startsWith("java.") && visiting.add(qn)) {
            val inner = decoratorsOf(decl, report, visiting)
            guards += inner.guards; interceptors += inner.interceptors; filters += inner.filters; pipes += inner.pipes; versions += inner.versions; metadata += inner.metadata
            visiting.remove(qn)
        }
        if (guarded.isEmpty() && intercepted.isEmpty() && !readable) continue
        for (g in guarded) ((g.arg("guard") as? KSType)?.declaration as? KSClassDeclaration)?.let { guards += "${it.fqn}::class" }
        for (i in intercepted) ((i.arg("interceptor") as? KSType)?.declaration as? KSClassDeclaration)?.let { interceptors += "${it.fqn}::class" }
        renderAnnotation(a, decl, report)?.let { metadata += it }
    }
    return DecoratorInfo(guards.toList(), metadata, interceptors.toList(), filters.toList(), pipes.toList(), versions)
}

/** Like [renderAnnotation], for callers that have no error channel: unsupported arguments yield null. */
fun renderAnnotationOrNull(a: KSAnnotation): String? {
    val decl = a.annotationType.resolve().declaration as? KSClassDeclaration ?: return null
    return renderAnnotation(a, decl) { }
}

/** Kotlin source that constructs [a] (annotation classes can be instantiated), or null if an argument cannot be rendered. */
private fun renderAnnotation(a: KSAnnotation, decl: KSClassDeclaration, report: (String) -> Unit): String? {
    val params = decl.primaryConstructor?.parameters?.associateBy { it.name?.asString() } ?: emptyMap()
    val args = a.arguments.mapNotNull { arg ->
        val name = arg.name?.asString() ?: return@mapNotNull null
        val primitiveArray = params[name]?.type?.resolve()?.declaration?.qualifiedName?.asString()?.let { PRIMITIVE_ARRAYS[it] }
        val value = renderValue(arg.value, false, primitiveArray) ?: run {   // named: the array itself, no spread (the spread is redundant there)
            report("${decl.fqn}: argument '$name' has a value the Kest processor cannot copy into generated code"); return null
        }
        "$name = $value"
    }
    return "${decl.fqn}(${args.joinToString(", ")})"
}

/** Kotlin primitive arrays have their own builders: an annotation parameter of type IntArray is written as intArrayOf(...). */
private val PRIMITIVE_ARRAYS = mapOf("kotlin.IntArray" to "intArrayOf", "kotlin.LongArray" to "longArrayOf", "kotlin.DoubleArray" to "doubleArrayOf", "kotlin.BooleanArray" to "booleanArrayOf", "kotlin.CharArray" to "charArrayOf", "kotlin.ShortArray" to "shortArrayOf", "kotlin.ByteArray" to "byteArrayOf", "kotlin.FloatArray" to "floatArrayOf")

private fun renderValue(v: Any?, vararg: Boolean, primitiveArray: String? = null): String? = when (v) {
    null -> null
    is String -> kstr(v)
    is Boolean, is Int -> v.toString()
    is Long -> "${v}L"
    is Double -> v.toString()
    is Float -> "${v}f"
    is Char -> "'$v'"
    is Short -> "${v}.toShort()"
    is Byte -> "${v}.toByte()"
    is KSType -> classOrEnum(v)
    is KSClassDeclaration -> "${v.fqn}"    // enum entry (KSP2)
    is List<*> -> {
        val items = v.map { renderValue(it, false) ?: return null }
        if (primitiveArray != null) return "$primitiveArray(${items.joinToString()})"
        val array = if (items.isEmpty()) "emptyArray()" else items.joinToString(", ", "arrayOf(", ")")
        if (vararg) "*$array" else array
    }
    else -> null
}

private fun classOrEnum(t: KSType): String {
    val d = t.declaration
    val fqn = d.qualifiedName?.asString() ?: d.simpleName.asString()
    // KSP1 hands enum constants back as the entry's type; a class literal is also a KSType. Entries are enum-entry declarations.
    return if (d is KSClassDeclaration && d.classKind == com.google.devtools.ksp.symbol.ClassKind.ENUM_ENTRY) fqn else "$fqn::class"
}
