package io.kest.websocket.redis

import org.junit.jupiter.api.Assumptions.assumeTrue
import redis.clients.jedis.JedisPool
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.*

/** Runs against a Redis on localhost:6379 and skips itself when none is listening. */
class RedisWsAdapterTest {
    private fun reachable(port: Int) = try { Socket().use { it.connect(InetSocketAddress("localhost", port), 300) }; true } catch (_: Exception) { false }

    @Test fun `a published message reaches the subscriber`() {
        assumeTrue(reachable(6379), "Redis is not running on localhost:6379")
        val channel = "test:${UUID.randomUUID()}"
        val adapter = RedisWsAdapter(JedisPool("localhost", 6379), channel)
        val received = CopyOnWriteArrayList<String>()
        val arrived = CountDownLatch(1)
        try {
            adapter.subscribe { received += it; arrived.countDown() }
            Thread.sleep(300) // give the subscription time to attach before publishing
            adapter.publish("hello")
            assertTrue(arrived.await(5, TimeUnit.SECONDS), "the message arrives")
            assertEquals(listOf("hello"), received)
        } finally {
            adapter.close()
        }
    }
}
