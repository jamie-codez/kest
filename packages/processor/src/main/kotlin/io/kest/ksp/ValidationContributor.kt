package io.kest.ksp

import com.google.devtools.ksp.getDeclaredProperties
import com.google.devtools.ksp.isPublic
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSBackingField
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSPropertyDeclaration
import com.google.devtools.ksp.symbol.KSValueParameter
import com.google.devtools.ksp.symbol.Origin

/**
 * Finds classes that use io.kest.validation annotations and emits `<Class>_Validator`:
 * plain Kotlin that calls `Constraints.*` for each annotated property. No reflection at runtime.
 */
class ValidationContributor : Contributor {
    private val done = HashSet<String>()
    private val validators = ArrayList<String>()   // validator classes of the class being generated, one instance each
    private val prefix = "io.kest.validation."
    private val annotationNames = listOf(
        "NotBlank", "NotEmpty", "Email", "Url", "Uuid", "Size", "Min", "Max", "Positive", "PositiveOrZero",
        "Negative", "NegativeOrZero", "Pattern", "OneOf", "Valid",
        "MinLength", "MaxLength", "Phone", "IpAddress", "MacAddress", "Hostname", "Address", "Alpha", "Alphanumeric", "Numeric", "Slug", "JsonString", "CountryCode", "CreditCard", "StrongPassword", "IsoDate",
    )

    /** User annotations marked `@Constraint(validatedBy = ...)`: fqn -> (validator class fqn, constraint name). */
    private val custom = HashMap<String, Pair<String, String>>()

    private fun collectCustom(resolver: Resolver) {
        resolver.getSymbolsWithAnnotation(prefix + "Constraint").filterIsInstance<KSClassDeclaration>().forEach { decl ->
            val c = decl.annotation(prefix + "Constraint") ?: return@forEach
            val validator = c.classList("validatedBy").firstOrNull() ?: return@forEach
            custom[decl.fqn] = validator.fqn to c.string("name").ifBlank { decl.simpleName.asString().replaceFirstChar { it.lowercase() } }
        }
    }

    override fun process(resolver: Resolver, env: Env) {
        val owners = LinkedHashMap<String, KSClassDeclaration>()
        collectCustom(resolver)
        // Custom constraints compiled in a library: look the annotation up by name on first use (see isKest).
        for (n in annotationNames + custom.keys.map { "\u0000$it" }) {
            resolver.getSymbolsWithAnnotation(if (n.startsWith("\u0000")) n.substring(1) else prefix + n).forEach { sym ->
                val owner = when (sym) {
                    is KSValueParameter -> (sym.parent as? KSFunctionDeclaration)?.parentDeclaration as? KSClassDeclaration  // constructor property
                    is KSPropertyDeclaration -> sym.parentDeclaration as? KSClassDeclaration
                    // `@field:` on a constructor property: with upcoming KSP features the annotation is reported on the backing field
                    is KSBackingField -> (sym.property.parentDeclaration as? KSClassDeclaration)
                    is KSFunctionDeclaration -> sym.parentDeclaration as? KSClassDeclaration     // Java record accessor
                    else -> null
                }
                if (owner == null) env.logger.warn("@${n.removePrefix("\u0000")} is only supported on constructor properties and properties", sym)
                else owners[owner.fqn] = owner
            }
        }
        // Java records: the symbol API does not report annotations on their components, so find them in the source.
        fun classesIn(c: KSClassDeclaration): List<KSClassDeclaration> = listOf(c) + c.declarations.filterIsInstance<KSClassDeclaration>().flatMap(::classesIn)
        resolver.getNewFiles().flatMap { f -> f.declarations.filterIsInstance<KSClassDeclaration>().flatMap(::classesIn) }
            .filter { it.isJava && it.shape() == Shape.JAVA_RECORD && JavaSource.usesPackage(it, prefix) }
            .forEach { owners[it.fqn] = it }
        for (owner in owners.values) {
            if (!done.add(owner.fqn)) continue
            generate(owner, env)
        }
    }

    private fun generate(owner: KSClassDeclaration, env: Env) {
        val ctorParams = owner.primaryConstructor?.parameters?.associateBy { it.name?.asString() }
            ?: owner.declarations.filterIsInstance<com.google.devtools.ksp.symbol.KSFunctionDeclaration>()
                .filter { it.simpleName.asString() == "<init>" }.maxByOrNull { it.parameters.size }?.parameters?.associateBy { it.name?.asString() } ?: emptyMap()
        validators.clear()
        val java = owner.isJava
        val record = java && owner.shape() == Shape.JAVA_RECORD
        val checks = ArrayList<String>()
        if (record) {
            val written = JavaSource.recordAnnotations(owner)
            for ((name, anns) in written) anns.filter { isKest(it) }.mapNotNull { check(it, name, true) }.distinct().forEach { checks += it }
        } else for (prop in owner.getDeclaredProperties()) {
            val name = prop.simpleName.asString()
            // `val x` in a constructor puts the annotation on the parameter; `@field:` on the backing field; `@property:` on the property.
            val anns = (prop.annotations + (prop.backingField?.annotations ?: emptySequence()) + (ctorParams[name]?.annotations ?: emptySequence()))
                .map { it.ann() }.filter { isKest(it) }.toList()
            if (anns.isEmpty()) continue
            // Java fields are private; they are read through the getter.
            if (!java && !prop.isPublic()) { env.logger.warn("Validation on non-public property '${owner.fqn}.$name' is ignored", prop); continue }
            anns.mapNotNull { check(it, name, false) }.distinct().forEach { checks += it }
        }

        val pkg = owner.packageName.asString()
        val relative = owner.fqn.removePrefix(if (pkg.isEmpty()) "" else "$pkg.")      // Outer.Inner
        val objectName = relative.replace('.', '_') + "_Validator"                       // Outer_Inner_Validator (matches Validation.validatorFor)
        val source = buildString {
            appendLine("// Generated by kest-processor. Do not edit.")
            appendLine("@file:Suppress(\"ClassName\")")
            if (pkg.isNotEmpty()) appendLine("package $pkg")
            appendLine()
            appendLine("import io.kest.validation.ClassValidator")
            appendLine("import io.kest.validation.Constraints")
            appendLine("import io.kest.validation.Violation")
            appendLine()
            appendLine("object $objectName : ClassValidator {")
            validators.forEachIndexed { i, v -> appendLine("    private val v$i = $v()") }
            appendLine("    override fun validate(target: Any, prefix: String, out: MutableList<Violation>, groups: Set<Class<*>>) {")
            appendLine("        val t = target as ${owner.fqn}")
            checks.forEach { appendLine("        $it") }
            appendLine("    }")
            appendLine("}")
        }
        val file = owner.containingFile ?: return
        env.generatedLookups += (if (pkg.isEmpty()) "" else "$pkg.") + objectName
        env.codegen.createNewFile(Dependencies(false, file), pkg, objectName).bufferedWriter().use { it.write(source) }
    }

    private fun isKest(a: Ann) = a.fqn?.startsWith(prefix) == true && a.fqn != prefix + "Constraint" || a.fqn in custom

    private fun check(a: Ann, prop: String, record: Boolean = false): String? {
        val inner = checkOne(a, prop, record) ?: return null
        val groups = classNames(a, "groups")
        return "if (Constraints.applies(groups${groups.joinToString("") { ", $it::class.java" }})) $inner"
    }

    private fun classNames(a: Ann, name: String): List<String> = (a.arg(name) as? List<*>)?.mapNotNull {
        when (it) { is com.google.devtools.ksp.symbol.KSType -> it.declaration.qualifiedName?.asString(); is SrcRef -> it.name; else -> null }
    } ?: emptyList()

    private fun literal(v: Any?): String? = when (v) {
        null -> "null"
        is String -> kstr(v)
        is Boolean -> v.toString()
        is Long -> "${v}L"
        is Int, is Short, is Byte -> v.toString()
        is Double -> v.toString()
        is Float -> "${v}f"
        is Char -> "'$v'"
        is List<*> -> v.map { literal(it) }.let { l -> if (l.any { it == null }) null else "listOf(${l.joinToString()})" }
        else -> null   // class and enum values are not passed to custom validators
    }

    private fun checkOne(a: Ann, prop: String, record: Boolean = false): String? {
        a.fqn?.let { fqn ->
            custom[fqn]?.let { (validator, name) ->
                val value = if (record) "t.$prop()" else "t.$prop"
                var idx = validators.indexOf(validator); if (idx < 0) { validators += validator; idx = validators.lastIndex }
                val params = a.args.filter { it.first != "message" && it.first != "groups" }
                    .mapNotNull { (k, v) -> literal(v)?.let { "${kstr(k)} to $it" } }
                return "Constraints.custom(v$idx, ${kstr(name)}, $value, t, prefix + ${kstr(prop)}, ${kstr(a.string("message"))}, out, mapOf(${params.joinToString()}))"
            }
        }
        val kind = a.fqn?.removePrefix(prefix) ?: return null
        val value = if (record) "t.$prop()" else "t.$prop"
        val path = "prefix + ${kstr(prop)}"
        val common = "$value, $path, ${kstr(a.string("message"))}, out"
        return when (kind) {
            "NotBlank" -> "Constraints.notBlank($common)"
            "NotEmpty" -> "Constraints.notEmpty($common)"
            "Email" -> "Constraints.email($common)"
            "Url" -> "Constraints.url($common)"
            "Uuid" -> "Constraints.uuid($common)"
            "Positive" -> "Constraints.positive($common)"
            "PositiveOrZero" -> "Constraints.positiveOrZero($common)"
            "Negative" -> "Constraints.negative($common)"
            "NegativeOrZero" -> "Constraints.negativeOrZero($common)"
            "Size" -> "Constraints.size($common, ${a.int("min", 0)}, ${a.int("max", Int.MAX_VALUE)})"
            "Min" -> "Constraints.min($common, ${a.long("value")}L)"
            "Max" -> "Constraints.max($common, ${a.long("value")}L)"
            "Pattern" -> "Constraints.pattern($common, ${kstr(a.string("regex"))})"
            "OneOf" -> "Constraints.oneOf($common, listOf(${a.strings("values").joinToString { kstr(it) }}))"
            "Valid" -> "Constraints.nested($value, $path, out, groups)"
            "MinLength" -> "Constraints.minLength($common, ${a.int("value", 0)})"
            "MaxLength" -> "Constraints.maxLength($common, ${a.int("value", Int.MAX_VALUE)})"
            "Phone" -> "Constraints.phone($common)"
            "IpAddress" -> "Constraints.ipAddress($common, ${a.int("version", 0)})"
            "MacAddress" -> "Constraints.macAddress($common)"
            "Hostname" -> "Constraints.hostname($common)"
            "Address" -> "Constraints.address($common, ${a.int("min", 5)}, ${a.int("max", 200)}, ${a.bool("requireNumber")})"
            "Alpha" -> "Constraints.alpha($common)"
            "Alphanumeric" -> "Constraints.alphanumeric($common)"
            "Numeric" -> "Constraints.numeric($common)"
            "Slug" -> "Constraints.slug($common)"
            "JsonString" -> "Constraints.jsonString($common)"
            "CountryCode" -> "Constraints.countryCode($common)"
            "CreditCard" -> "Constraints.creditCard($common)"
            "StrongPassword" -> "Constraints.strongPassword($common, ${a.int("minLength", 8)}, ${a.bool("upper")}, ${a.bool("lower")}, ${a.bool("digit")}, ${a.bool("symbol")})"
            "IsoDate" -> "Constraints.isoDate($common)"
            else -> null
        }
    }
}
