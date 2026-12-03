package io.kest.cache.caffeine

import com.github.benmanes.caffeine.cache.Caffeine
import com.github.benmanes.caffeine.cache.Expiry
import io.kest.cache.CacheStore
import java.time.Duration

/**
 * Caffeine: lock-free reads on many threads, a size bound with a smarter eviction policy than LRU (Window TinyLFU), and a TTL per entry.
 * Per instance only; put it in front of a shared store with `LayeredCacheStore(CaffeineCacheStore(), RedisCacheStore(...))`.
 */
class CaffeineCacheStore @JvmOverloads constructor(maxEntries: Long = 10_000) : CacheStore {
    private class Entry(val value: ByteArray, val ttlNanos: Long)
    private val cache = Caffeine.newBuilder().maximumSize(maxEntries).expireAfter(object : Expiry<String, Entry> {
        override fun expireAfterCreate(key: String, value: Entry, currentTime: Long) = value.ttlNanos
        override fun expireAfterUpdate(key: String, value: Entry, currentTime: Long, currentDuration: Long) = value.ttlNanos
        override fun expireAfterRead(key: String, value: Entry, currentTime: Long, currentDuration: Long) = currentDuration
    }).build<String, Entry>()

    override fun get(key: String): ByteArray? = cache.getIfPresent(key)?.value
    override fun set(key: String, value: ByteArray, ttl: Duration?) { cache.put(key, Entry(value, ttl?.toNanos()?.coerceAtLeast(1) ?: Long.MAX_VALUE)) }
    override fun delete(key: String) { cache.invalidate(key) }
    override fun clear() = cache.invalidateAll()
    override fun keys(): Collection<String> = cache.asMap().keys.toList()
    /** Number of entries, after Caffeine has applied the size bound and expiry (it does both in the background, so this runs that maintenance first). */
    val size: Long get() { cache.cleanUp(); return cache.estimatedSize() }
}
