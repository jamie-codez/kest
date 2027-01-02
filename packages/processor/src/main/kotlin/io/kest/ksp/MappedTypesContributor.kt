package io.kest.ksp

import com.google.devtools.ksp.getDeclaredProperties
import com.google.devtools.ksp.isPrivate
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.Modifier
import com.google.devtools.ksp.symbol.Variance

/**
 * NestJS `@nestjs/mapped-types`: finds `@MappedType(kind, of, name)` markers and writes the class `name` in the marker's package.
 * PARTIAL, PICK, OMIT and INTERSECTION copy constructor properties of the source classes, keeping their types and their
 * `io.kest.validation` annotations. PARTIAL makes each property nullable and defaults it to `null`; `@NotBlank` and `@NotEmpty`
 * become `@Size(min = 1)` there, because a validator rejects null for those and an optional field must be allowed to be absent.
 */
// A character that is not whitespace by Kotlin's `Char.isWhitespace()` or `isSpaceChar()` (what `isBlank()` and `@NotBlank` use): the
// ASCII and Unicode space separators, line and paragraph separators, and the control characters Java counts as whitespace.
private const val NOT_WHITESPACE = "[^\\t\\n\\u000B\\f\\r\\u001C-\\u001F\\u0020\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000]"

class MappedTypesContributor {
    private val done = HashSet<String>()
    private val marker = "io.kest.core.MappedType"
    private val validation = "io.kest.validation."

    private class Member(val name: String, val type: KSType, val annotations: List<KSAnnotation>)

    /** Writes the classes of the markers not seen before. Returns true when it wrote any, so the caller can defer the other contributors to the next round. */
    fun run(resolver: Resolver, env: Env): Boolean {
        var wrote = false
        for (spec in resolver.getSymbolsWithAnnotation(marker).filterIsInstance<KSClassDeclaration>()) {
            val a = spec.annotation(marker) ?: continue
            val name = KsAnn(a).string("name")
            if (name.isBlank()) { env.logger.error("@MappedType needs a name", spec); continue }
            val pkg = spec.packageName.asString()
            if (!done.add("$pkg.$name")) continue
            val clash = resolver.getClassDeclarationByName(resolver.getKSNameFromString("$pkg.$name"))?.takeUnless { it.isWrittenByKest() }
            if (clash != null) {
                env.logger.error("@MappedType $name: $pkg.$name is already declared in ${clash.containingFile?.fileName ?: "another file"}. The generated class would be a second declaration of it. Give this mapped type another name, or remove the hand-written class.", spec)
                continue
            }
            generate(spec, a, name, pkg, env)
            wrote = true
        }
        return wrote
    }

    // a class the processor wrote earlier (its output lives under build/generated), so a rerun may replace it
    private fun KSClassDeclaration.isWrittenByKest(): Boolean = containingFile?.filePath?.contains("/build/generated/") == true

    private fun generate(spec: KSClassDeclaration, a: KSAnnotation, name: String, pkg: String, env: Env) {
        val ann = KsAnn(a)
        val kind = ann.enumName("kind", "PARTIAL").uppercase()
        val sources = a.classList("of")
        val fields = ann.strings("fields")
        fun fail(message: String) = env.logger.error("@MappedType $name: $message", spec)

        if (kind !in setOf("PARTIAL", "PICK", "OMIT", "INTERSECTION")) return fail("unknown kind $kind")
        if (sources.isEmpty()) return fail("names no source class in `of`")
        if (kind in setOf("PARTIAL", "PICK", "OMIT") && sources.size != 1) return fail("$kind takes exactly one source class")
        if (kind in setOf("PICK", "OMIT") && fields.isEmpty()) return fail("$kind needs the property names in `fields`")

        val members = sources.map { src ->
            val ctor = src.primaryConstructor ?: return fail("${src.simpleName.asString()} has no primary constructor (Java records are not supported yet)")
            // a constraint may sit on the parameter, the property (`@property:`) or the backing field (`@field:`): collect all three, as the validator does
            val props = src.getDeclaredProperties().associateBy { it.simpleName.asString() }
            fun annotationsOf(vararg sourcesOfAnns: Sequence<KSAnnotation>?) = sourcesOfAnns.flatMap { it?.toList().orEmpty() }
                .distinctBy { it.annotationType.resolve().declaration.qualifiedName?.asString() ?: it.toString() }
            val fromCtor = ctor.parameters.filter { it.isVal || it.isVar }.map { p ->
                val prop = props[p.name!!.asString()]
                // KSP reports a parameter's annotations on its property too, so each type appears once (constraints do not repeat)
                Member(p.name!!.asString(), p.type.resolve(), annotationsOf(p.annotations, prop?.annotations, prop?.backingField?.annotations))
            }
            // properties declared in the class body (`val age: Int = 3`) are copied too, after the constructor ones; a computed property
            // (a getter with no backing field) has no value to copy
            val ctorNames = fromCtor.map { it.name }.toSet()
            val fromBody = props.values.filter { it.simpleName.asString() !in ctorNames && it.hasBackingField && !it.isPrivate() }.map { prop ->
                Member(prop.simpleName.asString(), prop.type.resolve(), annotationsOf(prop.annotations, prop.backingField?.annotations))
            }
            fromCtor + fromBody
        }
        // a data-class source gives a data class, a regular class gives a regular class; with several sources the first one decides
        val dataKind = sources[0].modifiers.contains(Modifier.DATA)
        val all = members.flatten()

        val out: List<Member> = when (kind) {
            "PARTIAL" -> members[0]
            "PICK" -> {
                fields.firstOrNull { f -> members[0].none { it.name == f } }?.let { return fail("$it is not a property of ${sources[0].simpleName.asString()}") }
                members[0].filter { it.name in fields }
            }
            "OMIT" -> {
                fields.firstOrNull { f -> members[0].none { it.name == f } }?.let { return fail("$it is not a property of ${sources[0].simpleName.asString()}") }
                members[0].filterNot { it.name in fields }
            }
            else -> {
                val byName = LinkedHashMap<String, Member>()
                for (m in all) {
                    val seen = byName[m.name]
                    if (seen == null) { byName[m.name] = m; continue }
                    if (render(seen.type, false) != render(m.type, false)) return fail("property ${m.name} has two different types")
                    // both sources constrain the property, so the combined DTO keeps the constraints of both
                    val combined = combine(seen.annotations, m.annotations)
                        ?: return fail("property ${m.name} has two different constraints of one kind in its sources, which the combined DTO cannot keep together")
                    byName[m.name] = Member(m.name, seen.type, combined)
                }
                byName.values.toList()
            }
        }

        val partial = kind == "PARTIAL"
        val props = out.joinToString("\n") { m ->
            val anns = m.annotations.mapNotNull { renderAnnotation(it, partial) }
            val prefix = anns.joinToString("") { "$it " }
            "    ${prefix}val ${m.name}: ${render(m.type, partial)}${if (partial) " = null" else ""},"
        }
        val body = if (out.isEmpty()) "class $name" else "${if (dataKind) "data class" else "class"} $name(\n$props\n)"
        val source = "// Generated by kest-processor from ${spec.simpleName.asString()}. Do not edit.\npackage $pkg\n\n$body\n"

        val files = (listOf(spec) + sources).mapNotNull { it.containingFile }
        env.codegen.createNewFile(Dependencies(false, *files.toTypedArray()), pkg, name).bufferedWriter().use { it.write(source) }
    }

    /**
     * The annotations of two sources' copies of one property, each constraint once. Two constraints of one kind that differ (a `@Size` with
     * another max) cannot both sit on the combined property, so null is returned for them.
     */
    private fun combine(a: List<KSAnnotation>, b: List<KSAnnotation>): List<KSAnnotation>? {
        val out = a.toMutableList()
        for (ann in b) {
            val kind = ann.annotationType.resolve().declaration.qualifiedName?.asString()
            val same = out.firstOrNull { it.annotationType.resolve().declaration.qualifiedName?.asString() == kind }
            if (same == null) out += ann
            else if (renderAnnotation(same, false) != renderAnnotation(ann, false)) return null
        }
        return out
    }

    /** The annotation as source text, or null when it is not one a DTO keeps (only validation constraints are carried over). */
    private fun renderAnnotation(a: KSAnnotation, partial: Boolean): String? {
        val decl = a.annotationType.resolve().declaration as? KSClassDeclaration ?: return null
        val fqn = decl.qualifiedName?.asString() ?: return null
        val isConstraint = fqn.startsWith(validation) || decl.annotation("io.kest.validation.Constraint") != null
        if (!isConstraint || fqn == validation + "Constraint") return null
        if (partial && (fqn == validation + "NotBlank" || fqn == validation + "NotEmpty")) {
            // A partial property may be null, and NotBlank/NotEmpty reject null, so each becomes a constraint that passes null and still
            // checks the value: NotBlank rejects text of only whitespace (a pattern that needs one character that is not whitespace, by the
            // same set Kotlin's isBlank uses, so non-breaking spaces count too), NotEmpty needs one character. The original message and
            // groups are kept, so the rule still belongs to the same validation groups.
            val kept = a.arguments.filter { it.name?.asString() == "message" || it.name?.asString() == "groups" }.map { v ->
                val value = renderValue(v.value) ?: return null
                "${v.name!!.asString()} = $value"
            }
            return if (fqn == validation + "NotBlank")
                "@${validation}Pattern(" + (listOf("regex = ${renderValue("[\\s\\S]*$NOT_WHITESPACE[\\s\\S]*")}") + kept).joinToString(", ") + ")"
            else "@${validation}Size(" + (listOf("min = 1") + kept).joinToString(", ") + ")"
        }
        val args = a.arguments.map { v ->
            val value = renderValue(v.value) ?: return null
            v.name?.asString()?.let { "$it = $value" } ?: value
        }
        return "@$fqn" + if (args.isEmpty()) "" else "(${args.joinToString(", ")})"
    }

    private fun renderValue(v: Any?): String? = when (v) {
        null -> "null"
        is String -> "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("$", "\\$") + "\""
        is Boolean, is Int -> v.toString()
        is Long -> "${v}L"
        is Double -> v.toString()
        is Float -> "${v}f"
        is List<*> -> {
            val items = v.map { renderValue(it) ?: return null }
            "[" + items.joinToString(", ") + "]"
        }
        is KSClassDeclaration -> {                       // an enum constant
            val parent = v.parentDeclaration as? KSClassDeclaration ?: return null
            "${parent.qualifiedName?.asString()}.${v.simpleName.asString()}"
        }
        is KSType -> "${render(v, false)}::class"
        else -> null
    }

    /** A type as fully qualified source text, so the generated file needs no imports. */
    private fun render(t: KSType, forceNullable: Boolean): String {
        val decl = t.declaration
        val base = decl.qualifiedName?.asString() ?: decl.simpleName.asString()
        val args = t.arguments.joinToString(", ") { ta ->
            val ty = ta.type?.resolve() ?: return@joinToString "*"
            val variance = when (ta.variance) { Variance.COVARIANT -> "out "; Variance.CONTRAVARIANT -> "in "; else -> "" }
            variance + render(ty, false)
        }
        return base + (if (args.isEmpty()) "" else "<$args>") + if (t.isMarkedNullable || forceNullable) "?" else ""
    }
}
