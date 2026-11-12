package io.kest.ksp

import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSType

/**
 * An annotation as the processor sees it, from the symbol API ([KsAnn]) or from parsed Java source ([SrcAnn]).
 * The second exists because the symbol API does not report annotations on Java record components.
 */
interface Ann {
    val fqn: String?
    val shortName: String
    /** Explicit arguments in source order. Values: String, Boolean, Number, [List], [KSType] / [SrcRef] for enum constants and classes. */
    val args: List<Pair<String, Any?>>
    fun arg(name: String): Any? = args.firstOrNull { it.first == name }?.second
}

class KsAnn(private val a: KSAnnotation) : Ann {
    override val fqn: String? get() = (a.annotationType.resolve().declaration as? KSClassDeclaration)?.qualifiedName?.asString()
    override val shortName: String get() = a.shortName.asString()
    override val args: List<Pair<String, Any?>> get() = a.arguments.mapNotNull { x -> x.name?.asString()?.let { it to x.value } }
}

/** An enum constant (`IdStrategy.UUID` -> "UUID") or class literal (`Foo.class`) found in Java source. */
class SrcRef(val name: String, val isClass: Boolean)

class SrcAnn(override val fqn: String?, override val shortName: String, override val args: List<Pair<String, Any?>>) : Ann

fun KSAnnotation.ann(): Ann = KsAnn(this)

// ---- the same readers the KSAnnotation versions offer ----
fun Ann.string(name: String): String = arg(name) as? String ?: ""
fun Ann.bool(name: String): Boolean = arg(name) as? Boolean ?: false
fun Ann.int(name: String, default: Int): Int = (arg(name) as? Number)?.toInt() ?: default
fun Ann.long(name: String, default: Long = 0): Long = (arg(name) as? Number)?.toLong() ?: default
fun Ann.strings(name: String): List<String> = when (val v = arg(name)) { is List<*> -> v.map { it.toString() }; is String -> listOf(v); else -> emptyList() }
fun Ann.enumName(name: String, default: String): String = when (val v = arg(name)) {
    is KSType -> v.declaration.simpleName.asString()
    is KSClassDeclaration -> v.simpleName.asString()
    is SrcRef -> v.name.substringAfterLast('.')
    null -> default
    else -> v.toString().substringAfterLast('.')
}
