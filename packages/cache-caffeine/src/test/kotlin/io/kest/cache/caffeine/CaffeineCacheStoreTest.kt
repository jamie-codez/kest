package io.kest.cache.caffeine

import io.kest.cache.caffeine.CaffeineCacheStore
import java.time.Duration
import kotlin.test.*

class CaffeineCacheStoreTest {
    @Test fun `a stored value comes back until it is deleted or cleared`() {
        val store = CaffeineCacheStore()
        store.set("a", "1".toByteArray(), ttl = null)
        assertEquals("1", String(store.get("a")!!))
        store.delete("a")
        assertNull(store.get("a"))
        store.set("b", "2".toByteArray(), ttl = null)
        store.clear()
        assertNull(store.get("b"))
    }

    @Test fun `an entry past its time to live is gone`() {
        val store = CaffeineCacheStore()
        store.set("short", "x".toByteArray(), ttl = Duration.ofMillis(20))
        Thread.sleep(120)
        assertNull(store.get("short"))
    }
}
