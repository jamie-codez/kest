package io.kest.core

import kotlin.reflect.KClass
import kotlin.reflect.KType

/**
 * Marks an annotation as discoverable: the processor then lists every provider method (and class) that carries it, so a package
 * can find them at startup without reflection. This is how `@Cron`, `@OnEvent`, `@MessagePattern`, `@CommandHandler`,
 * `@Process`... are wired.
 * ```
 * @Discoverable @Target(AnnotationTarget.FUNCTION) annotation class OnEvent(val value: String)
 * ```
 */
@Target(AnnotationTarget.ANNOTATION_CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class Discoverable

class ParamRef(val name: String, val type: KType, val annotations: List<Annotation> = emptyList())

/** One annotated method of a provider, callable without reflection. [call] takes the provider instance and the arguments. */
class MethodRef(
    val name: String,
    val params: List<ParamRef>,
    val returnType: KType?,
    val annotations: List<Annotation>,
    /** Decorators on the method, as the HTTP layer understands them: guards, interceptors, filters and pipes to run, and readable metadata. */
    val guards: List<KClass<*>> = emptyList(),
    val interceptors: List<KClass<*>> = emptyList(),
    val filters: List<KClass<*>> = emptyList(),
    val pipes: List<KClass<*>> = emptyList(),
    val metadata: List<Annotation> = emptyList(),
    val call: suspend (Any, Array<Any?>) -> Any?,
)

/** Attached by the processor to every provider that has discoverable annotations on the class or its methods. */
class Handlers(
    val owner: KClass<*>,
    val classAnnotations: List<Annotation>,
    val methods: List<MethodRef>,
    /** Decorators on the class itself (they apply to every handler in it). */
    val guards: List<KClass<*>> = emptyList(),
    val interceptors: List<KClass<*>> = emptyList(),
    val filters: List<KClass<*>> = emptyList(),
    val pipes: List<KClass<*>> = emptyList(),
    val metadata: List<Annotation> = emptyList(),
)

/** A discovered method together with the provider instance it belongs to and the annotation that matched. */
class BoundMethod<A : Annotation>(val instance: Any, val owner: KClass<*>, val method: MethodRef, val annotation: A, val handlers: Handlers) {
    val classAnnotations: List<Annotation> get() = handlers.classAnnotations
    suspend fun invoke(vararg args: Any?): Any? = method.call(instance, arrayOf(*args))
    inline fun <reified C : Annotation> classAnnotation(): C? = classAnnotations.firstOrNull { it is C } as C?
}

/** Every method on any singleton provider that carries annotation [type]. */
fun <A : Annotation> Container.methodsWith(type: KClass<A>): List<BoundMethod<A>> =
    providers().flatMap { (def, instance) ->
        def.attachments.filterIsInstance<Handlers>().flatMap { h ->
            h.methods.flatMap { m ->
                m.annotations.filter { type.isInstance(it) }.map { a ->
                    @Suppress("UNCHECKED_CAST")
                    BoundMethod(instance, def.type, m, a as A, h)
                }
            }
        }
    }

inline fun <reified A : Annotation> Container.methodsWith(): List<BoundMethod<A>> = methodsWith(A::class)

/** Every provider whose class carries annotation [type] (e.g. `@WebSocketGateway`, `@Processor`), with its handlers. */
fun <A : Annotation> Container.classesWith(type: KClass<A>): List<Triple<Any, A, Handlers>> =
    providers().mapNotNull { (def, instance) ->
        val h = def.attachments.filterIsInstance<Handlers>().firstOrNull() ?: return@mapNotNull null
        val a = h.classAnnotations.firstOrNull { type.isInstance(it) } ?: return@mapNotNull null
        @Suppress("UNCHECKED_CAST")
        Triple(instance, a as A, h)
    }
