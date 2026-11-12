package parity

import io.kest.cache.*
import io.kest.cache.redis.RedisCacheStore
import io.kest.config.ConfigModule
import io.kest.core.Overrides
import io.kest.events.EventEmitterModule
import io.kest.http.*
import io.kest.schedule.ScheduleModule
import io.kest.security.JwtModule
import io.kest.testing.Testing
import io.kest.testing.TestServer
import io.kest.testing.TestingModule
import io.kest.throttler.*
import io.kest.throttler.redis.RedisThrottlerStorage
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.Socket
import java.time.Duration
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The point of Redis stores: several app instances behave as one. Needs Redis (tools/test-infra.sh up brokers). */
class RedisStoresTest {
    private fun need() = assumeTrue(try { Socket().use { it.connect(InetSocketAddress("localhost", 56379), 400); true } } catch (e: Exception) { false }, "redis is not running")

    @Test fun `redis cache store keeps bytes with expiry, deletes and clears only its own prefix`() {
        need()
        val prefix = "kest:test:${UUID.randomUUID()}:"
        val store = RedisCacheStore("localhost", 56379, prefix)
        try {
            store.set("a", byteArrayOf(1, 2, 3, 0, -1), null)
            assertEquals(listOf<Byte>(1, 2, 3, 0, -1), store.get("a")!!.toList(), "binary safe")
            store.set("short", byteArrayOf(9), Duration.ofMillis(60)); Thread.sleep(150); assertNull(store.get("short"), "expired by Redis")
            store.set("b", byteArrayOf(2), Duration.ofSeconds(30))
            assertEquals(setOf("a", "b"), store.keys().toSet())
            store.delete("a"); assertNull(store.get("a"))
            RedisCacheStore("localhost", 56379, "other:${UUID.randomUUID()}:").also { o -> o.set("x", byteArrayOf(5), null); store.clear(); assertEquals(5, o.get("x")!![0].toInt(), "clear() leaves other prefixes alone"); o.clear(); o.close() }
            assertTrue(store.keys().isEmpty())
        } finally { store.clear(); store.close() }
    }

    private fun instance(configure: Overrides.() -> Unit): Pair<TestingModule, TestServer> {
        val m = Testing.createModule<ParityModule> {
            import(ConfigModule.forRoot { ignoreEnvFile = true }, JwtModule.register { secret = "x".repeat(32) }, ScheduleModule.forRoot(), EventEmitterModule.forRoot())
            configure()
        }
        return m to m.startHttp { useGuards(ThrottlerGuard::class) }
    }

    @Test fun `two instances share one cache`() {
        need()
        val prefix = "kest:test:${UUID.randomUUID()}:"
        fun cacheModule() = CacheModule.register { store = RedisCacheStore("localhost", 56379, prefix) }
        val (m1, s1) = instance { import(cacheModule(), ThrottlerModule.forRoot {}) }
        val (m2, s2) = instance { import(cacheModule(), ThrottlerModule.forRoot {}) }
        try {
            s2.get("/api/slow?warm=1").expectStatus(200)                                // instance 2's counter moves ahead of instance 1's
            val first = s1.get("/api/slow").expectStatus(200); val second = s2.get("/api/slow").expectStatus(200)
            assertEquals("MISS", first.header("x-cache")); assertEquals("HIT", second.header("x-cache"), "instance 2 is served what instance 1 cached")
            assertEquals(first.text, second.text, "and the handler on instance 2 did not run")
            val w1 = s1.get("/api/wrap").text; val w2 = s2.get("/api/wrap").text
            assertEquals(w1, w2, "CacheService.wrap is shared too")
        } finally { m1.container.get(CacheStore::class).clear(); m1.close(); m2.close() }
    }

    @Test fun `two instances share one rate limit, counted atomically`() {
        need()
        val prefix = "kest:test:${UUID.randomUUID()}:"
        fun module() = ThrottlerModule.forRoot { limit = 100; storage = RedisThrottlerStorage("localhost", 56379, prefix) }
        val (m1, s1) = instance { import(CacheModule.register {}, module()) }
        val (m2, s2) = instance { import(CacheModule.register {}, module()) }
        try {
            val codes = listOf(s1.get("/api/limited"), s2.get("/api/limited"), s1.get("/api/limited"), s2.get("/api/limited"), s1.get("/api/limited"))
            assertEquals(listOf(200, 200, 200, 429, 429), codes.map { it.status }, "@Throttle(limit = 3) counts across both instances")
            assertTrue(codes[3].header("retry-after")!!.toInt() in 1..60)

            val storage = RedisThrottlerStorage("localhost", 56379, "kest:test:${UUID.randomUUID()}:")
            val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
            val hits = (1..200).map { pool.submit<Int> { storage.increment("k", Duration.ofSeconds(30)).totalHits } }.map { it.get() }; pool.shutdown()
            assertEquals((1..200).toList(), hits.sorted(), "200 concurrent increments produced 200 distinct counts: none lost, none doubled")
            val gone = RedisThrottlerStorage("localhost", 56379, "kest:test:${UUID.randomUUID()}:")
            assertEquals(1, gone.increment("w", Duration.ofMillis(80)).totalHits); Thread.sleep(160)
            assertEquals(1, gone.increment("w", Duration.ofMillis(80)).totalHits, "the window expired and counting restarted")
        } finally { m1.close(); m2.close() }
    }
}
