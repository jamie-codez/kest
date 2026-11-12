package io.kest.cache.memcached

import io.kest.cache.CacheStore
import net.spy.memcached.AddrUtil
import net.spy.memcached.MemcachedClient
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * Memcached. Every key is stored as `<prefix><version>:<key>`; [clear] bumps the version instead of flushing the server, so it is instant and touches only this cache,
 * even when other applications share the Memcached. (The old entries are never read again and expire on their own.)
 * Memcached cannot list its keys, so [keys] throws; keep your own index if you need one. Keys are limited to 250 bytes and no spaces: longer or odd keys are hashed.
 */
class MemcachedCacheStore @JvmOverloads constructor(servers: String = "localhost:11211", private val prefix: String = "kest:", private val timeoutMs: Long = 1000) : CacheStore, AutoCloseable {
    private val client = MemcachedClient(AddrUtil.getAddresses(servers))
    private val versionKey = "${prefix}version"

    private fun version(): String = (client.get(versionKey) as? String) ?: run {
        client.add(versionKey, 0, "1").get(timeoutMs, TimeUnit.MILLISECONDS)           // add: only one instance creates it
        client.get(versionKey) as String
    }
    private fun k(key: String): String {
        val full = "$prefix${version()}:$key"
        return if (full.length <= 200 && full.none { it.isWhitespace() || it.code < 33 }) full else prefix + version() + ":h:" + java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    override fun get(key: String): ByteArray? = client.get(k(key)) as? ByteArray
    override fun set(key: String, value: ByteArray, ttl: Duration?) {
        // Memcached takes seconds; a TTL over 30 days would be read as a timestamp, so cap it there
        val seconds = if (ttl == null) 0 else ttl.seconds.coerceIn(1, 30L * 24 * 3600).toInt()
        client.set(k(key), seconds, value).get(timeoutMs, TimeUnit.MILLISECONDS)
    }
    override fun delete(key: String) { client.delete(k(key)).get(timeoutMs, TimeUnit.MILLISECONDS) }
    override fun clear() { version(); client.incr(versionKey, 1) }
    override fun keys(): Collection<String> = throw UnsupportedOperationException("Memcached cannot list keys")
    override fun close() { client.shutdown() }
}
