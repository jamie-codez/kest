package io.kest.queue

import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class QueueEventBusTest {
    private val bus = QueueEventBus(retries = 2, retryDelay = Duration.ofMillis(5))
    @AfterTest fun close() = bus.close()

    private fun eventually(check: () -> Boolean) {
        val end = System.currentTimeMillis() + 3_000
        while (System.currentTimeMillis() < end) { if (check()) return; Thread.sleep(10) }
        assertTrue(check(), "the condition was not met in time")
    }

    @Test fun `every subscriber of a topic receives every event, in publish order`() {
        val a = CopyOnWriteArrayList<Any?>(); val b = CopyOnWriteArrayList<Any?>()
        bus.subscribe("order.placed", "billing") { a += it }
        bus.subscribe("order.placed", "shipping") { b += it }
        (1..5).forEach { bus.publish("order.placed", it) }
        eventually { a.size == 5 && b.size == 5 }
        assertEquals(listOf<Any?>(1, 2, 3, 4, 5), a.toList())
        assertEquals(listOf<Any?>(1, 2, 3, 4, 5), b.toList())
    }

    @Test fun `a topic with no subscribers drops the event, and other topics are not affected`() {
        val seen = CopyOnWriteArrayList<Any?>()
        bus.subscribe("a") { seen += it }
        bus.publish("nobody.listens", "lost")
        bus.publish("a", "kept")
        eventually { seen.size == 1 }
        assertEquals(listOf<Any?>("kept"), seen.toList())
    }

    @Test fun `a failing delivery is retried, and succeeds when a retry does`() {
        val attempts = AtomicInteger(); val got = CopyOnWriteArrayList<Any?>()
        bus.subscribe("flaky") { if (attempts.incrementAndGet() < 2) error("first try fails") else got += it }
        bus.publish("flaky", "x")
        eventually { got.size == 1 }
        assertEquals(2, attempts.get())
        assertTrue(bus.deadLetters.isEmpty())
    }

    @Test fun `an event that fails every retry goes to the dead letters, and the other subscribers still get it`() {
        val healthy = CopyOnWriteArrayList<Any?>()
        bus.subscribe("t", "broken") { error("always fails") }
        bus.subscribe("t", "healthy") { healthy += it }
        bus.publish("t", "payload")
        eventually { healthy.size == 1 && bus.deadLetters.size == 1 }
        val dead = bus.deadLetters.single()
        assertEquals("broken", dead.subscriber)
        assertEquals("payload", dead.payload)
    }

    @Test fun `an unsubscribed handler receives nothing more`() {
        val seen = CopyOnWriteArrayList<Any?>()
        val sub = bus.subscribe("u") { seen += it }
        bus.publish("u", 1)
        eventually { seen.size == 1 }
        sub.close()
        assertEquals(0, bus.subscribers("u"))
        bus.publish("u", 2)
        Thread.sleep(50)
        assertEquals(listOf<Any?>(1), seen.toList())
    }
}
