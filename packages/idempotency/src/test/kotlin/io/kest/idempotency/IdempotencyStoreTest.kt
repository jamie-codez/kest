package io.kest.idempotency

import java.time.Duration
import kotlin.test.*

class IdempotencyStoreTest {
    private val ttl = Duration.ofMinutes(5)
    private fun response(fingerprint: String) = StoredResponse(fingerprint, 201, mapOf("content-type" to "application/json"), """{"id":1}""".toByteArray(), emptyList())

    @Test fun `the first request with a key wins, later ones see that it is taken`() {
        val store = InMemoryIdempotencyStore()
        assertTrue(store.begin("order-1", "fp-a", ttl))
        assertFalse(store.begin("order-1", "fp-a", ttl))
        assertEquals("fp-a", store.fingerprint("order-1"))
        assertNull(store.get("order-1"), "nothing is stored until the first request completes")
    }

    @Test fun `a completed request returns the stored response to the retry`() {
        val store = InMemoryIdempotencyStore()
        store.begin("order-2", "fp", ttl)
        store.complete("order-2", response("fp"), ttl)
        val stored = store.get("order-2")
        assertNotNull(stored)
        assertEquals(201, stored.status)
        assertEquals("""{"id":1}""", String(stored.body))
    }

    @Test fun `an abandoned request frees the key so it can be tried again`() {
        val store = InMemoryIdempotencyStore()
        store.begin("order-3", "fp", ttl)
        store.abandon("order-3")
        assertTrue(store.begin("order-3", "fp", ttl))
    }

    @Test fun `an expired key can be used again`() {
        val store = InMemoryIdempotencyStore()
        assertTrue(store.begin("order-4", "fp", Duration.ofMillis(20)))
        Thread.sleep(60)
        assertTrue(store.begin("order-4", "other", ttl))
        assertEquals("other", store.fingerprint("order-4"))
    }
}
