package io.kest.ksp

import com.google.devtools.ksp.getAllSuperTypes
import com.google.devtools.ksp.getDeclaredProperties
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.Modifier
import com.google.devtools.ksp.symbol.Nullability
import com.google.devtools.ksp.symbol.Origin

/** How the generated code builds and reads a class: through the Kotlin constructor + copy(), a Java record, or a plain Java class. */
enum class Shape { KOTLIN, JAVA_RECORD, JAVA_POJO }

val KSClassDeclaration.isJava: Boolean get() = origin == Origin.JAVA || origin == Origin.JAVA_LIB

fun KSClassDeclaration.shape(): Shape = when {
    !isJava -> Shape.KOTLIN
    getAllSuperTypes().any { it.declaration.qualifiedName?.asString() == "java.lang.Record" } -> Shape.JAVA_RECORD
    else -> Shape.JAVA_POJO
}

/** One persisted / serialised field of a class, whatever language it was written in. */
class Member(
    val name: String,
    val type: KSType,
    /** Kotlin `T?`, or a Java reference type (which may be null). */
    val nullable: Boolean,
    val hasDefault: Boolean,
    val annotations: List<Ann>,
    /** The type is written `Lazy<...>` (or `kotlin.Lazy<...>`) in the source. Read from the syntax, not from the resolved type, which can come back wrong. */
    val lazyWritten: Boolean = false,
) {
    fun annotation(fqn: String): Ann? = annotations.firstOrNull { it.fqn == fqn }
}

/**
 * The members of a class in declaration order: primary-constructor properties for Kotlin, instance fields for Java
 * (a record's fields are its components, in order). Java reference types count as nullable.
 */
private fun com.google.devtools.ksp.symbol.KSTypeReference.writtenLazy(): Boolean = runCatching {
    (element as? com.google.devtools.ksp.symbol.KSClassifierReference)?.referencedName()?.let { it == "Lazy" || it == "kotlin.Lazy" } == true
}.getOrDefault(false)

fun membersOf(decl: KSClassDeclaration): List<Member> {
    val props = decl.getDeclaredProperties().toList()
    if (!decl.isJava) {
        val byName = props.associateBy { it.simpleName.asString() }
        return decl.primaryConstructor?.parameters?.map { p ->
            val n = p.name!!.asString()
            val t = p.type.resolve()
            Member(n, t, t.isMarkedNullable, p.hasDefault, (p.annotations + (byName[n]?.annotations ?: emptySequence())).map { it.ann() }.toList(), p.type.writtenLazy())
        } ?: emptyList()
    }
    val canonical = decl.getConstructors().maxByOrNull { it.parameters.size }
    val ctorParams = canonical?.parameters?.associateBy { it.name?.asString() } ?: emptyMap()
    // A record's components are its canonical constructor's parameters (the processor API does not list record fields).
    // A record's components are its canonical constructor's parameters; their annotations are read from the source text.
    if (decl.shape() == Shape.JAVA_RECORD && canonical != null && canonical.parameters.isNotEmpty()) {
        val written = JavaSource.recordAnnotations(decl)
        return canonical.parameters.map { p ->
            val t = p.type.resolve()
            val n = p.name!!.asString()
            Member(n, t, t.isMarkedNullable || t.nullability == Nullability.PLATFORM, false, written[n] ?: emptyList())
        }
    }
    return props.filter { Modifier.JAVA_STATIC !in it.modifiers }.map { f ->
        val n = f.simpleName.asString()
        val t = f.type.resolve()
        Member(n, t, t.isMarkedNullable || t.nullability == Nullability.PLATFORM, false, (f.annotations + (ctorParams[n]?.annotations ?: emptySequence())).map { it.ann() }.toList(), f.type.writtenLazy())
    }
}

private fun KSClassDeclaration.getConstructors() = this.declarations.filterIsInstance<com.google.devtools.ksp.symbol.KSFunctionDeclaration>()
    .filter { it.simpleName.asString() == "<init>" }.toList()
