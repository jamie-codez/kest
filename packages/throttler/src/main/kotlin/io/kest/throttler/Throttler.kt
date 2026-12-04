package io.kest.throttler

import io.kest.core.DynamicModule
import io.kest.core.Module
import io.kest.core.ProviderDef
import io.kest.http.*
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/** Hits recorded for one key in the current window. */
class ThrottleRecord(val totalHits: Int, val msToExpire: Long)

/** Where hit counts live. The default is per-process memory; use a shared store (Redis) when running several instances. */
@io.kest.core.Provided
interface ThrottlerStorage {
    /** Counts one more hit for [key] in a window of [ttl] (the window starts at the first hit) and returns the totals. */
    fun increment(key: String, ttl: Duration): ThrottleRecord
}

class InMemoryThrottlerStorage : ThrottlerStorage {
    private class Window(val expiresAt: Long, var hits: Int)
    private val windows = ConcurrentHashMap<String, Window>()
    @Volatile private var lastSweep = 0L

    override fun increment(key: String, ttl: Duration): ThrottleRecord {
        val now = System.currentTimeMillis()
        sweep(now)
        val w = windows.compute(key) { _, old -> if (old == null || old.expiresAt <= now) Window(now + ttl.toMillis(), 1) else old.also { it.hits++ } }!!
        return ThrottleRecord(w.hits, maxOf(0, w.expiresAt - now))
    }

    private fun sweep(now: Long) {
        if (now - lastSweep < 60_000) return
        lastSweep = now
        windows.entries.removeIf { it.value.expiresAt <= now }
    }
}

class ThrottlerOptions {
    /** Requests allowed per [ttl]. */
    var limit: Int = 10
    var ttl: Duration = Duration.ofSeconds(60)
    var storage: ThrottlerStorage = InMemoryThrottlerStorage()
    /** Who is being limited: the user id if authenticated, else the client address. Change it to limit per API key, tenant... */
    var tracker: (ExecutionContext) -> String = { ctx -> ctx.principal?.id?.let { "user:$it" } ?: ("ip:" + (ctx.http.ip ?: "unknown")) }
    /** Requests with these user agents are not limited (health probes). */
    var ignoreUserAgents: List<Regex> = emptyList()
}

/** `@Throttle(limit = 3, ttlSeconds = 10)`: overrides the defaults for a handler or controller. */
@Metadata
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Throttle(val limit: Int = 0, val ttlSeconds: Long = 0)

/** `@SkipThrottle` exempts a handler or controller. */
@Metadata
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class SkipThrottle

/** NestJS `ThrottlerGuard`. Adds `X-RateLimit-*` headers and answers 429 with `Retry-After` when the limit is passed. */
@io.kest.core.Provided
class ThrottlerGuard(private val o: ThrottlerOptions) : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        if (ctx.annotation<SkipThrottle>() != null) return true
        val ua = ctx.request.header("user-agent")
        if (ua != null && o.ignoreUserAgents.any { it.containsMatchIn(ua) }) return true
        val t = ctx.annotation<Throttle>()
        val limit = t?.limit?.takeIf { it > 0 } ?: o.limit
        val ttl = t?.ttlSeconds?.takeIf { it > 0 }?.let { Duration.ofSeconds(it) } ?: o.ttl
        val rec = o.storage.increment("${o.tracker(ctx)}|${ctx.controller.qualifiedName}.${ctx.handler}", ttl)
        val retry = (rec.msToExpire + 999) / 1000
        ctx.http.setHeader("x-ratelimit-limit", limit.toString())
        ctx.http.setHeader("x-ratelimit-remaining", maxOf(0, limit - rec.totalHits).toString())
        ctx.http.setHeader("x-ratelimit-reset", retry.toString())
        if (rec.totalHits > limit) {
            ctx.http.setHeader("retry-after", retry.toString())
            throw TooManyRequestsException("Too many requests, try again in ${retry}s")
        }
        return true
    }
}

/** NestJS `ThrottlerModule.forRoot(...)`. Provides [ThrottlerGuard]; enable it with `useGuards(ThrottlerGuard::class)`. */
@Module(global = true)
class ThrottlerModule {
    companion object {
        @JvmStatic fun register(configure: ThrottlerOptions.() -> Unit): DynamicModule = forRoot(configure)
        @JvmStatic fun register(configure: java.util.function.Consumer<ThrottlerOptions>): DynamicModule = forRoot(configure)
        @JvmStatic fun registerAsync(configure: ThrottlerOptions.(io.kest.core.Resolver) -> Unit): DynamicModule = forRootAsync(configure)
        @JvmStatic fun forRoot(configure: ThrottlerOptions.() -> Unit = {}): DynamicModule {
            val o = ThrottlerOptions().apply(configure)
            val guard = ThrottlerGuard(o)
            return DynamicModule(ThrottlerModule::class, listOf(
                ProviderDef(type = ThrottlerGuard::class, factory = { guard }),
                ProviderDef(type = ThrottlerStorage::class, factory = { o.storage }),
            ))
        }
        @JvmStatic fun forRootAsync(configure: ThrottlerOptions.(io.kest.core.Resolver) -> Unit): DynamicModule =
            DynamicModule.async(ThrottlerModule::class, listOf(ThrottlerGuard::class, ThrottlerStorage::class)) { r -> forRoot { configure(r) } }
        @kotlin.jvm.JvmName("typedAsync")
        inline fun <reified A : Any> forRootAsync(crossinline configure: ThrottlerOptions.(A) -> Unit): DynamicModule = forRootAsync { r -> configure(r.get(A::class)) }
        @JvmStatic fun forRoot(configure: java.util.function.Consumer<ThrottlerOptions>): DynamicModule = forRoot { configure.accept(this) }
    }
}
