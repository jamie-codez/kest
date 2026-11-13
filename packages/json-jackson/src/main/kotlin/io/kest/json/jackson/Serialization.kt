package io.kest.json.jackson

import com.fasterxml.jackson.core.JsonGenerator
import com.fasterxml.jackson.databind.AnnotationIntrospector
import com.fasterxml.jackson.databind.JsonSerializer
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.PropertyName
import com.fasterxml.jackson.databind.SerializerProvider
import com.fasterxml.jackson.databind.introspect.Annotated
import com.fasterxml.jackson.databind.introspect.AnnotatedMember
import com.fasterxml.jackson.databind.introspect.JacksonAnnotationIntrospector
import io.kest.core.Injectable
import io.kest.http.CallHandler
import io.kest.http.Codec
import io.kest.http.ExecutionContext
import io.kest.http.HttpMethod
import io.kest.http.HttpResponse
import io.kest.http.Interceptor
import io.kest.http.Metadata
import kotlin.reflect.KClass

// class-transformer for the JVM: @Exclude, @Expose, @Transform and serialisation groups, applied by ClassSerializerInterceptor.

/** Leaves the property out of JSON, in both directions (class-transformer `@Exclude()`). */
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY_GETTER) @Retention(AnnotationRetention.RUNTIME)
annotation class Exclude

/**
 * Renames the property in JSON ([name]) and/or shows it only to some [groups] (class-transformer `@Expose({ name, groups })`).
 * A property with groups is hidden unless the handler asks for one of them with [SerializeGroups].
 */
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY_GETTER) @Retention(AnnotationRetention.RUNTIME)
annotation class Expose(val name: String = "", val groups: Array<KClass<*>> = [])

/** Rewrites the value on its way out (class-transformer `@Transform`): `@Transform(MaskEmail::class) val email: String`. The transformer needs a no-argument constructor. */
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY_GETTER) @Retention(AnnotationRetention.RUNTIME)
annotation class Transform(val with: KClass<out ValueTransformer>)

fun interface ValueTransformer { fun transform(value: Any?): Any? }

/** On a handler or controller: the groups whose `@Expose(groups = ...)` properties to include (class-transformer `@SerializeOptions({ groups })`). */
@Metadata
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class SerializeGroups(vararg val value: KClass<*>)

/** The view of a response with no groups asked for: group-restricted properties stay hidden. */
interface PublicView

internal class KestIntrospector : JacksonAnnotationIntrospector() {
    /**
     * The annotation on this member, or, for a Kotlin class, on the constructor parameter of the same name: `@Exclude val password: String` puts the annotation on the
     * parameter, not on the getter Jackson reads.
     */
    private fun <A : Annotation> find(a: Annotated, type: Class<A>): A? {
        a.getAnnotation(type)?.let { return it }
        val owner = when (a) { is AnnotatedMember -> a.declaringClass; else -> return null }
        val prop = when (a) {
            is com.fasterxml.jackson.databind.introspect.AnnotatedMethod -> a.name.removePrefix("get").removePrefix("is").replaceFirstChar { it.lowercase() }
            is com.fasterxml.jackson.databind.introspect.AnnotatedField -> a.name
            else -> return null
        }
        return try {
            owner.kotlin.constructors.firstOrNull { it.parameters.any { p -> p.name == prop } }?.parameters?.firstOrNull { it.name == prop }
                ?.annotations?.firstOrNull { type.isInstance(it) }?.let(type::cast)
        } catch (e: Throwable) { null }
    }

    override fun hasIgnoreMarker(m: AnnotatedMember): Boolean = find(m, Exclude::class.java) != null || super.hasIgnoreMarker(m)
    override fun findNameForSerialization(a: Annotated): PropertyName? =
        find(a, Expose::class.java)?.name?.takeIf { it.isNotEmpty() }?.let { PropertyName.construct(it) } ?: super.findNameForSerialization(a)
    override fun findNameForDeserialization(a: Annotated): PropertyName? =
        find(a, Expose::class.java)?.name?.takeIf { it.isNotEmpty() }?.let { PropertyName.construct(it) } ?: super.findNameForDeserialization(a)
    override fun findViews(a: Annotated): Array<Class<*>>? =
        find(a, Expose::class.java)?.groups?.takeIf { it.isNotEmpty() }?.map { it.java }?.toTypedArray() ?: super.findViews(a)
    override fun findSerializer(a: Annotated): Any? {
        val t = find(a, Transform::class.java) ?: return super.findSerializer(a)
        val transformer = t.with.java.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        return object : JsonSerializer<Any?>() {
            override fun serialize(value: Any?, g: JsonGenerator, p: SerializerProvider) {
                val out = transformer.transform(value)
                if (out == null) g.writeNull() else p.defaultSerializeValue(out, g)
            }
        }
    }
}

/** Adds the Kest annotations to [mapper]; [JacksonCodec] does this for its own mapper. */
fun ObjectMapper.withKestAnnotations(): ObjectMapper = apply {
    val pair = AnnotationIntrospector.pair(KestIntrospector(), serializationConfig.annotationIntrospector)
    setAnnotationIntrospector(pair)
}

/**
 * NestJS `ClassSerializerInterceptor`: serialises what a handler returns with `@Exclude`, `@Expose` and `@Transform` applied, and the groups from `@SerializeGroups`.
 * `@UseInterceptors(ClassSerializerInterceptor::class)` on a handler or controller, or `useInterceptors(ClassSerializerInterceptor::class)` for every response.
 * Only plain results are touched: an `HttpResponse`, a stream or a `String` passes through. Needs the Jackson codec.
 */
@Injectable
class ClassSerializerInterceptor(private val codec: Codec) : Interceptor {
    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? {
        val result = next.handle() ?: return null
        if (result is HttpResponse || result is String || result is ByteArray || result is io.kest.http.ResponseStream || result is Unit) return result
        val jackson = codec as? JacksonCodec ?: return result
        val groups = ctx.annotation<SerializeGroups>()?.value?.map { it.java } ?: listOf(PublicView::class.java)
        val view = if (groups.size == 1) groups[0] else groups[0]
        val bytes = jackson.writeWithView(result, view, groups)
        return HttpResponse(if (ctx.request.method == HttpMethod.POST) 201 else 200, mapOf("content-type" to "application/json"), bytes)
    }
}

internal object KestIntrospectorLookup {
    fun groups(m: AnnotatedMember): List<Class<*>>? {
        val prop = when (m) { is com.fasterxml.jackson.databind.introspect.AnnotatedMethod -> m.name.removePrefix("get").removePrefix("is").replaceFirstChar { it.lowercase() }; is com.fasterxml.jackson.databind.introspect.AnnotatedField -> m.name; else -> return null }
        return try { m.declaringClass.kotlin.constructors.firstOrNull { it.parameters.any { p -> p.name == prop } }?.parameters?.firstOrNull { it.name == prop }?.annotations?.filterIsInstance<Expose>()?.firstOrNull()?.groups?.map { it.java } } catch (e: Throwable) { null }
    }
}
