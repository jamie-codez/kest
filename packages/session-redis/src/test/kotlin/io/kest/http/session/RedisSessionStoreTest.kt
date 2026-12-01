package io.kest.http.session

import org.junit.jupiter.api.Assumptions.assumeTrue
import redis.clients.jedis.JedisPool
import java.net.InetSocketAddress
import java.net.Socket
import java.time.Duration
import java.util.UUID
import kotlin.test.*

/** Runs against a Redis on localhost:6379 and skips itself when none is listening. */
class RedisSessionStoreTest {
    private fun reachable(port: Int) = try { Socket().use { it.connect(InetSocketAddress("localhost", port), 300) }; true } catch (_: Exception) { false }

    @Test fun `a session is saved, loaded and deleted`() {
        assumeTrue(reachable(6379), "Redis is not running on localhost:6379")
        val store = RedisSessionStore(JedisPool("localhost", 6379), prefix = "test:${UUID.randomUUID()}:")
        try {
            store.save("s1", mapOf("user" to "ann"), Duration.ofMinutes(5))
            assertEquals("ann", store.load("s1")?.get("user"))
            store.delete("s1")
            assertNull(store.load("s1"))
        } finally {
            store.close()
        }
    }
}
