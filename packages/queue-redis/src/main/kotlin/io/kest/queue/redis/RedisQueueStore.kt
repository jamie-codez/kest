package io.kest.queue.redis

import io.kest.queue.JobCounts
import io.kest.queue.JobRecord
import io.kest.queue.QueueStore
import redis.clients.jedis.JedisPool

/**
 * Jobs in Redis: a sorted set per queue for waiting jobs (higher priority first, then first in first out), a sorted set for delayed ones (scored by due time), counters for the rest.
 * Repeatable-job claims, the rate limiter and removals live in Redis too, so every instance sees the same schedule and limit.
 * Priorities from -100 to 100 are ordered; values outside that are treated as the nearest end.
 */
class RedisQueueStore @JvmOverloads constructor(host: String = "localhost", port: Int = 6379, private val prefix: String = "kest:queue") : QueueStore {
    // Each worker holds a connection while it waits for a job, so the pool must be larger than the number of workers.
    private val pool = JedisPool(redis.clients.jedis.JedisPoolConfig().apply { maxTotal = 128; maxIdle = 32 }, host, port)
    private fun k(queue: String, part: String) = "$prefix:$queue:$part"

    override fun nextSeq(): Long = pool.resource.use { it.incr("$prefix:seq") }

    /** Lower scores come out first: a higher priority gives a lower score, and within a priority the sequence number keeps the order of arrival. */
    private fun score(job: JobRecord) = (100 - job.priority.coerceIn(-100, 100)) * 1e12 + (job.seq % 1_000_000_000_000L)

    override fun enqueue(job: JobRecord) {
        pool.resource.use { r ->
            if (job.runAt > System.currentTimeMillis()) r.zadd(k(job.queue, "delayed"), job.runAt.toDouble(), job.toJson())
            else r.zadd(k(job.queue, "wait"), score(job), job.toJson())
        }
    }

    override fun enqueueIfAbsent(job: JobRecord): Boolean {
        // SET NX decides which instance schedules this occurrence; the marker outlives the run
        val first = pool.resource.use { it.set(k(job.queue, "once:${job.id}"), "1", redis.clients.jedis.params.SetParams().nx().ex(7 * 24 * 3600L)) } != null
        if (first) enqueue(job); return first
    }

    override fun acquireRate(queue: String, max: Int, windowMs: Long): Long = pool.resource.use { r ->
        val key = k(queue, "rate"); val n = r.incr(key)
        if (n == 1L) r.pexpire(key, windowMs)
        if (n <= max) 0 else maxOf(1L, r.pttl(key).also { if (it == -1L) r.pexpire(key, windowMs) })
    }

    override fun removeRepeatable(queue: String, key: String) { pool.resource.use { it.sadd(k(queue, "removed"), key) } }
    override fun isRepeatableRemoved(queue: String, key: String) = pool.resource.use { it.sismember(k(queue, "removed"), key) }
    override fun restoreRepeatable(queue: String, key: String) { pool.resource.use { it.srem(k(queue, "removed"), key); it.del(k(queue, "once:rep:$key:start")) } }

    override fun take(queue: String, waitMs: Long): JobRecord? = pool.resource.use { r ->
        val deadline = System.currentTimeMillis() + waitMs
        while (true) {
            // Move due delayed jobs onto the wait set; ZREM tells us which worker won each one.
            val now = System.currentTimeMillis()
            for (raw in r.zrangeByScore(k(queue, "delayed"), 0.0, now.toDouble())) if (r.zrem(k(queue, "delayed"), raw) == 1L) r.zadd(k(queue, "wait"), score(JobRecord.fromJson(raw)), raw)
            // Block briefly (not for the whole wait) so a delayed job that falls due meanwhile is picked up on time.
            val left = (deadline - now) / 1000.0
            val popped = r.bzpopmin(minOf(0.05, maxOf(left, 0.001)), k(queue, "wait"))
            if (popped != null) { r.incr(k(queue, "active")); return@use JobRecord.fromJson(popped.value.element) }
            if (System.currentTimeMillis() >= deadline) return@use null
        }
        @Suppress("UNREACHABLE_CODE") null
    }

    override fun complete(job: JobRecord) { pool.resource.use { it.decr(k(job.queue, "active")); it.incr(k(job.queue, "completed")) } }
    override fun release(job: JobRecord) { pool.resource.use { it.decr(k(job.queue, "active")) } }
    override fun fail(job: JobRecord, error: String) { pool.resource.use { it.decr(k(job.queue, "active")); it.lpush(k(job.queue, "failed"), io.kest.core.Json.stringify(mapOf("job" to job.toJson(), "error" to error))) } }

    override fun counts(queue: String): JobCounts = pool.resource.use { r ->
        JobCounts(r.zcard(k(queue, "wait")), r.zcard(k(queue, "delayed")), r.get(k(queue, "active"))?.toLongOrNull() ?: 0, r.get(k(queue, "completed"))?.toLongOrNull() ?: 0, r.llen(k(queue, "failed")))
    }

    override fun failed(queue: String): List<Pair<JobRecord, String>> = pool.resource.use { r ->
        r.lrange(k(queue, "failed"), 0, -1).map { io.kest.core.Json.parseObject(it).let { m -> JobRecord.fromJson(m["job"] as String) to (m["error"] as String) } }
    }

    /** Removes every key this store created (tests). */
    fun flush() { pool.resource.use { r -> r.keys("$prefix:*").forEach { r.del(it) } } }
    override fun close() { pool.close() }
}
