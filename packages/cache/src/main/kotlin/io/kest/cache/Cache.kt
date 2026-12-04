package io.kest.cache

import io.kest.core.DynamicModule
import io.kest.core.Module
import io.kest.core.ProviderDef
import io.kest.http.*
import java.time.Duration
import kotlin.reflect.KType
import kotlin.reflect.typeOf

/** A byte store with expiry. Implement it for Redis, Memcached... The in-memory one is the default. */
@io.kest.core.Provided
interface CacheStore {
    fun get(key: String): ByteArray?
    fun set(key: String, value: ByteArray, ttl: Duration?)
    fun delete(key: String)
    fun clear()
    fun keys(): Collection<String>
}

/** Bounded in-memory store: least-recently-used entries are evicted past [maxEntries]; entries expire after their TTL. */
class InMemoryCacheStore @JvmOverloads constructor(private val maxEntries: Int = 1000) : CacheStore {
    private class Entry(val value: ByteArray, val expiresAt: Long)
    private val map = object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > maxEntries
    }

    @Synchronized override fun get(key: String): ByteArray? {
        val e = map[key] ?: return null
        if (e.expiresAt in 1..System.currentTimeMillis()) { map.remove(key); return null }
        return e.value
    }
    @Synchronized override fun set(key: String, value: ByteArray, ttl: Duration?) { map[key] = Entry(value, if (ttl == null) 0 else System.currentTimeMillis() + ttl.toMillis()) }
    @Synchronized override fun delete(key: String) { map.remove(key) }
    @Synchronized override fun clear() = map.clear()
    @Synchronized override fun keys(): Collection<String> = map.keys.toList()
}

/**
 * Two stores in layers, like a CPU cache: reads try [near] (fast, per instance) first and fall back to [far] (shared, slower), filling [near] on the way back;
 * writes and deletes go to both. A small in-process `near` in front of Redis or Memcached takes most of the traffic off the network.
 * Give [near] a short TTL ([nearTtl]) so an instance does not keep serving what another instance has already replaced.
 */
class LayeredCacheStore @JvmOverloads constructor(private val near: CacheStore, private val far: CacheStore, private val nearTtl: Duration? = Duration.ofSeconds(30)) : CacheStore {
    override fun get(key: String): ByteArray? = near.get(key) ?: far.get(key)?.also { near.set(key, it, nearTtl) }
    override fun set(key: String, value: ByteArray, ttl: Duration?) {
        far.set(key, value, ttl)
        near.set(key, value, if (ttl == null) nearTtl else if (nearTtl == null) ttl else minOf(ttl, nearTtl))
    }
    override fun delete(key: String) { far.delete(key); near.delete(key) }
    override fun clear() { far.clear(); near.clear() }
    override fun keys(): Collection<String> = far.keys()
}

/** A store on local disk: one file per key under [directory], surviving restarts. For a single instance with more data than memory; use Redis to share across instances. */
class FileCacheStore(private val directory: java.io.File) : CacheStore {
    init { directory.mkdirs() }
    private fun file(key: String) = java.io.File(directory, java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(key.toByteArray()))
    override fun get(key: String): ByteArray? {
        val f = file(key); if (!f.isFile) return null
        return try {
            val raw = f.readBytes(); val expires = java.nio.ByteBuffer.wrap(raw, 0, 8).long
            if (expires in 1..System.currentTimeMillis()) { f.delete(); null } else raw.copyOfRange(8, raw.size)
        } catch (e: java.io.IOException) { null }
    }
    override fun set(key: String, value: ByteArray, ttl: Duration?) {
        val expires = if (ttl == null) 0L else System.currentTimeMillis() + ttl.toMillis()
        val tmp = java.io.File.createTempFile("kest", ".tmp", directory)
        tmp.writeBytes(java.nio.ByteBuffer.allocate(8).putLong(expires).array() + value)
        java.nio.file.Files.move(tmp.toPath(), file(key).toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)   // readers never see half a file
    }
    override fun delete(key: String) { file(key).delete() }
    override fun clear() { directory.listFiles()?.forEach { it.delete() } }
    override fun keys(): Collection<String> = directory.listFiles()?.filter { !it.name.endsWith(".tmp") }?.mapNotNull { runCatching { String(java.util.Base64.getUrlDecoder().decode(it.name)) }.getOrNull() } ?: emptyList()
}

class CacheOptions {
    var ttl: Duration? = Duration.ofSeconds(5)
    var store: CacheStore = InMemoryCacheStore()
}

/** NestJS `CACHE_MANAGER`. Values are stored as JSON through the application's codec, so any [CacheStore] works. */
@io.kest.core.Provided
class CacheService(private val store: CacheStore, private val defaultTtl: Duration?, private val codec: () -> Codec) {
    fun <T : Any> get(key: String, type: KType): T? = store.get(key)?.let { @Suppress("UNCHECKED_CAST") (codec().decode(it, type) as T?) }
    inline fun <reified T : Any> get(key: String): T? = get(key, typeOf<T>())

    fun set(key: String, value: Any, ttl: Duration? = defaultTtl) = store.set(key, codec().encode(value, null), ttl)
    fun delete(key: String) = store.delete(key)
    fun clear() = store.clear()
    fun has(key: String) = store.get(key) != null

    /** [get] for callers that have a `java.lang.reflect.Type` rather than a `KType` (the method decorators). */
    @Suppress("UNCHECKED_CAST") fun getAs(key: String, type: java.lang.reflect.Type): Any? = store.get(key)?.let { codec().decode(it, type) }

    /** NestJS `cache.wrap`: return the cached value, or compute it once and keep it. */
    fun <T : Any> wrap(key: String, type: KType, ttl: Duration? = defaultTtl, compute: () -> T): T {
        get<T>(key, type)?.let { return it }
        return compute().also { set(key, it, ttl) }
    }
    /** [wrap] with the module's default lifetime (`CacheOptions.ttl`). */
    inline fun <reified T : Any> wrap(key: String, noinline compute: () -> T): T = wrap(key, typeOf<T>(), defaultTtlValue(), compute)
    /** [wrap] with its own lifetime. */
    inline fun <reified T : Any> wrap(key: String, ttl: Duration, noinline compute: () -> T): T = wrap(key, typeOf<T>(), ttl, compute)
    @PublishedApi internal fun defaultTtlValue(): Duration? = defaultTtl

    internal fun raw() = store
    internal fun ttl() = defaultTtl
}

/** `@CacheTtl(30)` sets the lifetime (seconds) of a cached response. */
@Metadata
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class CacheTtl(val seconds: Long)

/** `@CacheKey("all-users")` replaces the default key (method + URL). */
@Metadata
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class CacheKey(val value: String)

/** `@NoCache` exempts a handler when the interceptor is registered globally. */
@Metadata
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class NoCache

/**
 * NestJS `CacheInterceptor`: caches successful GET responses by URL. Use `@UseInterceptors(CacheInterceptor::class)` on a
 * handler or controller, or `useInterceptors(CacheInterceptor::class)` for every GET. A hit skips the handler entirely.
 */
@io.kest.core.Provided
class CacheInterceptor(private val cache: CacheService) : Interceptor {
    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? {
        if (ctx.request.method != HttpMethod.GET || ctx.annotation<NoCache>() != null) return next.handle()
        val key = ctx.annotation<CacheKey>()?.value ?: ("GET " + ctx.request.path + ctx.request.query.entries.sortedBy { it.key }.joinToString("&", "?") { (k, v) -> v.joinToString("&") { "$k=$it" } }.removeSuffix("?"))
        val store = cache.raw()
        store.get(key)?.let { hit ->
            val type = hit.copyOfRange(0, hit.indexOf('\n'.code.toByte()))
            return HttpResponse(200, mapOf("content-type" to String(type), "x-cache" to "HIT"), hit.copyOfRange(type.size + 1, hit.size))
        }
        val result = next.handle()
        if (result == null || result is HttpResponse || result is ResponseStream) return result
        val bytes = when (result) { is String -> result.toByteArray(); is ByteArray -> result; else -> ctx.http.codec.encode(result, null) }
        val type = when (result) { is String -> "text/plain; charset=utf-8"; is ByteArray -> "application/octet-stream"; else -> ctx.http.codec.contentType }
        val ttl = ctx.annotation<CacheTtl>()?.let { Duration.ofSeconds(it.seconds) } ?: cache.ttl()
        store.set(key, type.toByteArray() + '\n'.code.toByte() + bytes, ttl)
        return HttpResponse(200, mapOf("content-type" to type, "x-cache" to "MISS"), bytes)
    }
}

/** NestJS `CacheModule.register(...)`. Provides [CacheService] and [CacheInterceptor]. */
@Module(global = true)
class CacheModule {
    companion object {
        @JvmStatic fun forRoot(configure: CacheOptions.() -> Unit = {}): DynamicModule = register(configure)
        @JvmStatic fun forRoot(configure: java.util.function.Consumer<CacheOptions>): DynamicModule = forRoot { configure.accept(this) }
        @JvmStatic fun forRootAsync(configure: CacheOptions.(io.kest.core.Resolver) -> Unit): DynamicModule = registerAsync(configure)
        @JvmStatic fun register(configure: CacheOptions.() -> Unit = {}): DynamicModule {
            val o = CacheOptions().apply(configure)
            return DynamicModule(CacheModule::class, listOf(
                ProviderDef(type = CacheService::class, factory = { r -> CacheService(o.store, o.ttl) { r.get(Codec::class) } }),
                ProviderDef(type = CacheInterceptor::class, factory = { r -> CacheInterceptor(r.get(CacheService::class)) }),
                ProviderDef(type = CacheStore::class, factory = { o.store }),
                ProviderDef(type = CacheableAspect::class, factory = { r -> CacheableAspect(r.get(CacheService::class)) }),
            ))
        }
        @JvmStatic fun registerAsync(configure: CacheOptions.(io.kest.core.Resolver) -> Unit): DynamicModule =
            DynamicModule.async(CacheModule::class, listOf(CacheService::class, CacheInterceptor::class, CacheStore::class, CacheableAspect::class)) { r -> register { configure(r) } }
        @kotlin.jvm.JvmName("typedAsync")
        inline fun <reified A : Any> registerAsync(crossinline configure: CacheOptions.(A) -> Unit): DynamicModule = registerAsync { r -> configure(r.get(A::class)) }
        @JvmStatic fun register(configure: java.util.function.Consumer<CacheOptions>): DynamicModule = register { configure.accept(this) }
    }
}

// ---------------------------------------------------------------- method decorators

/**
 * Caches what the method returns, by its arguments: `@Cacheable("user:{0}", ttlSeconds = 60) open fun find(id: String): User?`.
 * `{0}`, `{1}`... in [key] are replaced by the arguments; empty means `Class.method:` plus all of them. A `null` result is not cached.
 * The class and method must be `open`, like every method decorator, and the result must be something the application's codec can store.
 * A call that hits skips the method entirely; several threads missing at the same moment may each compute the value once.
 */
@io.kest.core.MethodAspect(CacheableAspect::class)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class Cacheable(val key: String = "", val ttlSeconds: Long = -1)

/** Always runs the method and stores its result under [key], so the next `@Cacheable` read of that key sees it. */
@io.kest.core.MethodAspect(CacheableAspect::class)
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class CachePut(val key: String = "", val ttlSeconds: Long = -1)

/** Removes [key] after the method succeeds; `allEntries = true` clears the whole cache instead. */
@io.kest.core.MethodAspect(CacheableAspect::class)
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class CacheEvict(val key: String = "", val allEntries: Boolean = false)

class CacheableAspect(private val cache: CacheService) : io.kest.core.AspectWrapper {
    override fun around(annotation: Annotation, call: io.kest.core.MethodCall): Any? {
        fun keyOf(template: String) = if (template.isEmpty()) "${call.className}.${call.method}:" + call.args.joinToString(",") else call.args.foldIndexed(template) { i, k, a -> k.replace("{$i}", a.toString()) }
        fun ttl(sec: Long) = if (sec < 0) cache.ttl() else Duration.ofSeconds(sec)
        return when (annotation) {
            is Cacheable -> {
                val key = keyOf(annotation.key)
                val type = returnType(call)
                (if (type != null) cache.getAs(key, type) else null) ?: call.proceed().also { if (it != null && it != Unit) cache.set(key, it, ttl(annotation.ttlSeconds)) }
            }
            is CachePut -> call.proceed().also { if (it != null && it != Unit) cache.set(keyOf(annotation.key), it, ttl(annotation.ttlSeconds)) }
            is CacheEvict -> call.proceed().also { if (annotation.allEntries) cache.clear() else cache.delete(keyOf(annotation.key)) }
            else -> call.proceed()
        }
    }

    /** The method's declared return type, found by name and argument count on the object it was called on. */
    private fun returnType(call: io.kest.core.MethodCall): java.lang.reflect.Type? {
        val cls = call.target?.javaClass ?: return null
        return generateSequence<Class<*>>(cls) { it.superclass }.flatMap { it.declaredMethods.asSequence() }
            .firstOrNull { it.name == call.method && it.parameterCount == call.args.size && !it.isBridge && !it.isSynthetic && it.declaringClass != cls }?.genericReturnType
            ?: cls.methods.firstOrNull { it.name == call.method && it.parameterCount == call.args.size }?.genericReturnType
    }
}
