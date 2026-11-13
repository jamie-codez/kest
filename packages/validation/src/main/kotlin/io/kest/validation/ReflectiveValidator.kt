package io.kest.validation

import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * Validation by reflection, for classes the processor never saw: Scala and Groovy classes, and Java or Kotlin built without KSP. It reads the same constraint
 * annotations as the generated validators and calls the same [Constraints] functions, so the messages and the rules are identical.
 *
 * Annotations are found on the field, on the getter (`getX`, `isX` or `x()`) and on the constructor parameter of the same name. In Scala write
 * `@(NotBlank @field) email: String` (or `@BeanProperty`) so the annotation lands on the field; Groovy properties and Java fields work as written.
 */
internal class ReflectiveValidator private constructor(private val checks: List<Check>) : ClassValidator {
    internal class Check(val name: String, val annotations: List<Annotation>, val read: (Any) -> Any?)

    override fun validate(target: Any, prefix: String, out: MutableList<Violation>, groups: Set<Class<*>>) {
        for (c in checks) {
            val value = try { c.read(target) } catch (e: Exception) { continue }
            for (a in c.annotations) apply(a, c.name, value, target, prefix, out, groups)
        }
    }

    private fun apply(a: Annotation, name: String, v: Any?, target: Any, prefix: String, out: MutableList<Violation>, active: Set<Class<*>>) {
        val declared = (attr(a, "groups") as? Array<*>)?.filterIsInstance<Class<*>>().orEmpty().toTypedArray()
        if (!Constraints.applies(active, *declared)) return
        val path = prefix + name
        val msg = (attr(a, "message") as? String) ?: ""
        fun int(n: String, d: Int) = (attr(a, n) as? Number)?.toInt() ?: d
        fun bool(n: String) = attr(a, n) as? Boolean ?: false
        when (a.annotationClass.java.name.removePrefix("io.kest.validation.")) {
            "NotBlank" -> Constraints.notBlank(v, path, msg, out); "NotEmpty" -> Constraints.notEmpty(v, path, msg, out); "Email" -> Constraints.email(v, path, msg, out)
            "Url" -> Constraints.url(v, path, msg, out); "Uuid" -> Constraints.uuid(v, path, msg, out)
            "Positive" -> Constraints.positive(v, path, msg, out); "PositiveOrZero" -> Constraints.positiveOrZero(v, path, msg, out)
            "Negative" -> Constraints.negative(v, path, msg, out); "NegativeOrZero" -> Constraints.negativeOrZero(v, path, msg, out)
            "Size" -> Constraints.size(v, path, msg, out, int("min", 0), int("max", Int.MAX_VALUE))
            "Min" -> Constraints.min(v, path, msg, out, (attr(a, "value") as Number).toLong()); "Max" -> Constraints.max(v, path, msg, out, (attr(a, "value") as Number).toLong())
            "Pattern" -> Constraints.pattern(v, path, msg, out, attr(a, "regex") as String)
            "OneOf" -> Constraints.oneOf(v, path, msg, out, (attr(a, "values") as Array<*>).map { it.toString() })
            "Valid" -> Constraints.nested(v, path, out, active)
            "MinLength" -> Constraints.minLength(v, path, msg, out, int("value", 0)); "MaxLength" -> Constraints.maxLength(v, path, msg, out, int("value", Int.MAX_VALUE))
            "Phone" -> Constraints.phone(v, path, msg, out); "IpAddress" -> Constraints.ipAddress(v, path, msg, out, int("version", 0))
            "MacAddress" -> Constraints.macAddress(v, path, msg, out); "Hostname" -> Constraints.hostname(v, path, msg, out)
            "Address" -> Constraints.address(v, path, msg, out, int("min", 5), int("max", 200), bool("requireNumber"))
            "Alpha" -> Constraints.alpha(v, path, msg, out); "Alphanumeric" -> Constraints.alphanumeric(v, path, msg, out); "Numeric" -> Constraints.numeric(v, path, msg, out)
            "Slug" -> Constraints.slug(v, path, msg, out); "JsonString" -> Constraints.jsonString(v, path, msg, out); "CountryCode" -> Constraints.countryCode(v, path, msg, out)
            "CreditCard" -> Constraints.creditCard(v, path, msg, out); "IsoDate" -> Constraints.isoDate(v, path, msg, out)
            "StrongPassword" -> Constraints.strongPassword(v, path, msg, out, int("minLength", 8), bool("upper"), bool("lower"), bool("digit"), bool("symbol"))
            else -> custom(a, v, target, path, msg, out)
        }
    }

    /** A user annotation marked `@Constraint(validatedBy = X::class)`. */
    private fun custom(a: Annotation, v: Any?, target: Any, path: String, msg: String, out: MutableList<Violation>) {
        val meta = a.annotationClass.java.getAnnotation(Constraint::class.java) ?: return
        val validator = meta.validatedBy.java.getDeclaredConstructor().newInstance() as? ConstraintValidator ?: return
        val name = meta.name.ifBlank { a.annotationClass.java.simpleName.replaceFirstChar { it.lowercase() } }
        val params = a.annotationClass.java.declaredMethods.filter { it.parameterCount == 0 && it.name !in setOf("message", "groups", "annotationType", "hashCode", "toString") }
            .associate { it.name to runCatching { it.invoke(a) }.getOrNull() }
        Constraints.custom(validator, name, v, target, path, msg, out, params)
    }

    private fun attr(a: Annotation, n: String): Any? = try { a.annotationClass.java.getMethod(n).invoke(a) } catch (e: NoSuchMethodException) { null }

    companion object {
        /** The validator for [c], or null when none of its members carries a constraint. */
        fun of(c: Class<*>): ReflectiveValidator? {
            val byName = LinkedHashMap<String, MutableList<Annotation>>(); val readers = HashMap<String, (Any) -> Any?>()
            fun isConstraint(a: Annotation) = a.annotationClass.java.name.startsWith("io.kest.validation.") && a.annotationClass.java.name != "io.kest.validation.Constraint" ||
                a.annotationClass.java.isAnnotationPresent(Constraint::class.java)
            for (f in c.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.isSynthetic) continue
                val anns = f.annotations.filter(::isConstraint); if (anns.isEmpty()) continue
                byName.getOrPut(f.name) { ArrayList() } += anns
                f.isAccessible = true; readers.putIfAbsent(f.name) { t -> f.get(t) }
            }
            for (m in c.declaredMethods) {
                if (Modifier.isStatic(m.modifiers) || m.parameterCount != 0 || m.isSynthetic) continue
                val anns = m.annotations.filter(::isConstraint); if (anns.isEmpty()) continue
                val prop = propertyName(m)
                byName.getOrPut(prop) { ArrayList() } += anns
                m.isAccessible = true; readers[prop] = { t -> m.invoke(t) }
            }
            // Java record components and constructor parameters carry the annotation on the parameter; read the value through the accessor
            for (ctor in c.declaredConstructors) for (p in ctor.parameters) {
                val anns = p.annotations.filter(::isConstraint); if (anns.isEmpty() || !p.isNamePresent) continue
                if (byName[p.name]?.containsAll(anns) == true) continue
                byName.getOrPut(p.name) { ArrayList() } += anns
                if (p.name !in readers) readers[p.name] = reader(c, p.name)
            }
            val checks = byName.map { (n, anns) -> Check(n, anns.distinct(), readers[n] ?: reader(c, n)) }.filter { it.annotations.isNotEmpty() }
            return if (checks.isEmpty()) null else ReflectiveValidator(checks)
        }

        private fun propertyName(m: Method): String = when {
            m.name.startsWith("get") && m.name.length > 3 -> m.name.substring(3).replaceFirstChar { it.lowercase() }
            m.name.startsWith("is") && m.name.length > 2 -> m.name.substring(2).replaceFirstChar { it.lowercase() }
            else -> m.name
        }

        private fun reader(c: Class<*>, name: String): (Any) -> Any? {
            val cap = name.replaceFirstChar { it.uppercase() }
            val getter = listOf("get$cap", "is$cap", name).firstNotNullOfOrNull { n -> runCatching { c.getMethod(n) }.getOrNull() }
            if (getter != null) return { t -> getter.invoke(t) }
            val f = runCatching { c.getDeclaredField(name).also { it.isAccessible = true } }.getOrNull()
            return { t -> f?.get(t) }
        }
    }
}
