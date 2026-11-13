package store

import io.kest.orm.*
import io.kest.orm.mysql.mysql
import io.kest.orm.postgres.postgres
import io.kest.orm.sql.SqlDatastore
import io.kest.outbox.*
import io.kest.workflow.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

class OutboxWorkflowTest {
    private val opened = mutableListOf<Orm>()
    @AfterEach fun closePools() { opened.forEach { runCatching { it.close() } }; opened.clear() }
    private fun stores(): Map<String, SqlDatastore> {
        val orm = try {
            Orm { postgres("pg", env("PG_URL", "jdbc:postgresql://localhost:55432/kest"), env("PG_USER", "kest"), env("PG_PASSWORD", "kest"))
                mysql("my", env("MYSQL_URL", "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false"), env("MYSQL_USER", "root"), env("MYSQL_PASSWORD", "kest")) }.also { opened += it; it.connection("pg").ping(); it.connection("my").ping() }
        } catch (e: Exception) { assumeTrue(false, "databases not reachable"); error("unreachable") }
        return mapOf("pg" to orm.connection("pg") as SqlDatastore, "my" to orm.connection("my") as SqlDatastore)
    }
    private fun drop(ds: SqlDatastore, vararg t: String) = t.forEach { ds.nativeUpdate("DROP TABLE IF EXISTS $it", emptyArray()) }

    @Test fun `outbox - written in the caller's transaction, delivered at least once, retried with backoff, parked when dead`() {
        for ((c, ds) in stores()) {
            val table = "ob_${c}_${System.nanoTime() % 100000}"; drop(ds, table)
            try {
                val seen = CopyOnWriteArrayList<String>(); val flaky = AtomicInteger()
                val svc = OutboxService(OutboxOptions().apply {
                    store = SqlOutboxStore(ds, table); relay = false; baseDelayMillis = 1; maxDelayMillis = 5; maxAttempts = 3
                    on("order.created") { m -> seen += "${m.topic}:${m.asMap()["id"]}" }
                    on("flaky") { _ -> if (flaky.incrementAndGet() < 3) error("not yet") }
                    on("poison") { _ -> error("always") }
                    on("user.*") { m -> seen += "wild:${m.topic}" }
                })

                // a rolled-back transaction leaves no message; a committed one leaves exactly one
                assertFailsWith<IllegalStateException> { ds.transaction { svc.publish("order.created", mapOf("id" to "lost")); error("rollback") } }
                assertEquals(0L, svc.pending(), "[$c] nothing was announced for a change that never happened")
                ds.transaction { svc.publish("order.created", mapOf("id" to 1)) }
                assertEquals(1L, svc.pending())
                assertEquals(1, svc.drain()); assertEquals(listOf("order.created:1"), seen.toList()); assertEquals(0L, svc.pending(), "[$c] a delivered message is removed")

                // order within one relay, and wildcards
                svc.publish("order.created", mapOf("id" to 2)); svc.publish("user.created", "{}"); svc.publish("order.created", mapOf("id" to 3))
                svc.drain(); assertEquals(listOf("order.created:1", "order.created:2", "wild:user.created", "order.created:3"), seen.toList(), "[$c] delivered in the order published")

                // retries
                svc.publish("flaky", mapOf<String, Any?>())
                var rounds = 0; while (svc.pending() > 0 && rounds++ < 50) { svc.drain(); Thread.sleep(8) }
                assertEquals(3, flaky.get(), "[$c] retried until it worked"); assertEquals(0L, svc.pending())

                // dead letters
                svc.publish("poison", mapOf("x" to 1)); svc.publish("nobody.listens", "{}")
                rounds = 0; while (svc.pending() > 0 && rounds++ < 80) { svc.drain(); Thread.sleep(8) }
                assertEquals(2L, svc.deadCount(), "[$c] parked after maxAttempts"); assertTrue(svc.deadLetters().any { it.second.contains("always") })
                assertTrue(svc.deadLetters().any { it.second.contains("No handler") })
                svc.deadLetters().first { it.first.topic == "poison" }.first.let { svc.revive(it.id) }; assertEquals(1L, svc.deadCount(), "[$c] revived")
            } finally { drop(ds, table) }
        }
    }

    @Test fun `outbox - two relays on one table deliver every message exactly once`() {
        for ((c, ds) in stores()) {
            val table = "ob2_${c}_${System.nanoTime() % 100000}"; drop(ds, table)
            try {
                val handled = ConcurrentHashMap<String, AtomicInteger>()
                fun relay() = OutboxService(OutboxOptions().apply { store = SqlOutboxStore(ds, table); relay = false; batchSize = 10; on("n") { m -> handled.computeIfAbsent(m.id) { AtomicInteger() }.incrementAndGet() } })
                val a = relay(); val b = relay()
                repeat(60) { a.publish("n", mapOf("i" to it)) }
                val pool = Executors.newFixedThreadPool(2)
                val fs = listOf(a, b).map { s -> pool.submit { repeat(12) { s.drain() } } }; fs.forEach { it.get(30, TimeUnit.SECONDS) }; pool.shutdown()
                assertEquals(60, handled.size, "[$c] all delivered"); assertTrue(handled.values.all { it.get() == 1 }, "[$c] none twice: ${handled.filterValues { it.get() != 1 }}")
            } finally { drop(ds, table) }
        }
    }

    @Test fun `outbox - the background relay delivers without being asked`() {
        for ((c, ds) in stores()) {
            val table = "ob3_${c}_${System.nanoTime() % 100000}"; drop(ds, table)
            val got = LinkedBlockingQueue<String>()
            val svc = OutboxService(OutboxOptions().apply { store = SqlOutboxStore(ds, table); pollMillis = 20; on("ping") { m -> got += m.id } })
            try { svc.start(); val id = svc.publish("ping", "{}"); assertEquals(id, got.poll(5, TimeUnit.SECONDS), "[$c]") } finally { svc.stop(); drop(ds, table) }
        }
    }

    private fun engine(store: WorkflowStore, counts: ConcurrentHashMap<String, AtomicInteger>, autostart: Boolean = true) = WorkflowEngine(WorkflowOptions().apply {
        this.store = store; pollMillis = 15; run = false
        fun hit(k: String) = counts.computeIfAbsent(k) { AtomicInteger() }.incrementAndGet()
        workflow("order") { ctx ->
            val charge = ctx.step("charge") { hit("charge"); mapOf("id" to "ch_1", "amount" to (ctx.input["amount"] as Number).toInt() * 2) }
            ctx.sleep("cooldown", Duration.ofMillis(250))
            val approval = ctx.waitForEvent("approved", Duration.ofSeconds(20))
            val shipped = ctx.step("ship") { hit("ship"); "tracking-${(charge as Map<*, *>)["id"]}" }
            mapOf("charge" to charge, "approval" to approval, "shipped" to shipped)
        }
        workflow("retrying") { ctx -> ctx.step("unreliable", retries = 3, backoffMillis = 1) { if (hit("try") < 3) error("flaky") else "ok" } }
        workflow("failing") { ctx -> ctx.step("bad") { error("cannot") } }
        workflow("timeout") { ctx -> ctx.waitForEvent("never", Duration.ofMillis(120)) ?: "gave up" }
    }).also { if (autostart) it.start() }

    @Test fun `workflow - finished steps are not repeated after a restart, sleeps and events park the run`() {
        val all = mutableMapOf<String, WorkflowStore>("memory" to InMemoryWorkflowStore())
        stores().forEach { (c, ds) -> drop(ds, "wf_${c}_runs", "wf_${c}_steps"); all[c] = SqlWorkflowStore(ds, "wf_$c") }
        for ((c, store) in all) {
            val counts = ConcurrentHashMap<String, AtomicInteger>()
            var first: WorkflowEngine? = engine(store, counts); val second: WorkflowEngine
            val id = first!!.start("order", mapOf("amount" to 21))
            val parkBy = System.currentTimeMillis() + 5000                          // the engine parks the run asynchronously: wait for it, do not guess a delay
            while (first.status(id)?.status != RunStatus.SLEEPING && System.currentTimeMillis() < parkBy) Thread.sleep(20)
            assertEquals(RunStatus.SLEEPING, first.status(id)!!.status, "[$c] parked, no thread held"); assertEquals(1, counts["charge"]?.get())
            first.stop(); first = null                                      // the process goes away during the sleep
            second = engine(store, counts)                                   // a new process on the same database
            val deadline = System.currentTimeMillis() + 5000
            while (second.status(id)!!.status != RunStatus.WAITING && System.currentTimeMillis() < deadline) Thread.sleep(20)
            assertEquals(RunStatus.WAITING, second.status(id)!!.status, "[$c] waits for the approval"); assertEquals(1, counts["charge"]?.get(), "[$c] the payment was not taken again")
            second.signal(id, "approved", mapOf("by" to "ann"))
            val done = second.await(id)
            assertEquals(RunStatus.COMPLETED, done.status, "[$c] ${done.error}")
            @Suppress("UNCHECKED_CAST") val result = second.result(id) as Map<String, Any?>
            assertEquals("tracking-ch_1", result["shipped"]); assertEquals(mapOf("by" to "ann"), result["approval"]); assertEquals(42L, (result["charge"] as Map<*, *>)["amount"].let { (it as Number).toLong() })
            assertEquals(1, counts["charge"]!!.get()); assertEquals(1, counts["ship"]!!.get(), "[$c] every step ran exactly once"); second.stop()
        }
        stores().forEach { (c, ds) -> drop(ds, "wf_${c}_runs", "wf_${c}_steps") }
    }

    @Test fun `workflow - step retries, failures, timeouts and early signals`() {
        val counts = ConcurrentHashMap<String, AtomicInteger>(); val e = engine(InMemoryWorkflowStore(), counts)
        try {
            assertEquals("ok", e.await(e.start("retrying")).let { e.result(it.id) }); assertEquals(3, counts["try"]!!.get())
            val f = e.await(e.start("failing")); assertEquals(RunStatus.FAILED, f.status); assertContains(f.error!!, "cannot"); assertFailsWith<WorkflowFailedException> { e.result(f.id) }
            assertEquals("gave up", e.result(e.await(e.start("timeout")).id), "an event that never comes times out")
            val id = e.start("order", mapOf("amount" to 1)); e.signal(id, "approved", "early")             // sent before the run waits: remembered
            assertEquals("early", (e.result(e.await(id).id) as Map<*, *>)["approval"])
            assertFailsWith<IllegalArgumentException> { e.start("nope") }
        } finally { e.stop() }
    }
}
