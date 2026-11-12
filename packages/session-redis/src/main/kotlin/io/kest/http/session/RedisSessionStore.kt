package io.kest.http.session

import io.kest.core.Json
import io.kest.http.SessionStore
import redis.clients.jedis.JedisPool
import redis.clients.jedis.JedisPoolConfig
import redis.clients.jedis.params.SetParams
import java.time.Duration

/**
 * Sessions as JSON in Redis. Values must be JSON-compatible (String, numbers, Boolean, null, List, Map): anything else is rejected when saved,
 * instead of being silently turned into text. Numbers come back as Long or Double.
 */
class RedisSessionStore @JvmOverloads constructor(private val pool: JedisPool, private val prefix: String = "kest:session:") : SessionStore {
    @JvmOverloads constructor(host: String, port: Int = 6379, prefix: String = "kest:session:") :
        this(JedisPool(JedisPoolConfig().apply { maxTotal = 64; maxIdle = 16 }, host, port), prefix)

    override fun load(id: String): Map<String, Any?>? = pool.resource.use { it.get(prefix + id) }?.let { Json.parseObject(it) }

    override fun save(id: String, data: Map<String, Any?>, ttl: Duration) {
        data.forEach { (k, v) -> requireJson(v, k) }
        pool.resource.use { it.set(prefix + id, Json.stringify(data), SetParams().px(ttl.toMillis().coerceAtLeast(1))) }
    }

    override fun delete(id: String) { pool.resource.use { it.del(prefix + id) } }

    private fun requireJson(v: Any?, where: String) {
        when (v) {
            null, is String, is Boolean, is Number -> {}
            is Map<*, *> -> v.forEach { (k, x) -> requireJson(x, "$where.$k") }
            is Iterable<*> -> v.forEachIndexed { i, x -> requireJson(x, "$where[$i]") }
            else -> throw IllegalArgumentException("Session value '$where' is a ${v::class.qualifiedName}; the Redis session store keeps JSON-compatible values only (String, Number, Boolean, List, Map)")
        }
    }

    fun close() = pool.close()
}
