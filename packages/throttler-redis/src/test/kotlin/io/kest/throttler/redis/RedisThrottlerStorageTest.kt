package io.kest.throttler.redis

import org.junit.jupiter.api.Assumptions.assumeTrue
import redis.clients.jedis.JedisPool
import java.net.InetSocketAddress
import java.net.Socket
import java.time.Duration
import java.util.UUID
import kotlin.test.*

/** Runs against a Redis on localhost:6379 and skips itself when none is listening. */
class RedisThrottlerStorageTest {
    private fun reachable(port: Int) = try { Socket().use { it.connect(InetSocketAddress("localhost", port), 300) }; true } catch (_: Exception) { false }

    @Test fun `hits are counted across calls for one key`() {
        assumeTrue(reachable(6379), "Redis is not running on localhost:6379")
        val storage = RedisThrottlerStorage(JedisPool("localhost", 6379), prefix = "test:${UUID.randomUUID()}:")
        try {
            assertEquals(1, storage.increment("login", Duration.ofMinutes(1)).totalHits)
            assertEquals(2, storage.increment("login", Duration.ofMinutes(1)).totalHits)
        } finally {
            storage.close()
        }
    }
}
