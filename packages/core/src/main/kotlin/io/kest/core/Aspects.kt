package io.kest.core

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.reflect.KClass

/**
 * Method decorators: the NestJS way of writing `@Cacheable()`, `@Retry()`, `@Traced()` yourself. Mark your annotation with [MethodAspect] and name the class that
 * wraps the call; put the annotation on a method (or a class, for all its public methods) of an `@Injectable` or `@Controller` class.
 * ```
 * @MethodAspect(AuditAspect::class) @Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
 * annotation class Audited(val action: String)
 *
 * class AuditAspect(private val log: AuditLog) : AspectWrapper {            // a provider, or any class with a no-argument constructor
 *     override fun around(annotation: Annotation, call: MethodCall): Any? {
 *         val a = annotation as Audited
 *         try { return call.proceed() } finally { log.record(a.action, call.method, call.args.toList()) }
 *     }
 * }
 * ```
 * Like `@Transactional`, this is done by a subclass the processor generates (`<Class>_Tx`), not by proxies: the class and the methods must be `open`.
 * Several aspects on one method nest in the order they are written, the first outermost; `@Transactional` is always innermost.
 */
@Target(AnnotationTarget.ANNOTATION_CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class MethodAspect(val wrapper: KClass<out AspectWrapper>)

fun interface AspectWrapper {
    /** Runs around the method. Call [MethodCall.proceed] (any number of times, or never) and return the result, or something else. */
    fun around(annotation: Annotation, call: MethodCall): Any?
}

/** One call of a decorated method. */
class MethodCall(val target: Any?, val className: String, val method: String, val args: Array<Any?>, private val body: () -> Any?) {
    fun proceed(): Any? = body()
    override fun toString() = "$className.$method"
}

// ---------------------------------------------------------------- built-in aspects

/**
 * Runs the method on its own thread (a virtual thread by default) and returns at once, like Spring's `@Async`.
 * The method may return `CompletableFuture<T>` (the caller gets a future that finishes with the method's), or `Unit`/`void` (fire and forget; a failure is logged).
 * Only calls from OTHER beans go through it; a method calling its own `@Async` method runs it inline.
 */
@MethodAspect(AsyncAspect::class)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class Async

class AsyncAspect : AspectWrapper {
    override fun around(annotation: Annotation, call: MethodCall): Any? {
        val future = CompletableFuture<Any?>()
        executor.execute {
            try {
                val r = call.proceed()
                if (r is CompletionStage<*>) r.whenComplete { v, e -> if (e != null) future.completeExceptionally(e) else future.complete(v) } else future.complete(r)
            } catch (e: Throwable) { future.completeExceptionally(e) }
        }
        // fire and forget: report a failure, because nobody is holding the future
        future.whenComplete { _, e -> if (e != null && !returnsFuture(call)) Logger("Async").error("@Async ${call} failed: $e", e) }
        return if (returnsFuture(call)) future else Unit
    }

    private fun returnsFuture(call: MethodCall) = call.target?.javaClass?.methods?.firstOrNull { it.name == call.method && it.parameterCount == call.args.size }?.returnType.let { it != null && CompletionStage::class.java.isAssignableFrom(it) }

    companion object {
        /** The executor for @Async methods: one virtual thread per call. Replace it to bound the concurrency (`AsyncAspect.executor = Executors.newFixedThreadPool(8)`). */
        @JvmStatic @Volatile var executor: Executor = Executors.newVirtualThreadPerTaskExecutor()
    }
}

/** Calls the method again when it throws, up to [attempts] times in all, waiting [delayMillis] (doubling each time when [backoff]) between tries. Only for the exceptions in [on] (all by default). */
@MethodAspect(RetryAspect::class)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class Retry(val attempts: Int = 3, val delayMillis: Long = 100, val backoff: Boolean = true, val on: Array<KClass<out Throwable>> = [])

class RetryAspect : AspectWrapper {
    override fun around(annotation: Annotation, call: MethodCall): Any? {
        val r = annotation as Retry
        var wait = r.delayMillis
        var attempt = 1
        while (true) {
            try { return call.proceed() } catch (e: Throwable) {
                val retryable = r.on.isEmpty() || r.on.any { it.java.isInstance(e) }
                if (!retryable || attempt >= r.attempts) throw e
                attempt++
                Thread.sleep(wait); if (r.backoff) wait *= 2
            }
        }
    }
}
