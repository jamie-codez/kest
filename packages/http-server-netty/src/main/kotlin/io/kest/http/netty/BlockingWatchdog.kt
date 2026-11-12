package io.kest.http.netty

import io.kest.http.InlineRoute
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Checks the promise made by `@NonBlocking`. An I/O thread that runs a handler inline registers a [Slot] here; a daemon thread looks at
 * the slots every few milliseconds, and when one has been busy longer than [thresholdMillis] it
 *  1. logs which route it is and the stack the I/O thread is stuck in (so the blocking call is named, not guessed at), and
 *  2. demotes the route, which makes the engine run it on virtual threads from then on.
 * The request that was already running finishes where it is (a thread cannot be taken off a blocking call), so one request pays; the rest do not.
 *
 * Cost on the fast path: one `nanoTime` and two volatile writes per inline request.
 */
internal class BlockingWatchdog(private val thresholdMillis: Long) : AutoCloseable {
    class Slot(val thread: Thread) {
        @Volatile var route: InlineRoute? = null
        @Volatile var startedAt = 0L
        fun leave() { startedAt = 0L; route = null }
    }

    private val slots = CopyOnWriteArrayList<Slot>()
    private val local = ThreadLocal.withInitial { Slot(Thread.currentThread()).also { slots += it } }
    private val thresholdNanos = thresholdMillis * 1_000_000
    @Volatile private var running = true
    /** Names of routes that were demoted, for tests and diagnostics. */
    val demoted: MutableList<String> = CopyOnWriteArrayList()

    private val thread = Thread({
        val pause = maxOf(1L, thresholdMillis / 4)
        while (running) {
            try { Thread.sleep(pause) } catch (_: InterruptedException) { return@Thread }
            val now = System.nanoTime()
            for (s in slots) {
                val started = s.startedAt; val route = s.route ?: continue
                if (started == 0L || now - started < thresholdNanos) continue
                if (route.demote()) {
                    demoted += route.name
                    val stack = s.thread.stackTrace.take(14).joinToString("\n") { "      at $it" }
                    io.kest.core.Logger("BlockingWatchdog").warn("@NonBlocking route ${route.name} held an I/O thread for over $thresholdMillis ms, so it is no longer run inline.\n" +
                        "    Remove @NonBlocking from it, or stop it blocking. The I/O thread was here:\n$stack")
                }
            }
        }
    }, "kest-blocking-watchdog").also { it.isDaemon = true; it.start() }

    fun enter(route: InlineRoute): Slot {
        val s = local.get()
        s.route = route; s.startedAt = System.nanoTime()
        return s
    }

    override fun close() { running = false; thread.interrupt() }
}
