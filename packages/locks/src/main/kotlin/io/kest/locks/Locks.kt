package io.kest.locks

import io.kest.core.*
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class LockNotAcquiredException(val key: String) : RuntimeException("Could not acquire lock '$key'")

/** A held lock. Close it (or use [LockService.withLock]) to release; [renew] extends the lease of a long job. */
interface Lock : AutoCloseable {
    val key: String
    /** Extends the lease by [ttl]. False when the lock was lost (it expired and someone else may hold it). */
    fun renew(ttl: Duration): Boolean
    override fun close()
}

/** Where locks live. Each holder has a unique token, so only the holder can release or renew. */
interface LockStore {
    /** Takes the lock for [ttl], or returns null when held by someone else. */
    fun tryAcquire(key: String, ttl: Duration): Lock?
}

class InMemoryLockStore : LockStore {
    private class Held(val token: String, var expires: Long)
    private val held = ConcurrentHashMap<String, Held>()
    override fun tryAcquire(key: String, ttl: Duration): Lock? {
        val token = UUID.randomUUID().toString(); var got = false
        held.compute(key) { _, h -> if (h != null && h.expires > System.currentTimeMillis()) h else { got = true; Held(token, System.currentTimeMillis() + ttl.toMillis()) } }
        if (!got) return null
        return object : Lock {
            override val key = key
            override fun renew(ttl: Duration): Boolean { var ok = false; held.computeIfPresent(key) { _, h -> if (h.token == token && h.expires > System.currentTimeMillis()) { ok = true; h.expires = System.currentTimeMillis() + ttl.toMillis() }; h }; return ok }
            override fun close() { held.computeIfPresent(key) { _, h -> if (h.token == token) null else h } }
        }
    }
}

/** Mutual exclusion between threads, and (with `locks-redis`) between processes and machines: only one holder at a time per key. */
@Provided
class LockService(val store: LockStore = InMemoryLockStore()) {
    /** Takes the lock if free; null otherwise. */
    fun tryLock(key: String, ttl: Duration = Duration.ofSeconds(30)): Lock? = store.tryAcquire(key, ttl)

    /** Waits up to [wait] (polling every [pollMillis]) for the lock; throws [LockNotAcquiredException] if it never frees up. */
    fun lock(key: String, ttl: Duration = Duration.ofSeconds(30), wait: Duration = Duration.ofSeconds(10), pollMillis: Long = 25): Lock {
        val end = System.nanoTime() + wait.toNanos()
        while (true) {
            tryLock(key, ttl)?.let { return it }
            if (System.nanoTime() >= end) throw LockNotAcquiredException(key)
            Thread.sleep(pollMillis)
        }
    }

    /** Runs [block] holding the lock, releasing it after. */
    fun <T> withLock(key: String, ttl: Duration = Duration.ofSeconds(30), wait: Duration = Duration.ofSeconds(10), block: () -> T): T = lock(key, ttl, wait).use { block() }

    /** Runs [block] only if the lock is free right now; returns null (and does not run it) otherwise. The shape of "run this job on one instance only". */
    fun <T : Any> ifFree(key: String, ttl: Duration = Duration.ofSeconds(30), block: () -> T): T? = tryLock(key, ttl)?.use { block() }
}

@Module(global = true, providers = [LockedAspect::class])
class LocksModule {
    companion object {
        @JvmStatic fun register(store: LockStore = InMemoryLockStore()): DynamicModule = forRoot(store)
        @JvmStatic fun forRootAsync(configure: (io.kest.core.Resolver) -> LockStore): DynamicModule =
            DynamicModule.async(LocksModule::class, listOf(LockService::class)) { r -> forRoot(configure(r)) }
        @JvmStatic fun registerAsync(configure: (io.kest.core.Resolver) -> LockStore): DynamicModule = forRootAsync(configure)
        /** `LocksModule.forRoot(RedisLockStore(...))`. Without a store, locks work inside this process only. */
        @JvmStatic @JvmOverloads fun forRoot(store: LockStore = InMemoryLockStore()): DynamicModule =
            DynamicModule(LocksModule::class, listOf(ProviderDef(type = LockService::class, factory = { LockService(store) })))
    }
}

/**
 * Runs the method holding the lock named [key], where `{0}`, `{1}`... are replaced by the method's arguments: `@Locked("invoice:{0}") open fun pay(id: String)`.
 * Callers wait up to [waitMillis]; with [skipIfLocked] they return `null`/`Unit` at once instead (for scheduled jobs that should run on one instance).
 */
@MethodAspect(LockedAspect::class)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class Locked(val key: String, val ttlMillis: Long = 30_000, val waitMillis: Long = 10_000, val skipIfLocked: Boolean = false)

@Injectable
class LockedAspect(private val service: LockService) : AspectWrapper {
    override fun around(annotation: Annotation, call: MethodCall): Any? {
        val a = annotation as Locked
        var key = a.key; call.args.forEachIndexed { i, v -> key = key.replace("{$i}", v.toString()) }
        if (key == "") key = call.toString()
        val lock = if (a.skipIfLocked) service.tryLock(key, Duration.ofMillis(a.ttlMillis)) ?: return null
                   else service.lock(key, Duration.ofMillis(a.ttlMillis), Duration.ofMillis(a.waitMillis))
        return lock.use { call.proceed() }
    }
}
