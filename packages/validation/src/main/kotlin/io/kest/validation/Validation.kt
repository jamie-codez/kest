package io.kest.validation

import io.kest.core.Injectable
import io.kest.core.Module
import io.kest.http.ArgumentMetadata
import io.kest.http.HttpException
import io.kest.http.HttpStatus
import io.kest.http.ParamKind
import io.kest.http.Pipe
import java.util.concurrent.ConcurrentHashMap

/** Generated per annotated class by kest-processor, as the object `<Class>_Validator`. */
interface ClassValidator {
    /** Checks the properties declared by this class only; [prefix] is "" or ends with "." (nested path). */
    fun validate(target: Any, prefix: String, out: MutableList<Violation>, groups: Set<Class<*>>)
}

object Validation {
    private val NONE = Any()
    private val cache = ConcurrentHashMap<Class<*>, Any>()

    @JvmField val DEFAULT_ONLY: Set<Class<*>> = setOf(Default::class.java)

    /** All violations of [target] and its @Valid children. Empty list means valid. Pass [groups] to validate those groups instead of [Default]. */
    @JvmStatic @JvmOverloads fun validate(target: Any, vararg groups: Class<*>): List<Violation> =
        ArrayList<Violation>().also { validateInto(target, "", it, if (groups.isEmpty()) DEFAULT_ONLY else groups.toSet()) }

    @JvmOverloads fun validateInto(target: Any, prefix: String, out: MutableList<Violation>, groups: Set<Class<*>> = DEFAULT_ONLY) {
        // Walk the class chain so constraints declared on superclasses apply too.
        var c: Class<*>? = target.javaClass
        while (c != null && c != Any::class.java) {
            (validatorFor(c) as? ClassValidator)?.validate(target, prefix, out, groups)
            c = c.superclass
        }
    }

    private fun validatorFor(c: Class<*>): Any {
        cache[c]?.let { return it }
        val found: Any = if (c.name.startsWith("java.") || c.name.startsWith("kotlin.")) NONE else try {
            // One class lookup per type, cached. The generated object is named <Outer>_<Inner>_Validator in the same package.
            Class.forName(c.name.replace('$', '_') + "_Validator", true, c.classLoader).getField("INSTANCE").get(null)
        } catch (e: ClassNotFoundException) {
            // no generated validator (Scala, Groovy, or a class the processor did not see): read the constraint annotations by reflection
            ReflectiveValidator.of(c) ?: NONE
        }
        cache[c] = found
        return found
    }
}

/** 400 whose body lists every failed constraint: `{"statusCode":400,"message":["email must be an email", ...]}` */
class ValidationException(val violations: List<Violation>) :
    HttpException(HttpStatus.BAD_REQUEST.code, "Validation failed", HttpStatus.BAD_REQUEST.reason, violations.map { it.message })

/**
 * The equivalent of NestJS's ValidationPipe. Validates request bodies (and each element of a body array).
 * Enable it with `container.http(adapter) { usePipes(ValidationPipe::class) }`.
 */
@Injectable
/**
 * Validates bodies, whole-object `@QueryParam` / `@PathParam` bindings and, with [validateCustomDecorators], values from custom parameter decorators (NestJS `validateCustomDecorators`, off by default).
 * Use the instance form to turn that on: `usePipes(ValidationPipe(validateCustomDecorators = true))`.
 */
open class ValidationPipe @JvmOverloads constructor(private val stopAtFirstError: Boolean = false, private val groups: List<Class<*>> = emptyList(), val validateCustomDecorators: Boolean = false) : Pipe {
    override fun transform(value: Any?, meta: ArgumentMetadata): Any? {
        if (value == null) return value
        if (meta.kind == ParamKind.CUSTOM && !validateCustomDecorators) return value
        // bodies, custom decorators, and whole-object @QueryParam / @PathParam bindings; single scalars have nothing to validate
        if (meta.kind != ParamKind.BODY && meta.kind != ParamKind.CUSTOM && !(meta.kind in setOf(ParamKind.QUERY, ParamKind.PARAM) && (meta.name == "query" || meta.name == "param") && value !is CharSequence && value !is Number && value !is Boolean)) return value
        val active = (meta.groups.ifEmpty { groups }).let { if (it.isEmpty()) Validation.DEFAULT_ONLY else it.toSet() }
        val violations = ArrayList<Violation>()
        if (value is Iterable<*>) value.forEachIndexed { i, e -> if (e != null) Validation.validateInto(e, "[$i].", violations, active) }
        else Validation.validateInto(value, "", violations, active)
        if (violations.isNotEmpty()) throw ValidationException(if (stopAtFirstError) violations.take(1) else violations)
        return value
    }
}

/** `imports = [ValidationModule::class]` makes ValidationPipe available to `usePipes(ValidationPipe::class)`. */
@Module(providers = [ValidationPipe::class], exports = [ValidationPipe::class])
class ValidationModule
