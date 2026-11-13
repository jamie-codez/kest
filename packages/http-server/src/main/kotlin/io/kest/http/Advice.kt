package io.kest.http

import io.kest.core.*
import kotlin.reflect.KClass

/**
 * Spring's `@ControllerAdvice`: one class that turns exceptions from ANY controller into responses, so handlers can just throw.
 * Methods marked [ExceptionHandler] receive the exception (and optionally the [HttpRequest] or [ExecutionContext]) and return the body, or a whole [HttpResponse].
 * ```
 * @ControllerAdvice
 * class ApiErrors {
 *     @ExceptionHandler(OrderNotFound::class) @ResponseStatus(404)
 *     fun notFound(e: OrderNotFound) = mapOf("error" to "order_not_found", "id" to e.id)
 *
 *     @ExceptionHandler fun invalid(e: ConstraintViolation, request: HttpRequest) = HttpResponse(422, ..., ...)
 *     @ExceptionHandler fun fallback(e: Exception) = mapOf("error" to "internal")          // everything else
 * }
 * ```
 * List the class in a module's `providers`. When several handlers match, the one for the most specific exception type wins. [ExceptionFilter]s on a handler or controller
 * still run first; the advice sits between them and the framework's default JSON error. It also answers 404 and 405 and the framework's own errors (validation, auth).
 */
@Injectable
@Discoverable
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class ControllerAdvice

/** Marks a method of a [ControllerAdvice] as handling exceptions of the listed types (default: the type of its first parameter). */
@Discoverable
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class ExceptionHandler(vararg val value: KClass<out Throwable> = [])

/** Status code of the response an [ExceptionHandler] returns a body for. Without it: the exception's own status if it is an [HttpException], else 500. */
@Discoverable
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class ResponseStatus(val value: Int)

/** The advice as one filter, installed by the server when any `@ExceptionHandler` exists. */
internal class AdviceFilter(container: Container) : ExceptionFilter {
    private class Entry(val bound: BoundMethod<ExceptionHandler>, val types: List<KClass<*>>)
    private val entries: List<Entry> = container.methodsWith(ExceptionHandler::class).map { b ->
        val declared = b.annotation.value.toList()
        val first = b.method.params.firstOrNull { (it.type.classifier as? KClass<*>)?.let { c -> Throwable::class.java.isAssignableFrom(c.java) } == true }?.type?.classifier as? KClass<*>
        Entry(b, declared.ifEmpty { listOfNotNull(first ?: Throwable::class) })
    }
    val isEmpty get() = entries.isEmpty()

    private fun distance(e: Throwable, type: KClass<*>): Int? {
        if (!type.java.isInstance(e)) return null
        var d = 0; var c: Class<*>? = e.javaClass
        while (c != null && c != type.java) { c = c.superclass; d++ }
        return if (c == null) 1000 else d       // matched through an interface
    }

    override suspend fun catch(exception: Throwable, ctx: ExecutionContext): HttpResponse? {
        val cause = exception
        val best = entries.flatMap { en -> en.types.mapNotNull { t -> distance(cause, t)?.let { d -> d to en } } }.minByOrNull { it.first }?.second ?: return null
        val m = best.bound.method
        val args = m.params.map { p ->
            val c = p.type.classifier as? KClass<*>
            when {
                c != null && c.java.isInstance(cause) -> cause
                c == ExecutionContext::class -> ctx
                c == HttpRequest::class -> ctx.request
                c == HttpContext::class -> ctx.http
                else -> throw KestException("@ExceptionHandler ${best.bound.owner.simpleName}.${m.name}: cannot supply parameter '${p.name}' (use the exception, HttpRequest or ExecutionContext)")
            }
        }.toTypedArray()
        val result = best.bound.invoke(*args)
        if (result is HttpResponse) return result
        val status = (m.annotations.firstOrNull { it is ResponseStatus } as? ResponseStatus)?.value ?: (cause as? HttpException)?.status ?: 500
        if (result == null || result == Unit) return HttpResponse(status)
        val codec = ctx.http.codec
        return HttpResponse(status, mapOf("content-type" to codec.contentType), if (result is String) codec.encode(result, null) else codec.encode(result, null))
    }
}
