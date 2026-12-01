package io.kest.cache.memcached

import org.junit.jupiter.api.Assumptions.assumeTrue
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import kotlin.test.*

/** Runs against a Memcached on localhost:11211 and skips itself when none is listening. */
class MemcachedCacheStoreTest {
    private fun reachable(port: Int) = try { Socket().use { it.connect(InetSocketAddress("localhost", port), 300) }; true } catch (_: Exception) { false }

    @Test fun `a value is stored in Memcached, read back and deleted`() {
        assumeTrue(reachable(11211), "Memcached is not running on localhost:11211")
        val store = MemcachedCacheStore("localhost:11211", prefix = "test:${UUID.randomUUID()}:")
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
