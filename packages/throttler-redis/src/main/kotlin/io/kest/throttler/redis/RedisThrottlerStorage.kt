package io.kest.throttler.redis

import io.kest.throttler.ThrottleRecord
import io.kest.throttler.ThrottlerStorage
import redis.clients.jedis.JedisPool
import redis.clients.jedis.JedisPoolConfig
import java.time.Duration

/**
 * Fixed-window counters in Redis. Counting and setting the window's expiry happen in ONE Lua script, so concurrent instances cannot lose a hit
 * or leave a counter without an expiry (which would block a caller forever).
 */
class RedisThrottlerStorage @JvmOverloads constructor(private val pool: JedisPool, private val prefix: String = "kest:throttle:") : ThrottlerStorage {
    @JvmOverloads constructor(host: String, port: Int = 6379, prefix: String = "kest:throttle:") :
        this(JedisPool(JedisPoolConfig().apply { maxTotal = 64; maxIdle = 16 }, host, port), prefix)

    private val script = """
        local hits = redis.call('INCR', KEYS[1])
        if hits == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end
        local ttl = redis.call('PTTL', KEYS[1])
        if ttl < 0 then redis.call('PEXPIRE', KEYS[1], ARGV[1]); ttl = tonumber(ARGV[1]) end
        return {hits, ttl}
    """.trimIndent()

    override fun increment(key: String, ttl: Duration): ThrottleRecord {
        @Suppress("UNCHECKED_CAST")
        val r = pool.resource.use { it.eval(script, listOf(prefix + key), listOf(ttl.toMillis().toString())) } as List<Long>
        return ThrottleRecord(r[0].toInt(), r[1])
    }

    fun close() = pool.close()
}
