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
    /** Declared by a `@MappedSuperclass` base class, not by the entity's own constructor. */
    val inherited: Boolean = false,
    /** A `var`. An inherited property is assigned after the entity is constructed, so it must be mutable. */
    val mutable: Boolean = true,
) {
    fun annotation(fqn: String): Ann? = annotations.firstOrNull { it.fqn == fqn }
}

internal const val ORM_MAPPED_SUPERCLASS = "io.kest.orm.MappedSuperclass"

/** The `@MappedSuperclass` classes [decl] extends, at any depth. */
fun KSClassDeclaration.mappedSuperclasses(): List<KSClassDeclaration> =
    getAllSuperTypes().mapNotNull { it.declaration as? KSClassDeclaration }
        .filter { s -> s.annotations.any { it.annotationType.resolve().declaration.qualifiedName?.asString() == ORM_MAPPED_SUPERCLASS } }
        .toList()

/**
 * The stored properties of the `@MappedSuperclass` classes [decl] extends, skipping names the entity's own constructor already declares
 * (the constructor wins) and computed properties that have no backing field.
 */
private fun inheritedMembers(decl: KSClassDeclaration, own: Set<String>): List<Member> {
    val seen = HashSet(own)
    val out = ArrayList<Member>()
    for (sup in decl.mappedSuperclasses()) {
        // A property declared in the base's primary constructor keeps its annotations on the parameter (`@param:DeleteDate`), so read both.
        val params = sup.primaryConstructor?.parameters?.associateBy { it.name?.asString() } ?: emptyMap()
        for (p in sup.getDeclaredProperties()) {
            val n = p.simpleName.asString()
            if (!p.hasBackingField || !seen.add(n)) continue
            val t = p.type.resolve()
            val annotations = (p.annotations + (params[n]?.annotations ?: emptySequence())).map { it.ann() }.toList()
            out += Member(n, t, t.isMarkedNullable, false, annotations, p.type.writtenLazy(), inherited = true, mutable = p.isMutable)
        }
    }
    return out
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
        val own = decl.primaryConstructor?.parameters?.map { p ->
            val n = p.name!!.asString()
            val t = p.type.resolve()
            Member(n, t, t.isMarkedNullable, p.hasDefault, (p.annotations + (byName[n]?.annotations ?: emptySequence())).map { it.ann() }.toList(), p.type.writtenLazy())
        } ?: emptyList()
        return own + inheritedMembers(decl, own.map { it.name }.toSet())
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
