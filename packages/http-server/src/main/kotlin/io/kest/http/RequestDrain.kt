package io.kest.http

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Tracks the requests an engine is answering, so that stopping can refuse new ones and let the ones in flight finish. An engine calls
 * [enter] for every request, and [exit] once that request's response has been written (or it was dropped). Refused requests count too, so
 * [drain] also waits for their 503s. [drain] stops admitting requests and waits, up to a deadline, for the counted ones to exit. Only then
 * should the engine close client connections and its threads.
 */
class RequestDrain {
    private val lock = ReentrantLock()
    private val idle = lock.newCondition()
    private var accepting = true
    private var active = 0

    /**
     * Counts one request, and returns true when it may run. False once [drain] has started: the request is answered 503 instead, but it is
     * still counted, so it must be [exit]ed like the others.
     */
    fun enter(): Boolean = lock.withLock {
        active++
        accepting
    }

    /** Called once per [enter], after the response has been written (or the request was dropped). */
    fun exit() = lock.withLock {
        active--
        if (active == 0) idle.signalAll()
    }

    /** Stops admitting requests, then waits up to [timeoutMillis] for the counted ones. Returns true when none is left. */
    fun drain(timeoutMillis: Long): Boolean = lock.withLock {
        accepting = false
        var nanos = TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        while (active > 0) {
            if (nanos <= 0) return false
            nanos = idle.awaitNanos(nanos)
        }
        true
    }
}
