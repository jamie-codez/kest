package io.kest.validation

import kotlin.reflect.KClass

// Constraint annotations, the Kest equivalent of class-validator's decorators.
// Put them on constructor properties:   data class CreateUserDto(@NotBlank @Email val email: String)
// - `message` overrides the default message; leave it empty for the built-in one.
// - null values pass every constraint except @NotBlank / @NotEmpty (use a nullable type for "optional").
// - The KSP processor generates a `<Class>_Validator` for every class that uses these; nothing is read reflectively.


@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class NotBlank(val message: String = "", val groups: Array<KClass<*>> = [])

@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class NotEmpty(val message: String = "", val groups: Array<KClass<*>> = [])

@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Email(val message: String = "", val groups: Array<KClass<*>> = [])

@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Url(val message: String = "", val groups: Array<KClass<*>> = [])

@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Uuid(val message: String = "", val groups: Array<KClass<*>> = [])

/** Length of a String, or number of elements of a Collection / Map / array. */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Size(val min: Int = 0, val max: Int = Int.MAX_VALUE, val message: String = "", val groups: Array<KClass<*>> = [])

@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Min(val value: Long, val message: String = "", val groups: Array<KClass<*>> = [])

@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Max(val value: Long, val message: String = "", val groups: Array<KClass<*>> = [])

@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Positive(val message: String = "", val groups: Array<KClass<*>> = [])

@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class PositiveOrZero(val message: String = "", val groups: Array<KClass<*>> = [])

@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Negative(val message: String = "", val groups: Array<KClass<*>> = [])

@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class NegativeOrZero(val message: String = "", val groups: Array<KClass<*>> = [])

/** The whole string must match [regex]. */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Pattern(val regex: String, val message: String = "", val groups: Array<KClass<*>> = [])

/** The value (or its enum name / toString) must be one of [values]. */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class OneOf(val values: Array<String>, val message: String = "", val groups: Array<KClass<*>> = [])

/** class-validator's @ValidateNested: validate the nested object, or every element of a collection. */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Valid(val message: String = "", val groups: Array<KClass<*>> = [])


/** The group of every constraint that names no group. Validating without groups validates this one. */
interface Default

/**
 * Makes your own annotation a constraint (class-validator `registerDecorator`, Bean Validation `@Constraint`).
 * The annotation should have `message` and `groups` members like the built-in ones; any other members are passed to the validator in [ConstraintContext.params].
 * ```
 * @Constraint(validatedBy = StrongPasswordValidator::class)
 * annotation class StrongPassword(val minLength: Int = 10, val message: String = "", val groups: Array<KClass<*>> = [])
 * ```
 */
@Target(AnnotationTarget.ANNOTATION_CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class Constraint(val validatedBy: KClass<out ConstraintValidator>, val name: String = "")

/** Implement with a public no-argument constructor; one instance is created per validated class and reused. */
fun interface ConstraintValidator {
    /** True when [value] is acceptable. Null values are passed in: return true to treat null as "optional". */
    fun isValid(value: Any?, context: ConstraintContext): Boolean
}

/** What a custom [ConstraintValidator] can see. */
class ConstraintContext(
    /** The whole object being validated, for rules across fields (`password == confirmation`). */
    val target: Any,
    /** The dotted path of the property. */
    val path: String,
    /** The other members of the constraint annotation, e.g. `minLength`. */
    val params: Map<String, Any?>,
) {
    internal var message: String? = null
    /** Replaces the failure message for this check: `context.message("must contain a digit")` (the path is prepended when the text does not start with it). */
    fun message(text: String) { message = text }
    fun int(name: String, default: Int = 0): Int = (params[name] as? Number)?.toInt() ?: default
    fun string(name: String, default: String = ""): String = params[name] as? String ?: default
    fun bool(name: String, default: Boolean = false): Boolean = params[name] as? Boolean ?: default
}

// ---- strings: lengths, formats ----
// Every one takes `message` (your own text; `{min}`-style placeholders are not needed, write the number) and `groups`.

/** At least [value] characters (or elements). */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class MinLength(val value: Int, val message: String = "", val groups: Array<KClass<*>> = [])

/** At most [value] characters (or elements). */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class MaxLength(val value: Int, val message: String = "", val groups: Array<KClass<*>> = [])

/** A phone number in international form: optional `+`, 7 to 15 digits, with spaces, dots, dashes and parentheses allowed between them (E.164 digits). */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Phone(val message: String = "", val groups: Array<KClass<*>> = [])

/** An IP address. [version] 4, 6, or 0 for either. */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class IpAddress(val version: Int = 0, val message: String = "", val groups: Array<KClass<*>> = [])

/** A MAC address (`00:1A:2B:3C:4D:5E` or with dashes). */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class MacAddress(val message: String = "", val groups: Array<KClass<*>> = [])

/** A host name (`example.com`, `api.internal`) without scheme or port. */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Hostname(val message: String = "", val groups: Array<KClass<*>> = [])

/** A postal address line: letters, digits, spaces and `. , # / ' -` between [min] and [max] characters, containing at least one letter and one digit unless [requireNumber] is false. A shape check, not a lookup of a real address. */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Address(val min: Int = 5, val max: Int = 200, val requireNumber: Boolean = true, val message: String = "", val groups: Array<KClass<*>> = [])

/** Only letters (any language). */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Alpha(val message: String = "", val groups: Array<KClass<*>> = [])

/** Only letters and digits. */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Alphanumeric(val message: String = "", val groups: Array<KClass<*>> = [])

/** Only digits. */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Numeric(val message: String = "", val groups: Array<KClass<*>> = [])

/** A URL-safe slug: lower-case letters, digits and single hyphens. */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Slug(val message: String = "", val groups: Array<KClass<*>> = [])

/** A valid JSON document. */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class JsonString(val message: String = "", val groups: Array<KClass<*>> = [])

/** An ISO-3166 alpha-2 country code (`KE`, `US`). */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class CountryCode(val message: String = "", val groups: Array<KClass<*>> = [])

/** A credit-card number that passes the Luhn check (spaces and dashes allowed). */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class CreditCard(val message: String = "", val groups: Array<KClass<*>> = [])

/** At least [minLength] characters with a lower-case letter, an upper-case letter, a digit and a symbol (each can be switched off). */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class StrongPassword(val minLength: Int = 8, val upper: Boolean = true, val lower: Boolean = true, val digit: Boolean = true, val symbol: Boolean = true, val message: String = "", val groups: Array<KClass<*>> = [])

/** An ISO-8601 date (`2026-11-12`) or date-time (`2026-11-12T10:15:30Z`). */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class IsoDate(val message: String = "", val groups: Array<KClass<*>> = [])
