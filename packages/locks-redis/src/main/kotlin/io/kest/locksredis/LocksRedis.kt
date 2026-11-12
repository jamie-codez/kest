package io.kest.locksredis

import io.kest.locks.Lock
import io.kest.locks.LockStore
import redis.clients.jedis.JedisPool
import redis.clients.jedis.params.SetParams
import java.time.Duration
import java.util.UUID

/**
 * Locks in Redis, shared by every instance: `SET key token NX PX ttl` to take, and a token-checked Lua script to release or renew, so a holder whose lease ran out
 * can never release the lock of whoever took it next. (One Redis node: if it fails over, a lock can be granted twice; use [Lock.renew] and short leases for jobs that must not overlap.)
 */
class RedisLockStore(private val pool: JedisPool, private val prefix: String = "kest:lock:") : LockStore {
    constructor(host: String = "localhost", port: Int = 6379, prefix: String = "kest:lock:") : this(JedisPool(host, port), prefix)

    override fun tryAcquire(key: String, ttl: Duration): Lock? {
        val token = UUID.randomUUID().toString(); val k = prefix + key
        val ok = pool.resource.use { it.set(k, token, SetParams().nx().px(ttl.toMillis())) } == "OK"
        if (!ok) return null
        return object : Lock {
            override val key = key
            override fun renew(ttl: Duration): Boolean = pool.resource.use { (it.eval(RENEW, listOf(k), listOf(token, ttl.toMillis().toString())) as Long) == 1L }
            override fun close() { pool.resource.use { it.eval(RELEASE, listOf(k), listOf(token)) } }
        }
    }
    private companion object {
        const val RELEASE = "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end"
        const val RENEW = "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('pexpire', KEYS[1], ARGV[2]) else return 0 end"
    }
}
