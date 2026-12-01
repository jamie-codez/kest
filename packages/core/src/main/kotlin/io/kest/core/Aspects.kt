package io.kest.core

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ThreadLocalRandom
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

    /**
     * Runs around a `suspend` method. Override it to suspend between tries (`delay`, `await`); the default runs [around] and
     * lets the suspend body run to completion inside it, so an aspect written with blocking code works on suspend methods too.
     */
    suspend fun aroundSuspend(annotation: Annotation, call: SuspendMethodCall): Any? =
        around(annotation, MethodCall(call.target, call.className, call.method, call.args) { runSuspend { call.proceed() } })
}

/** One call of a decorated method. */
class MethodCall(val target: Any?, val className: String, val method: String, val args: Array<Any?>, private val body: () -> Any?) {
    fun proceed(): Any? = body()
    override fun toString() = "$className.$method"
}

/** One call of a decorated `suspend` method. */
class SuspendMethodCall(val target: Any?, val className: String, val method: String, val args: Array<Any?>, private val body: suspend () -> Any?) {
    suspend fun proceed(): Any? = body()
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

/**
 * Calls the method again when it fails, for calls to things outside the process: a payment API, a search service, a database that restarts.
 *
 * * [attempts] counts every try, the first included. Waits between tries start at [delayMillis] and grow by [multiplier] each time, never beyond [maxDelayMillis].
 * * [jitter] spreads each wait at random by up to that fraction either way, so clients that failed together do not retry together.
 * * [on] limits retries to those exception types (every exception when empty); [stopOn] never retries those.
 * * [statuses] retries only failures carrying one of these HTTP status codes (`HttpStatusException` and anything implementing [HasStatusCode]).
 * * Exceptions implementing [NotRetryable] (such as an open circuit breaker) are never retried.
 *
 * On a `suspend` method the waits are `delay`s, so other coroutines keep running meanwhile. Retry only what is safe to repeat: a
 * payment that succeeded and then timed out will be charged again unless the call is idempotent.
 * ```
 * @Injectable open class Payments(private val http: HttpClientService) {
 *     @Retry(attempts = 5, delayMillis = 2_000, multiplier = 2.0, maxDelayMillis = 30_000, statuses = [429, 503])
 *     open fun charge(order: Order): Receipt = ...
 * }
 * ```
 */
@MethodAspect(RetryAspect::class)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class Retry(
    val attempts: Int = 3,
    val delayMillis: Long = 100,
    val multiplier: Double = 2.0,
    val maxDelayMillis: Long = 10_000,
    val jitter: Double = 0.2,
    val on: Array<KClass<out Throwable>> = [],
    val stopOn: Array<KClass<out Throwable>> = [],
    val statuses: IntArray = [],
)

/** The decision and the waits of one [Retry] annotation, shared by the blocking and the suspend path. */
internal class RetryPolicy(private val r: Retry) {
    val attempts: Int = r.attempts.coerceAtLeast(1)

    fun retryable(e: Throwable): Boolean {
        if (e is NotRetryable || r.stopOn.any { it.java.isInstance(e) }) return false
        if (r.on.isNotEmpty() && r.on.none { it.java.isInstance(e) }) return false
        if (r.statuses.isNotEmpty()) {
            val status = generateSequence(e) { it.cause }.take(8).filterIsInstance<HasStatusCode>().firstOrNull()?.statusCode ?: return false
            return status in r.statuses
        }
        return true
    }

    /** The wait before retry number [retry] (1 for the first retry). */
    fun delayFor(retry: Int): Long {
        val base = minOf(r.delayMillis * Math.pow(r.multiplier, (retry - 1).toDouble()), r.maxDelayMillis.toDouble())
        val spread = base * r.jitter * (ThreadLocalRandom.current().nextDouble() * 2 - 1)
        return (base + spread).toLong().coerceAtLeast(0)
    }

    fun log(call: Any, retry: Int, e: Throwable, wait: Long) =
        Logger("Retry").warn("$call failed (try ${retry} of $attempts): ${e.message ?: e::class.simpleName}; trying again in $wait ms")
}

class RetryAspect : AspectWrapper {
    override fun around(annotation: Annotation, call: MethodCall): Any? {
        val policy = RetryPolicy(annotation as Retry)
        var retry = 0
        while (true) {
            try { return call.proceed() } catch (e: Throwable) {
                if (retry + 1 >= policy.attempts || !policy.retryable(e)) throw e
                val wait = policy.delayFor(++retry)
                policy.log(call, retry, e, wait)
                Thread.sleep(wait)
            }
        }
    }

    override suspend fun aroundSuspend(annotation: Annotation, call: SuspendMethodCall): Any? {
        val policy = RetryPolicy(annotation as Retry)
        var retry = 0
        while (true) {
            try { return call.proceed() } catch (e: Throwable) {
                if (retry + 1 >= policy.attempts || !policy.retryable(e)) throw e
                val wait = policy.delayFor(++retry)
                policy.log(call, retry, e, wait)
                kotlinx.coroutines.delay(wait)
            }
        }
    }
}
