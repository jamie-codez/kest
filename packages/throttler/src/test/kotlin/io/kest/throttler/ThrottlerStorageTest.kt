package io.kest.throttler

import java.time.Duration
import kotlin.test.*

class ThrottlerStorageTest {
    @Test fun `hits are counted per key within one window`() {
        val storage = InMemoryThrottlerStorage()
        val window = Duration.ofMinutes(1)
        assertEquals(1, storage.increment("ip:10.0.0.1", window).totalHits)
        assertEquals(2, storage.increment("ip:10.0.0.1", window).totalHits)
        assertEquals(1, storage.increment("ip:10.0.0.2", window).totalHits, "each client has its own count")
    }

    @Test fun `the time left in the window counts down and a new window starts after it`() {
        val storage = InMemoryThrottlerStorage()
        val first = storage.increment("login", Duration.ofMillis(40))
        assertTrue(first.msToExpire in 1..40)
        Thread.sleep(70)
        val next = storage.increment("login", Duration.ofMillis(40))
        assertEquals(1, next.totalHits, "the count starts again in a new window")
    }
}
