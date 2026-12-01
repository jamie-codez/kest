package io.kest.cache

import io.kest.http.Codec
import java.time.Duration
import kotlin.reflect.KType
import kotlin.reflect.typeOf
import kotlin.test.*

/** Stores strings as their bytes, enough to check the service without a JSON library. */
private object PlainCodec : Codec {
    override fun encode(value: Any, type: KType?): ByteArray = value.toString().toByteArray()
    override fun decode(bytes: ByteArray, type: KType): Any? = String(bytes)
}

class CacheStoreTest {
    private fun bytes(s: String) = s.toByteArray()

    @Test fun `a stored value comes back until it is deleted or cleared`() {
        val store = InMemoryCacheStore()
        store.set("a", bytes("1"), ttl = null)
        assertEquals("1", String(store.get("a")!!))
        assertEquals(listOf("a"), store.keys().toList())
        store.delete("a")
        assertNull(store.get("a"))
        store.set("b", bytes("2"), ttl = null)
        store.clear()
        assertTrue(store.keys().isEmpty())
    }

    @Test fun `an entry past its time to live is gone`() {
        val store = InMemoryCacheStore()
        store.set("short", bytes("x"), ttl = Duration.ofMillis(20))
        Thread.sleep(60)
        assertNull(store.get("short"))
    }

    @Test fun `when full, the least recently used entry is the one dropped`() {
        val store = InMemoryCacheStore(maxEntries = 2)
        store.set("a", bytes("a"), ttl = null)
        store.set("b", bytes("b"), ttl = null)
        store.get("a")  // touching a makes b the oldest
        store.set("c", bytes("c"), ttl = null)
        assertNotNull(store.get("a"))
        assertNull(store.get("b"))
        assertNotNull(store.get("c"))
    }

    @Test fun `the cache service round-trips a typed value through the store`() {
        val service = CacheService(InMemoryCacheStore(), defaultTtl = null) { PlainCodec }
        service.set("greeting", "hello")
        assertEquals("hello", service.get<String>("greeting", typeOf<String>()))
        service.delete("greeting")
        assertNull(service.get<String>("greeting", typeOf<String>()))
    }
}
