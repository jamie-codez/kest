package plat

import io.kest.core.*
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

/** Erlang-style supervision: crashes are contained, restarted per strategy, escalated when they keep happening. */
class SupervisionTest {
    private fun waitFor(timeoutMs: Long = 10_000, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(10) }
        return cond()
    }

    private fun Supervisor.background(): Thread = Thread.ofVirtual().start { runCatching { run() } }

    @Test fun `a crashing child is restarted and the others keep running`() {
        val crashes = AtomicInteger(); val other = AtomicInteger()
        val sup = Supervisor("restart", maxRestarts = 10, withinSeconds = 60)
            .add(ChildSpec("flaky") { ctx ->
                while (true) { ctx.heartbeat(); if (crashes.incrementAndGet() <= 2) error("boom ${crashes.get()}"); Thread.sleep(5) }
            })
            .add(ChildSpec("steady") { ctx -> while (true) { ctx.heartbeat(); other.incrementAndGet(); Thread.sleep(5) } })
        val t = sup.background()
        try {
            assertTrue(waitFor { crashes.get() >= 3 && other.get() > 0 }, "the flaky child should come back after two crashes")
            assertTrue(waitFor { sup.children().any { it.name == "flaky" && it.running && it.restarts == 2 } })
            assertTrue(sup.children().first { it.name == "steady" }.running)
        } finally { sup.stop(); t.join(5_000) }
    }

    @Test fun `too many restarts in the window escalate instead of looping forever`() {
        val attempts = AtomicInteger()
        val sup = Supervisor("intensity", maxRestarts = 2, withinSeconds = 60, baseBackoffMillis = 1)
            .add(ChildSpec("doomed") { attempts.incrementAndGet(); error("always") })
        val e = assertFailsWith<SupervisorEscalation> { sup.run() }
        assertEquals(3, attempts.get(), "the first run plus two restarts, then the supervisor gives up")
        assertEquals("always", e.cause?.message)
    }

    @Test fun `escalation climbs to the parent, which restarts the subtree`() {
        val inner = AtomicInteger()
        val subtree = Supervisor("inner", maxRestarts = 1, withinSeconds = 60, baseBackoffMillis = 1)
            .add(ChildSpec("bad") { inner.incrementAndGet(); error("bad") })
        val parent = Supervisor("outer", maxRestarts = 10, withinSeconds = 60, baseBackoffMillis = 1)
            .add(ChildSpec.supervisor(subtree))
        val t = parent.background()
        try {
            assertTrue(waitFor { inner.get() >= 5 }, "the subtree should be rebuilt by its parent, got ${inner.get()} runs")
            assertTrue(parent.children().first().restarts >= 1)
        } finally { parent.stop(); t.join(5_000) }
    }

    @Test fun `one_for_all restarts every child when one crashes`() {
        val a = AtomicInteger(); val b = AtomicInteger(); val crashB = AtomicInteger()
        val sup = Supervisor("all", Strategy.ONE_FOR_ALL, maxRestarts = 10, baseBackoffMillis = 1)
            .add(ChildSpec("a") { ctx -> a.incrementAndGet(); while (true) { ctx.heartbeat(); Thread.sleep(5) } })
            .add(ChildSpec("b") { ctx -> b.incrementAndGet(); if (crashB.incrementAndGet() == 1) { Thread.sleep(30); error("b fails once") }; while (true) { ctx.heartbeat(); Thread.sleep(5) } })
        val t = sup.background()
        try {
            assertTrue(waitFor { a.get() >= 2 && b.get() >= 2 }, "a was ${a.get()} and b was ${b.get()} runs")
        } finally { sup.stop(); t.join(5_000) }
    }

    @Test fun `rest_for_one restarts the failed child and those started after it only`() {
        val a = AtomicInteger(); val b = AtomicInteger(); val c = AtomicInteger(); val crashB = AtomicInteger()
        val sup = Supervisor("rest", Strategy.REST_FOR_ONE, maxRestarts = 10, baseBackoffMillis = 1)
            .add(ChildSpec("a") { ctx -> a.incrementAndGet(); while (true) { ctx.heartbeat(); Thread.sleep(5) } })
            .add(ChildSpec("b") { ctx -> b.incrementAndGet(); if (crashB.incrementAndGet() == 1) { Thread.sleep(30); error("b fails once") }; while (true) { ctx.heartbeat(); Thread.sleep(5) } })
            .add(ChildSpec("c") { ctx -> c.incrementAndGet(); while (true) { ctx.heartbeat(); Thread.sleep(5) } })
        val t = sup.background()
        try {
            assertTrue(waitFor { b.get() >= 2 && c.get() >= 2 })
            assertEquals(1, a.get(), "a was started before the failure and is not restarted")
        } finally { sup.stop(); t.join(5_000) }
    }

    @Test fun `restart types decide what a normal return and a crash each restart`() {
        val transientRuns = AtomicInteger(); val temporaryRuns = AtomicInteger(); val permanentRuns = AtomicInteger()
        val sup = Supervisor("types", maxRestarts = 50, baseBackoffMillis = 1)
            .add(ChildSpec("transient", Restart.TRANSIENT) { transientRuns.incrementAndGet(); if (transientRuns.get() == 1) error("crash") })   // restarted after the crash, not after a normal return
            .add(ChildSpec("temporary", Restart.TEMPORARY) { temporaryRuns.incrementAndGet(); error("never restarted") })
            .add(ChildSpec("permanent", Restart.PERMANENT) { permanentRuns.incrementAndGet() })                                                 // restarted even after a normal return
        val t = sup.background()
        try {
            assertTrue(waitFor { transientRuns.get() == 2 && permanentRuns.get() >= 3 })
            Thread.sleep(100)
            assertEquals(2, transientRuns.get(), "transient: once after the crash, then it returned normally and stayed down")
            assertEquals(1, temporaryRuns.get(), "temporary: never restarted")
        } finally { sup.stop(); t.join(5_000) }
    }

    @Test fun `a child that stops heartbeating is treated as crashed and restarted`() {
        val starts = AtomicInteger()
        val sup = Supervisor("watchdog", maxRestarts = 10, heartbeatTimeoutMillis = 150, baseBackoffMillis = 1)
            .add(ChildSpec("hung") { ctx ->
                if (starts.incrementAndGet() == 1) Thread.sleep(60_000)        // the first run hangs without a heartbeat
                while (true) { ctx.heartbeat(); Thread.sleep(5) }
            })
        val t = sup.background()
        try {
            assertTrue(waitFor { starts.get() >= 2 }, "the watchdog should restart the hung child")
            assertTrue(waitFor { sup.children().first().lastCrash?.contains("StuckProcessException") == true })
        } finally { sup.stop(); t.join(5_000) }
    }

    @Test fun `an actor keeps its mailbox across a crash and starts again from its initial state`() {
        val seen = java.util.concurrent.CopyOnWriteArrayList<String>()
        val sup = Supervisor("actors", maxRestarts = 10, baseBackoffMillis = 1)
        val counter = sup.actor<Int, String>("counter", init = { 0 }, handle = { n, msg ->
            when (msg) {
                "boom" -> error("the actor crashes on this message")
                "report" -> { seen += "count=$n"; n }
                else -> n + 1
            }
        })
        val t = sup.background()
        try {
            counter.tell("hit"); counter.tell("hit"); counter.tell("hit")
            counter.tell("boom")                         // crashes the actor; the message after it is still delivered after the restart
            counter.tell("hit")
            counter.tell("report")
            assertTrue(waitFor { seen.isNotEmpty() })
            assertEquals(listOf("count=1"), seen.toList(), "after the crash the state is the initial 0, plus the one hit that came after it")
        } finally { sup.stop(); t.join(5_000) }
    }

    @Test fun `stopping a supervisor stops its children and returns`() {
        val stopped = CountDownLatch(1)
        val sup = Supervisor("stop").add(ChildSpec("loop") { ctx ->
            try { while (true) { ctx.heartbeat(); Thread.sleep(5) } } finally { stopped.countDown() }
        })
        val t = sup.background()
        Thread.sleep(50)
        sup.stop()
        assertTrue(stopped.await(5, TimeUnit.SECONDS), "the child should see the stop")
        t.join(5_000)
        assertFalse(t.isAlive, "run() returns after stop()")
    }
}
