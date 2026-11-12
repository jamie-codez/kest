package io.kest.validation

import java.math.BigDecimal
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

class Violation(
    /** Dotted path of the property, e.g. `address.city` or `items[0].qty`. */
    val path: String,
    /** Constraint name, e.g. `email`, `size`. */
    val constraint: String,
    val message: String,
)

/**
 * The checks the generated validators call. Public because generated code lives in your module,
 * but you can also call them directly from hand-written validation.
 * Argument order is always (value, path, message, out, ...constraint parameters).
 */
object Constraints {
    private val EMAIL = Regex("^[A-Za-z0-9._%+\\-]+@[A-Za-z0-9\\-]+(\\.[A-Za-z0-9\\-]+)*\\.[A-Za-z]{2,}$")
    private val UUID = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
    private val regexCache = ConcurrentHashMap<String, Regex>()

    private fun fail(out: MutableList<Violation>, path: String, constraint: String, custom: String, default: String) {
        out += Violation(path, constraint, custom.ifEmpty { default })
    }

    fun notBlank(v: Any?, path: String, message: String, out: MutableList<Violation>) {
        if (v == null || (v is CharSequence && v.isBlank())) fail(out, path, "notBlank", message, "$path should not be empty")
    }

    fun notEmpty(v: Any?, path: String, message: String, out: MutableList<Violation>) {
        if (v == null || sizeOf(v) == 0) fail(out, path, "notEmpty", message, "$path should not be empty")
    }

    fun email(v: Any?, path: String, message: String, out: MutableList<Violation>) {
        if (v != null && !(v is CharSequence && EMAIL.matches(v))) fail(out, path, "email", message, "$path must be an email")
    }

    fun url(v: Any?, path: String, message: String, out: MutableList<Violation>) {
        if (v == null) return
        val ok = v is CharSequence && runCatching {
            val u = URI(v.toString()); u.scheme?.lowercase() in setOf("http", "https", "ftp") && !u.host.isNullOrEmpty()
        }.getOrDefault(false)
        if (!ok) fail(out, path, "url", message, "$path must be a URL address")
    }

    fun uuid(v: Any?, path: String, message: String, out: MutableList<Violation>) {
        if (v != null && !(v is java.util.UUID || (v is CharSequence && UUID.matches(v)))) fail(out, path, "uuid", message, "$path must be a UUID")
    }

    fun size(v: Any?, path: String, message: String, out: MutableList<Violation>, min: Int, max: Int) {
        if (v == null) return
        val n = sizeOf(v) ?: return
        if (n in min..max) return
        val text = v is CharSequence
        val default = when {
            max == Int.MAX_VALUE -> if (text) "$path must be longer than or equal to $min characters" else "$path must contain at least $min elements"
            min <= 0 -> if (text) "$path must be shorter than or equal to $max characters" else "$path must contain no more than $max elements"
            else -> if (text) "$path must be between $min and $max characters long" else "$path must contain between $min and $max elements"
        }
        fail(out, path, "size", message, default)
    }

    fun min(v: Any?, path: String, message: String, out: MutableList<Violation>, min: Long) {
        val d = number(v, path, out) ?: return
        if (d < BigDecimal.valueOf(min)) fail(out, path, "min", message, "$path must not be less than $min")
    }

    fun max(v: Any?, path: String, message: String, out: MutableList<Violation>, max: Long) {
        val d = number(v, path, out) ?: return
        if (d > BigDecimal.valueOf(max)) fail(out, path, "max", message, "$path must not be greater than $max")
    }

    fun positive(v: Any?, path: String, message: String, out: MutableList<Violation>) {
        val d = number(v, path, out) ?: return
        if (d.signum() <= 0) fail(out, path, "positive", message, "$path must be a positive number")
    }

    fun positiveOrZero(v: Any?, path: String, message: String, out: MutableList<Violation>) {
        val d = number(v, path, out) ?: return
        if (d.signum() < 0) fail(out, path, "positiveOrZero", message, "$path must not be a negative number")
    }

    fun negative(v: Any?, path: String, message: String, out: MutableList<Violation>) {
        val d = number(v, path, out) ?: return
        if (d.signum() >= 0) fail(out, path, "negative", message, "$path must be a negative number")
    }

    fun negativeOrZero(v: Any?, path: String, message: String, out: MutableList<Violation>) {
        val d = number(v, path, out) ?: return
        if (d.signum() > 0) fail(out, path, "negativeOrZero", message, "$path must not be a positive number")
    }

    private val PHONE_CHARS = Regex("^\\+?[0-9 ().\\-]+$")
    private val HOST = Regex("^(?=.{1,253}$)([A-Za-z0-9]([A-Za-z0-9\\-]{0,61}[A-Za-z0-9])?)(\\.[A-Za-z0-9]([A-Za-z0-9\\-]{0,61}[A-Za-z0-9])?)*$")
    private val MAC = Regex("^([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}$")
    private val IPV4 = Regex("^(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}$")
    private val SLUG = Regex("^[a-z0-9]+(-[a-z0-9]+)*$")
    private val ADDRESS_CHARS = Regex("^[\\p{L}\\p{N} .,#/'\\-]+$")

    private fun str(v: Any?): String? = (v as? CharSequence)?.toString()
    private fun check(v: Any?, path: String, constraint: String, message: String, out: MutableList<Violation>, default: String, ok: (String) -> Boolean) {
        if (v == null) return
        val t = str(v)
        if (t == null || !ok(t)) fail(out, path, constraint, message, default)
    }

    fun minLength(v: Any?, path: String, message: String, out: MutableList<Violation>, min: Int) {
        if (v == null) return
        val n = sizeOf(v) ?: return
        if (n < min) fail(out, path, "minLength", message, "$path must be at least $min characters long")
    }
    fun maxLength(v: Any?, path: String, message: String, out: MutableList<Violation>, max: Int) {
        if (v == null) return
        val n = sizeOf(v) ?: return
        if (n > max) fail(out, path, "maxLength", message, "$path must be at most $max characters long")
    }
    fun phone(v: Any?, path: String, message: String, out: MutableList<Violation>) = check(v, path, "phone", message, out, "$path must be a phone number") { t ->
        PHONE_CHARS.matches(t) && t.count { it.isDigit() } in 7..15 && (!t.contains('+') || t.trim().startsWith("+"))
    }
    fun ipAddress(v: Any?, path: String, message: String, out: MutableList<Violation>, version: Int) = check(v, path, "ipAddress", message, out, "$path must be an IP address" + if (version == 0) "" else " (v$version)") { t ->
        val v4 = IPV4.matches(t); val v6 = !v4 && t.contains(':') && t.all { it.isLetterOrDigit() && it.code < 128 || it == ':' || it == '.' } && runCatching { java.net.InetAddress.getByName(t) is java.net.Inet6Address }.getOrDefault(false)
        when (version) { 4 -> v4; 6 -> v6; else -> v4 || v6 }
    }
    fun macAddress(v: Any?, path: String, message: String, out: MutableList<Violation>) = check(v, path, "macAddress", message, out, "$path must be a MAC address") { MAC.matches(it) }
    fun hostname(v: Any?, path: String, message: String, out: MutableList<Violation>) = check(v, path, "hostname", message, out, "$path must be a host name") { HOST.matches(it) }
    fun address(v: Any?, path: String, message: String, out: MutableList<Violation>, min: Int, max: Int, requireNumber: Boolean) = check(v, path, "address", message, out, "$path must be an address of $min to $max characters") { t ->
        val s = t.trim(); s.length in min..max && ADDRESS_CHARS.matches(s) && s.any { it.isLetter() } && (!requireNumber || s.any { it.isDigit() })
    }
    fun alpha(v: Any?, path: String, message: String, out: MutableList<Violation>) = check(v, path, "alpha", message, out, "$path must contain only letters") { it.isNotEmpty() && it.all(Char::isLetter) }
    fun alphanumeric(v: Any?, path: String, message: String, out: MutableList<Violation>) = check(v, path, "alphanumeric", message, out, "$path must contain only letters and digits") { it.isNotEmpty() && it.all(Char::isLetterOrDigit) }
    fun numeric(v: Any?, path: String, message: String, out: MutableList<Violation>) = check(v, path, "numeric", message, out, "$path must contain only digits") { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }
    fun slug(v: Any?, path: String, message: String, out: MutableList<Violation>) = check(v, path, "slug", message, out, "$path must be a slug (lower-case letters, digits and hyphens)") { SLUG.matches(it) }
    fun jsonString(v: Any?, path: String, message: String, out: MutableList<Violation>) = check(v, path, "json", message, out, "$path must be valid JSON") { runCatching { io.kest.core.Json.parse(it) }.isSuccess }
    fun countryCode(v: Any?, path: String, message: String, out: MutableList<Violation>) = check(v, path, "countryCode", message, out, "$path must be an ISO 3166-1 alpha-2 country code") { it in java.util.Locale.getISOCountries().toSet() }
    fun creditCard(v: Any?, path: String, message: String, out: MutableList<Violation>) = check(v, path, "creditCard", message, out, "$path must be a credit card number") { t ->
        val d = t.filter { it != ' ' && it != '-' }
        d.length in 12..19 && d.all { it in '0'..'9' } && d.reversed().mapIndexed { i, c -> val n = c - '0'; if (i % 2 == 1) (n * 2).let { if (it > 9) it - 9 else it } else n }.sum() % 10 == 0
    }
    fun strongPassword(v: Any?, path: String, message: String, out: MutableList<Violation>, minLength: Int, upper: Boolean, lower: Boolean, digit: Boolean, symbol: Boolean) = check(v, path, "strongPassword", message, out,
        "$path must be at least $minLength characters with ${listOfNotNull(if (lower) "a lower-case letter" else null, if (upper) "an upper-case letter" else null, if (digit) "a digit" else null, if (symbol) "a symbol" else null).joinToString(", ")}") { t ->
        t.length >= minLength && (!lower || t.any(Char::isLowerCase)) && (!upper || t.any(Char::isUpperCase)) && (!digit || t.any(Char::isDigit)) && (!symbol || t.any { !it.isLetterOrDigit() && !it.isWhitespace() })
    }
    fun isoDate(v: Any?, path: String, message: String, out: MutableList<Violation>) = check(v, path, "isoDate", message, out, "$path must be an ISO 8601 date or date-time") { t ->
        runCatching { java.time.LocalDate.parse(t) }.isSuccess || runCatching { java.time.OffsetDateTime.parse(t) }.isSuccess || runCatching { java.time.LocalDateTime.parse(t) }.isSuccess
    }

    fun pattern(v: Any?, path: String, message: String, out: MutableList<Violation>, regex: String) {
        if (v == null) return
        val re = regexCache.getOrPut(regex) { Regex(regex) }
        if (!(v is CharSequence && re.matches(v))) fail(out, path, "pattern", message, "$path must match $regex regular expression")
    }

    fun oneOf(v: Any?, path: String, message: String, out: MutableList<Violation>, values: List<String>) {
        if (v == null) return
        val text = if (v is Enum<*>) v.name else v.toString()
        if (text !in values) fail(out, path, "oneOf", message, "$path must be one of the following values: ${values.joinToString(", ")}")
    }

    /** @Valid: validate the nested object, or each element of an iterable / array, in the same groups. */
    fun nested(v: Any?, path: String, out: MutableList<Violation>, groups: Set<Class<*>> = Validation.DEFAULT_ONLY) {
        when (v) {
            null -> {}
            is Iterable<*> -> v.forEachIndexed { i, e -> if (e != null) Validation.validateInto(e, "$path[$i].", out, groups) }
            is Array<*> -> v.forEachIndexed { i, e -> if (e != null) Validation.validateInto(e, "$path[$i].", out, groups) }
            else -> Validation.validateInto(v, "$path.", out, groups)
        }
    }

    /**
     * Whether a constraint declared with [declared] groups runs when [active] groups are being validated.
     * A constraint with no group belongs to [Default]; validating a group also validates the groups it extends.
     */
    fun applies(active: Set<Class<*>>, vararg declared: Class<*>): Boolean {
        val want = if (declared.isEmpty()) arrayOf<Class<*>>(Default::class.java) else declared
        return want.any { d -> active.any { a -> d.isAssignableFrom(a) } }
    }

    /** Runs a user-written [ConstraintValidator] (see [Constraint]). */
    fun custom(validator: ConstraintValidator, name: String, v: Any?, target: Any, path: String, message: String, out: MutableList<Violation>, params: Map<String, Any?>) {
        val ctx = ConstraintContext(target, path, params)
        if (validator.isValid(v, ctx)) return
        val text = ctx.message?.let { if (it.startsWith(path)) it else "$path $it" } ?: message.ifEmpty { "$path is invalid" }
        out += Violation(path, name, text)
    }

    private fun sizeOf(v: Any): Int? = when (v) {
        is CharSequence -> v.length
        is Collection<*> -> v.size
        is Map<*, *> -> v.size
        is Array<*> -> v.size
        else -> if (v.javaClass.isArray) java.lang.reflect.Array.getLength(v) else null
    }

    /** Null is skipped (optional). A non-numeric value is reported rather than crashing. */
    private fun number(v: Any?, path: String, out: MutableList<Violation>): BigDecimal? {
        if (v == null) return null
        if (v is Number) return runCatching { BigDecimal(v.toString()) }.getOrNull()
            ?: run { fail(out, path, "number", "", "$path must be a number"); null }
        fail(out, path, "number", "", "$path must be a number")
        return null
    }
}
