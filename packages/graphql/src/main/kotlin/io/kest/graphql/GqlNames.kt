package io.kest.graphql

import io.kest.core.ParamRef
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.full.memberProperties
import kotlin.reflect.full.primaryConstructor

/** A property of a class as the schema sees it: its Kotlin name, its type, and the annotations written on it. */
internal class GqlProp(val kotlinName: String, val type: KType, val annotations: List<Annotation>, val optional: Boolean = false) {
    /** The name in the schema: the `@GqlField(name = ...)` if one is written, else the Kotlin name. */
    val sdlName: String get() = annotations.firstNotNullOfOrNull { it as? GqlField }?.name?.ifEmpty { null } ?: kotlinName
}

/** The members of a class the schema shows: its constructor properties (or all its properties), without the `@GqlIgnore` ones. */
internal fun gqlProps(c: KClass<*>): List<GqlProp> {
    val fromCtor = c.primaryConstructor?.parameters?.mapNotNull { p ->
        p.name?.let { n -> GqlProp(n, p.type, p.annotations + (c.memberProperties.firstOrNull { it.name == n }?.annotations ?: emptyList()), p.isOptional) }
    }
    val all = fromCtor ?: c.memberProperties.map { GqlProp(it.name, it.returnType, it.annotations) }
    return all.filter { p -> p.annotations.none { it is GqlIgnore } }
}

/** The schema name of a resolver parameter: its `@GqlArg(name = ...)` if written, else the Kotlin parameter name. */
internal fun gqlArgName(p: ParamRef): String = p.annotations.firstNotNullOfOrNull { it as? GqlArg }?.name?.ifEmpty { null } ?: p.name

/**
 * Input objects arrive keyed by their schema names. Rewrites those keys to the Kotlin property names, recursively, so the codec can build the class.
 * Values that are not objects (scalars, enums, lists of them, JSON maps) come back unchanged.
 */
internal fun toKotlinInput(value: Any?, t: KType): Any? {
    if (value == null) return null
    if (value is List<*>) {
        val item = t.arguments.firstOrNull()?.type ?: return value
        return value.map { toKotlinInput(it, item) }
    }
    val c = t.classifier as? KClass<*> ?: return value
    if (value !is Map<*, *> || c.java.name.startsWith("kotlin.") || Map::class.java.isAssignableFrom(c.java)) return value
    val props = gqlProps(c).associateBy { it.sdlName }
    val out = LinkedHashMap<Any?, Any?>()
    for ((k, v) in value) {
        val p = props[k as? String]
        out[p?.kotlinName ?: k] = if (p == null) v else toKotlinInput(v, p.type)
    }
    return out
}

private val renamedOutputs = ConcurrentHashMap<Pair<Class<*>, String>, String>()

/**
 * The Kotlin property an output field reads when its schema name differs from it (`@GqlField(name = "full_name") val name`), or null when the field
 * is read by its own name. Maps are read by key, so they never need this.
 */
internal fun renamedProperty(source: Any?, field: String): String? {
    if (source == null || source is Map<*, *>) return null
    val kotlin = renamedOutputs.getOrPut(source.javaClass to field) {
        runCatching { gqlProps(source.javaClass.kotlin).firstOrNull { it.sdlName == field }?.kotlinName }.getOrNull()?.takeIf { it != field } ?: ""
    }
    return kotlin.ifEmpty { null }
}
