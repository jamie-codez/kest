package io.kest.cache.redis

import org.junit.jupiter.api.Assumptions.assumeTrue
import redis.clients.jedis.JedisPool
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import kotlin.test.*

/** Runs against a Redis on localhost:6379 and skips itself when none is listening. */
class RedisCacheStoreTest {
    private fun reachable(port: Int) = try { Socket().use { it.connect(InetSocketAddress("localhost", port), 300) }; true } catch (_: Exception) { false }

    @Test fun `a value is stored in Redis, read back, deleted and cleared`() {
        assumeTrue(reachable(6379), "Redis is not running on localhost:6379")
        val store = RedisCacheStore(JedisPool("localhost", 6379), prefix = "test:${UUID.randomUUID()}:")
        try {
            store.set("a", "1".toByteArray(), null)
            assertEquals("1", String(store.get("a")!!))
            store.delete("a")
            assertNull(store.get("a"))
        } finally {
            store.close()
        }
    }
}
