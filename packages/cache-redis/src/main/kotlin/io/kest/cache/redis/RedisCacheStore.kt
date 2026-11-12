package io.kest.cache.redis

import io.kest.cache.CacheStore
import redis.clients.jedis.JedisPool
import redis.clients.jedis.JedisPoolConfig
import redis.clients.jedis.params.ScanParams
import redis.clients.jedis.params.SetParams
import java.time.Duration

/** Values live in Redis under `<prefix><key>` and expire there (`PX`), so every instance sees the same cache. Keys of other applications are never touched. */
class RedisCacheStore @JvmOverloads constructor(private val pool: JedisPool, private val prefix: String = "kest:cache:") : CacheStore {
    @JvmOverloads constructor(host: String, port: Int = 6379, prefix: String = "kest:cache:") :
        this(JedisPool(JedisPoolConfig().apply { maxTotal = 64; maxIdle = 16 }, host, port), prefix)

    private fun k(key: String) = (prefix + key).toByteArray()

    override fun get(key: String): ByteArray? = pool.resource.use { it.get(k(key)) }

    override fun set(key: String, value: ByteArray, ttl: Duration?) {
        pool.resource.use { if (ttl == null) it.set(k(key), value) else it.set(k(key), value, SetParams().px(ttl.toMillis().coerceAtLeast(1))) }
    }

    override fun delete(key: String) { pool.resource.use { it.del(k(key)) } }

    override fun clear() { pool.resource.use { r -> scan(r) { batch -> if (batch.isNotEmpty()) r.del(*batch.toTypedArray()) } } }

    override fun keys(): Collection<String> = pool.resource.use { r -> ArrayList<String>().also { out -> scan(r) { batch -> batch.forEach { out += it.removePrefix(prefix) } } } }

    private fun scan(r: redis.clients.jedis.Jedis, each: (List<String>) -> Unit) {
        var cursor = ScanParams.SCAN_POINTER_START
        val params = ScanParams().match("$prefix*").count(500)
        do { val res = r.scan(cursor, params); each(res.result); cursor = res.cursor } while (cursor != ScanParams.SCAN_POINTER_START)
    }

    fun close() = pool.close()
}
