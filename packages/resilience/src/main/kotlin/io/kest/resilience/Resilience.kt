package io.kest.resilience

import io.kest.core.Threads

import io.kest.core.AspectWrapper
import io.kest.core.Logger
import io.kest.core.MethodAspect
import io.kest.core.MethodCall
import io.kest.core.Retry
import io.kest.core.RetryAspect
import io.kest.core.SuspendMethodCall
import java.time.Duration
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import kotlin.reflect.KClass

/**
 * Fault tolerance as method decorators (the Kest answer to the NestJS "Resilience" recipes). Put them on a method of an `open` provider or controller:
 * ```
 * @CircuitBreaker(failureThreshold = 5, openMillis = 30_000) @TimeLimit(2_000) @Fallback("cached")
 * open fun price(sku: String): Price = remote.price(sku)
 * open fun cached(sku: String): Price = lastKnown(sku)
 * ```
 * Several decorators nest in the order written, the first outermost.
 */
open class ResilienceException(message: String) : RuntimeException(message)
class CircuitOpenException(val name: String, val retryAfter: Duration) : ResilienceException("Circuit '$name' is open; retry in ${retryAfter.toMillis()} ms"), io.kest.core.NotRetryable
class BulkheadFullException(val name: String) : ResilienceException("Bulkhead '$name' is full")
class OperationTimeoutException(val name: String, val millis: Long) : ResilienceException("$name took longer than $millis ms")

// ------------------------------------------------------------------ circuit breaker

enum class CircuitState { CLOSED, OPEN, HALF_OPEN }

/**
 * Stops calling something that keeps failing. CLOSED counts failures in a row; at [failureThreshold] it OPENs and calls fail at once with [CircuitOpenException]
 * for [openMillis]; then HALF_OPEN lets [halfOpenCalls] trial calls through, and one success closes it while a failure opens it again.
 * Only [on] exceptions count (all by default); [ignore] exceptions (a 404, a validation error) never do. The state is per [name] (the method when empty).
 */
@MethodAspect(CircuitBreakerAspect::class)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class CircuitBreaker(
    val name: String = "", val failureThreshold: Int = 5, val openMillis: Long = 30_000, val halfOpenCalls: Int = 1,
    val on: Array<KClass<out Throwable>> = [], val ignore: Array<KClass<out Throwable>> = [],
)

class Breaker(val name: String, private val threshold: Int, private val openMillis: Long, private val trials: Int, private val clock: () -> Long = System::currentTimeMillis) {
    @Volatile var state = CircuitState.CLOSED; private set
    private var failures = 0; private var openedAt = 0L; private var inFlightTrials = 0
    var rejected = 0L; private set; var calls = 0L; private set; var failed = 0L; private set

    /** Throws [CircuitOpenException] unless a call may go ahead. */
    @Synchronized fun acquire() {
        calls++
        if (state == CircuitState.OPEN) {
            val left = openedAt + openMillis - clock()
            if (left > 0) { rejected++; throw CircuitOpenException(name, Duration.ofMillis(left)) }
            state = CircuitState.HALF_OPEN; inFlightTrials = 0
            Logger("Resilience").warn("Circuit '$name' is half-open")
        }
        if (state == CircuitState.HALF_OPEN) {
            if (inFlightTrials >= trials) { rejected++; throw CircuitOpenException(name, Duration.ofMillis(100)) }
            inFlightTrials++
        }
    }
    @Synchronized fun success() { if (state != CircuitState.CLOSED) Logger("Resilience").log("Circuit '$name' closed"); failures = 0; state = CircuitState.CLOSED }
    @Synchronized fun failure() {
        failed++
        if (state == CircuitState.HALF_OPEN || ++failures >= threshold) {
            if (state != CircuitState.OPEN) Logger("Resilience").warn("Circuit '$name' opened after $failures failure(s)")
            state = CircuitState.OPEN; openedAt = clock(); failures = 0
        }
    }
    /** A call that ended without counting for or against (an ignored exception): frees a trial slot. */
    @Synchronized fun neutral() { if (state == CircuitState.HALF_OPEN && inFlightTrials > 0) inFlightTrials-- }
}

/** Every breaker, bulkhead and limiter by name: read the state for health checks and metrics. */
object Resilience {
    internal val breakers = ConcurrentHashMap<String, Breaker>()
    internal val bulkheads = ConcurrentHashMap<String, Semaphore>()
    fun breaker(name: String): Breaker? = breakers[name]
    fun states(): Map<String, CircuitState> = breakers.mapValues { it.value.state }
    /** Forgets all state (for tests). */
    fun reset() { breakers.clear(); bulkheads.clear() }
}

private fun key(name: String, call: MethodCall) = name.ifEmpty { call.toString() }
private fun matches(e: Throwable, types: Array<out KClass<out Throwable>>) = types.any { it.java.isInstance(e) }

class CircuitBreakerAspect : AspectWrapper {
    override fun around(annotation: Annotation, call: MethodCall): Any? {
        val a = annotation as CircuitBreaker
        val b = Resilience.breakers.computeIfAbsent(key(a.name, call)) { Breaker(it, a.failureThreshold, a.openMillis, a.halfOpenCalls) }
        b.acquire()
        try {
            val r = call.proceed()
            if (r is CompletionStage<*>) {   // an async method: the outcome is the future's
                r.whenComplete { _, e -> if (e == null) b.success() else count(a, b, e.cause ?: e) }
            } else b.success()
            return r
        } catch (e: Throwable) { count(a, b, e); throw e }
    }
    private fun count(a: CircuitBreaker, b: Breaker, e: Throwable) {
        if (matches(e, a.ignore) || (a.on.isNotEmpty() && !matches(e, a.on))) b.neutral() else b.failure()
    }
}

// ------------------------------------------------------------------ bulkhead

/** At most [maxConcurrent] calls run at once; others wait up to [maxWaitMillis] (0 = do not wait) and then fail with [BulkheadFullException]. Keeps one slow dependency from using every thread. */
@MethodAspect(BulkheadAspect::class)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class Bulkhead(val name: String = "", val maxConcurrent: Int = 10, val maxWaitMillis: Long = 0)

class BulkheadAspect : AspectWrapper {
    override fun around(annotation: Annotation, call: MethodCall): Any? {
        val a = annotation as Bulkhead
        val k = key(a.name, call)
        val s = Resilience.bulkheads.computeIfAbsent(k) { Semaphore(a.maxConcurrent, true) }
        if (!s.tryAcquire(a.maxWaitMillis, TimeUnit.MILLISECONDS)) throw BulkheadFullException(k)
        try {
            val r = call.proceed()
            if (r is CompletionStage<*>) { r.whenComplete { _, _ -> s.release() }; return r }
            s.release(); return r
        } catch (e: Throwable) { s.release(); throw e }
    }
}

// ------------------------------------------------------------------ time limit

/** Fails with [OperationTimeoutException] if the method takes longer than [millis]. The method keeps running on its own (virtual) thread and is interrupted. */
@MethodAspect(TimeLimitAspect::class)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class TimeLimit(val millis: Long)

class TimeLimitAspect : AspectWrapper {
    override fun around(annotation: Annotation, call: MethodCall): Any? {
        val ms = (annotation as TimeLimit).millis
        val f = EXEC.submit(Callable { call.proceed() })
        return try {
            val r = f.get(ms, TimeUnit.MILLISECONDS)
            if (r is CompletableFuture<*>) (r as CompletableFuture<Any?>).orTimeout(ms, TimeUnit.MILLISECONDS).handle<CompletableFuture<Any?>> { v, e -> if (e == null) CompletableFuture.completedFuture(v) else CompletableFuture.failedFuture(if (e is TimeoutException) OperationTimeoutException(call.toString(), ms) else e) }.thenCompose { it } else r
        } catch (e: TimeoutException) { f.cancel(true); throw OperationTimeoutException(call.toString(), ms) }
        catch (e: ExecutionException) { throw e.cause ?: e }
    }
    private companion object { val EXEC: ExecutorService = Threads.executor() }
}

// ------------------------------------------------------------------ fallback

/** When the method throws (an [on] exception, all by default), call the method named [method] on the same object with the same arguments, plus the exception as an optional last argument. */
@MethodAspect(FallbackAspect::class)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class Fallback(val method: String, val on: Array<KClass<out Throwable>> = [])

class FallbackAspect : AspectWrapper {
    override fun around(annotation: Annotation, call: MethodCall): Any? {
        val a = annotation as Fallback
        try { return call.proceed() } catch (e: Throwable) {
            if (a.on.isNotEmpty() && !matches(e, a.on)) throw e
            val target = call.target ?: throw e
            val withEx = target.javaClass.methods.firstOrNull { it.name == a.method && it.parameterCount == call.args.size + 1 && it.parameterTypes.last().isInstance(e) }
            val plain = target.javaClass.methods.firstOrNull { it.name == a.method && it.parameterCount == call.args.size }
            val m = withEx ?: plain ?: throw IllegalStateException("@Fallback(\"${a.method}\") on $call: no such method with ${call.args.size} or ${call.args.size + 1} parameters")
            Logger("Resilience").warn("$call failed (${e.javaClass.simpleName}: ${e.message}); using ${a.method}")
            try { return m.invoke(target, *(if (m === withEx) call.args + e else call.args)) } catch (ite: java.lang.reflect.InvocationTargetException) { throw ite.targetException }
        }
    }
}

// ------------------------------------------------------------------ retry with jitter

/**
 * The former retry-with-jitter annotation. [io.kest.core.Retry] now has every option this one had, so use that.
 * It keeps working and behaves the same way, and circuit-open failures are still not retried.
 */
@Deprecated("Use io.kest.core.Retry, which has every option of RetryWith", ReplaceWith("Retry", "io.kest.core.Retry"))
@MethodAspect(RetryWithAspect::class)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class RetryWith(
    val attempts: Int = 3, val delayMillis: Long = 100, val multiplier: Double = 2.0, val maxDelayMillis: Long = 10_000, val jitter: Double = 0.2,
    val on: Array<KClass<out Throwable>> = [], val stopOn: Array<KClass<out Throwable>> = [],
)

class RetryWithAspect : AspectWrapper {
    override fun around(annotation: Annotation, call: MethodCall): Any? = RetryAspect().around(annotation.toRetry(), call)
    override suspend fun aroundSuspend(annotation: Annotation, call: SuspendMethodCall): Any? = RetryAspect().aroundSuspend(annotation.toRetry(), call)

    @Suppress("DEPRECATION")
    private fun Annotation.toRetry(): Retry = (this as RetryWith).let {
        Retry(attempts = it.attempts, delayMillis = it.delayMillis, multiplier = it.multiplier, maxDelayMillis = it.maxDelayMillis, jitter = it.jitter, on = it.on, stopOn = it.stopOn)
    }
}
