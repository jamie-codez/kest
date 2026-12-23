package io.kest.http

import kotlin.concurrent.thread
import kotlin.test.*

class RequestDrainTest {
    @Test fun `a drained server refuses new requests, and every request, refused or not, counts until it exits`() {
        val drain = RequestDrain()
        assertTrue(drain.enter())
        assertFalse(drain.drain(timeoutMillis = 0), "one request is still in flight, so the drain does not finish")
        assertFalse(drain.enter(), "after the drain started, no request is admitted")
        assertFalse(drain.drain(timeoutMillis = 0), "the refused request is counted: its 503 is still to be written")
        drain.exit()
        drain.exit()
        assertTrue(drain.drain(timeoutMillis = 0), "with nothing counted the drain finishes at once")
    }

    @Test fun `the drain waits for the request in flight to exit, and returns before the deadline`() {
        val drain = RequestDrain()
        assertTrue(drain.enter())
        thread(isDaemon = true) { Thread.sleep(200); drain.exit() }
        val started = System.nanoTime()
        assertTrue(drain.drain(timeoutMillis = 5_000))
        assertTrue((System.nanoTime() - started) / 1_000_000 >= 150, "the drain must wait for the exit")
    }
}
