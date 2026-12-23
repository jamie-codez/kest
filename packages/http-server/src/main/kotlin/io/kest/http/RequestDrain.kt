package io.kest.http

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Tracks the requests an engine is answering, so that stopping can refuse new ones and let the admitted ones finish. An engine calls
 * [enter] before it hands a request to the application, and [exit] once the response has been written. [drain] stops admitting requests
 * and waits, up to a deadline, for the admitted ones to exit. Only then should the engine close client connections and its threads.
 */
class RequestDrain {
    private val lock = ReentrantLock()
    private val idle = lock.newCondition()
    private var accepting = true
    private var active = 0

    /** True when the request was admitted and must be answered, then [exit]ed. False once [drain] has started: answer 503 and do not run it. */
    fun enter(): Boolean = lock.withLock {
        if (!accepting) return false
        active++
        true
    }

    /** Called once per admitted request, after its response has been written (or it was dropped). */
    fun exit() = lock.withLock {
        active--
        if (active == 0) idle.signalAll()
    }

    /** Stops admitting requests, then waits up to [timeoutMillis] for the admitted ones. Returns true when none is left. */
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
