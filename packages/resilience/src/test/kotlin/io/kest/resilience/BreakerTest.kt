package io.kest.resilience

import kotlin.test.*

class BreakerTest {
    private var now = 0L
    private fun breaker() = Breaker("payments", threshold = 2, openMillis = 1_000, trials = 1, clock = { now })

    @Test fun `opens after the threshold of failures and rejects calls until the open period ends`() {
        val b = breaker()
        b.acquire(); b.failure()
        assertEquals(CircuitState.CLOSED, b.state)
        b.acquire(); b.failure()
        assertEquals(CircuitState.OPEN, b.state)

        val rejected = assertFailsWith<CircuitOpenException> { b.acquire() }
        assertTrue(rejected.retryAfter.toMillis() in 1..1_000)
        assertEquals(1L, b.rejected)

        now += 1_000
        b.acquire()
        assertEquals(CircuitState.HALF_OPEN, b.state)
    }

    @Test fun `half-open lets one trial through at a time`() {
        val b = breaker()
        b.acquire(); b.failure(); b.acquire(); b.failure()
        now += 1_000
        b.acquire()
        assertFailsWith<CircuitOpenException> { b.acquire() }
    }

    @Test fun `a successful trial closes the circuit and a failed trial opens it again`() {
        val b = breaker()
        b.acquire(); b.failure(); b.acquire(); b.failure()
        now += 1_000
        b.acquire(); b.success()
        assertEquals(CircuitState.CLOSED, b.state)

        b.acquire(); b.failure(); b.acquire(); b.failure()
        now += 1_000
        b.acquire(); b.failure()
        assertEquals(CircuitState.OPEN, b.state)
    }

    @Test fun `a success resets the count, so scattered failures do not open the circuit`() {
        val b = breaker()
        b.acquire(); b.failure()
        b.acquire(); b.success()
        b.acquire(); b.failure()
        assertEquals(CircuitState.CLOSED, b.state)
        assertEquals(2L, b.failed)
    }

    @Test fun `a neutral outcome frees the trial slot without counting as a failure`() {
        val b = breaker()
        b.acquire(); b.failure(); b.acquire(); b.failure()
        now += 1_000
        b.acquire()
        b.neutral()
        assertEquals(CircuitState.HALF_OPEN, b.state)
        b.acquire()  // the slot is free again
        assertEquals(2L, b.failed)
    }
}
