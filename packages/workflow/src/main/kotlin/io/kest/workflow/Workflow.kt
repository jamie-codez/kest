package io.kest.workflow

import io.kest.core.*
import io.kest.orm.sql.SqlDatastore
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

enum class RunStatus { RUNNING, SLEEPING, WAITING, COMPLETED, FAILED }

class WorkflowRun(
    val id: String, val name: String, val input: String, val status: RunStatus, val result: String?, val error: String?,
    val wakeAt: Long, val waitEvent: String?, val leaseUntil: Long, val createdAt: Long,
)

class WorkflowFailedException(val runId: String, message: String) : RuntimeException(message)
class WorkflowTimeoutException(message: String) : RuntimeException(message)
/** Thrown inside a workflow function to park it until a sleep ends or an event arrives. It must not be caught. */
class WorkflowSuspended : RuntimeException(null, null, false, false)

/** Persistence of runs and of each finished step. */
interface WorkflowStore {
    fun init() {}
    fun insert(run: WorkflowRun)
    fun get(id: String): WorkflowRun?
    /** Takes up to [limit] runs that can proceed now (new or crashed runs, ended sleeps, events that arrived or timed out) for [leaseMillis]. */
    fun claim(now: Long, leaseMillis: Long, limit: Int): List<WorkflowRun>
    fun park(id: String, status: RunStatus, wakeAt: Long, waitEvent: String?)
    fun finish(id: String, status: RunStatus, result: String?, error: String?)
    fun step(runId: String, key: String): String?
    fun putStep(runId: String, key: String, value: String)
    /** Makes a run that waits for [event] due now. */
    fun wake(runId: String, event: String)
    fun list(limit: Int): List<WorkflowRun>
}

class InMemoryWorkflowStore : WorkflowStore {
    private class Row(var run: WorkflowRun)
    private val runs = ConcurrentHashMap<String, Row>(); private val steps = ConcurrentHashMap<String, String>()
    override fun insert(run: WorkflowRun) { runs[run.id] = Row(run) }
    override fun get(id: String) = runs[id]?.run
    @Synchronized override fun claim(now: Long, leaseMillis: Long, limit: Int): List<WorkflowRun> =
        runs.values.filter { val r = it.run; (r.status == RunStatus.RUNNING && r.leaseUntil <= now) || ((r.status == RunStatus.SLEEPING || r.status == RunStatus.WAITING) && r.wakeAt <= now) }
            .sortedBy { it.run.createdAt }.take(limit).map { it.run = copy(it.run, status = RunStatus.RUNNING, leaseUntil = now + leaseMillis); it.run }
    @Synchronized override fun park(id: String, status: RunStatus, wakeAt: Long, waitEvent: String?) { runs[id]?.let { it.run = copy(it.run, status = status, wakeAt = wakeAt, waitEvent = waitEvent, leaseUntil = 0) } }
    @Synchronized override fun finish(id: String, status: RunStatus, result: String?, error: String?) { runs[id]?.let { it.run = copy(it.run, status = status, result = result, error = error, leaseUntil = 0) } }
    override fun step(runId: String, key: String) = steps["$runId|$key"]
    override fun putStep(runId: String, key: String, value: String) { steps["$runId|$key"] = value }
    @Synchronized override fun wake(runId: String, event: String) { runs[runId]?.let { if (it.run.status == RunStatus.WAITING && it.run.waitEvent == event) it.run = copy(it.run, wakeAt = 0) } }
    override fun list(limit: Int) = runs.values.map { it.run }.sortedByDescending { it.createdAt }.take(limit)
    private fun copy(r: WorkflowRun, status: RunStatus = r.status, result: String? = r.result, error: String? = r.error, wakeAt: Long = r.wakeAt, waitEvent: String? = r.waitEvent, leaseUntil: Long = r.leaseUntil) =
        WorkflowRun(r.id, r.name, r.input, status, result, error, wakeAt, waitEvent, leaseUntil, r.createdAt)
}

/** Runs and steps in the application's SQL database (PostgreSQL, MySQL); several instances can share it, a conditional UPDATE decides who runs a workflow. */
class SqlWorkflowStore(private val ds: SqlDatastore, private val prefix: String = "kest_workflow") : WorkflowStore {
    private val runs = "${prefix}_runs"; private val steps = "${prefix}_steps"
    override fun init() {
        ds.nativeUpdate("CREATE TABLE IF NOT EXISTS $runs (id VARCHAR(64) PRIMARY KEY, name VARCHAR(255) NOT NULL, input TEXT NOT NULL, status VARCHAR(16) NOT NULL, result TEXT, error TEXT, " +
            "wake_at BIGINT NOT NULL, wait_event VARCHAR(255), lease_until BIGINT NOT NULL, created_at BIGINT NOT NULL)", emptyArray())
        ds.nativeUpdate("CREATE TABLE IF NOT EXISTS $steps (run_id VARCHAR(64) NOT NULL, step_key VARCHAR(255) NOT NULL, value TEXT NOT NULL, PRIMARY KEY (run_id, step_key))", emptyArray())
    }
    private fun run(r: Map<String, Any?>) = WorkflowRun(r["id"] as String, r["name"] as String, r["input"].toString(), RunStatus.valueOf(r["status"] as String), r["result"]?.toString(), r["error"]?.toString(),
        (r["wake_at"] as Number).toLong(), r["wait_event"]?.toString(), (r["lease_until"] as Number).toLong(), (r["created_at"] as Number).toLong())
    override fun insert(run: WorkflowRun) { ds.nativeUpdate("INSERT INTO $runs (id, name, input, status, wake_at, lease_until, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)", arrayOf(run.id, run.name, run.input, run.status.name, run.wakeAt, run.leaseUntil, run.createdAt)) }
    override fun get(id: String) = ds.rows("SELECT * FROM $runs WHERE id=?", arrayOf(id)).firstOrNull()?.let(::run)
    override fun claim(now: Long, leaseMillis: Long, limit: Int): List<WorkflowRun> {
        val due = ds.rows("SELECT id FROM $runs WHERE (status='RUNNING' AND lease_until<=?) OR (status IN ('SLEEPING','WAITING') AND wake_at<=?) ORDER BY created_at LIMIT $limit", arrayOf(now, now))
        return due.mapNotNull { r ->
            val won = ds.nativeUpdate("UPDATE $runs SET status='RUNNING', lease_until=? WHERE id=? AND ((status='RUNNING' AND lease_until<=?) OR (status IN ('SLEEPING','WAITING') AND wake_at<=?))", arrayOf(now + leaseMillis, r["id"], now, now)) == 1L
            if (won) get(r["id"] as String) else null
        }
    }
    override fun park(id: String, status: RunStatus, wakeAt: Long, waitEvent: String?) { ds.nativeUpdate("UPDATE $runs SET status=?, wake_at=?, wait_event=?, lease_until=0 WHERE id=?", arrayOf(status.name, wakeAt, waitEvent, id)) }
    override fun finish(id: String, status: RunStatus, result: String?, error: String?) { ds.nativeUpdate("UPDATE $runs SET status=?, result=?, error=?, lease_until=0 WHERE id=?", arrayOf(status.name, result, error?.take(4000), id)) }
    override fun step(runId: String, key: String) = ds.rows("SELECT value FROM $steps WHERE run_id=? AND step_key=?", arrayOf(runId, key)).firstOrNull()?.get("value")?.toString()
    override fun putStep(runId: String, key: String, value: String) {
        if (ds.nativeUpdate("UPDATE $steps SET value=? WHERE run_id=? AND step_key=?", arrayOf(value, runId, key)) == 0L)
            ds.nativeUpdate("INSERT INTO $steps (run_id, step_key, value) VALUES (?, ?, ?)", arrayOf(runId, key, value))
    }
    override fun wake(runId: String, event: String) { ds.nativeUpdate("UPDATE $runs SET wake_at=0 WHERE id=? AND status='WAITING' AND wait_event=?", arrayOf(runId, event)) }
    override fun list(limit: Int) = ds.rows("SELECT * FROM $runs ORDER BY created_at DESC LIMIT $limit").map(::run)
}

/** What a workflow function uses. Everything it does through here is recorded, so after a crash or a restart the function runs again from the top and the finished parts are not repeated. */
class WorkflowContext internal constructor(val runId: String, val name: String, val input: Map<String, Any?>, private val store: WorkflowStore, private val now: () -> Long) {
    /**
     * Runs [block] once and remembers its result. On a replay the remembered result is returned and [block] does not run. Results are JSON values (maps, lists, strings, numbers, booleans),
     * on the first run too, so the code behaves the same either way. A failing step is tried again up to [retries] more times, waiting [backoffMillis] (doubling) between tries.
     */
    @JvmOverloads fun step(name: String, retries: Int = 0, backoffMillis: Long = 200, block: () -> Any?): Any? {
        store.step(runId, "step:$name")?.let { return Json.parse(it) }
        var wait = backoffMillis; var attempt = 0
        while (true) {
            try {
                val value = Json.parse(Json.stringify(block()))
                store.putStep(runId, "step:$name", Json.stringify(value)); return value
            } catch (e: WorkflowSuspended) { throw e } catch (e: Throwable) {
                if (attempt++ >= retries) throw e
                Thread.sleep(wait); wait *= 2
            }
        }
    }

    /** Parks the run for [duration] without holding a thread; it continues after this line. */
    fun sleep(name: String, duration: Duration) {
        val key = "sleep:$name"; val recorded = store.step(runId, key)
        if (recorded == null) { val wake = now() + duration.toMillis(); store.putStep(runId, key, wake.toString()); store.park(runId, RunStatus.SLEEPING, wake, null); throw WorkflowSuspended() }
        if (recorded == "done") return
        val wake = recorded.toLong()
        if (now() >= wake) { store.putStep(runId, key, "done"); return }
        store.park(runId, RunStatus.SLEEPING, wake, null); throw WorkflowSuspended()
    }

    /** Parks the run until [WorkflowEngine.signal] delivers [event] and returns its data; with a [timeout], returns null if nothing came in time. */
    fun waitForEvent(event: String, timeout: Duration? = null): Any? {
        val key = "event:$event"
        store.step(runId, key)?.let { return if (it == "timeout") null else Json.parse(it) }
        store.step(runId, "signal:$event")?.let { store.putStep(runId, key, it); return Json.parse(it) }
        val deadlineKey = "deadline:$event"
        val deadline = store.step(runId, deadlineKey)?.toLong() ?: (if (timeout == null) Long.MAX_VALUE else now() + timeout.toMillis()).also { store.putStep(runId, deadlineKey, it.toString()) }
        if (now() >= deadline) { store.putStep(runId, key, "timeout"); return null }
        store.park(runId, RunStatus.WAITING, deadline, event)
        if (store.step(runId, "signal:$event") != null) store.wake(runId, event)      // the event arrived while we were parking
        throw WorkflowSuspended()
    }
}

class WorkflowOptions {
    var store: WorkflowStore = InMemoryWorkflowStore()
    var pollMillis = 200L
    /** How long a run is reserved for one instance. Steps that take longer than this may be run twice by another instance. */
    var leaseMillis = 60_000L
    var concurrency = 64
    var run = true
    var clock: () -> Long = System::currentTimeMillis
    internal val defs = LinkedHashMap<String, (WorkflowContext) -> Any?>()
    /** Registers a workflow. The function must do the same thing each time it is run from the top: take time, randomness and I/O only inside `step { }`. */
    fun workflow(name: String, body: (WorkflowContext) -> Any?) { defs[name] = body }
}

/**
 * Durable execution: a multi-step process (take payment, wait for approval, ship, wait three days, send a survey) written as ordinary code that survives crashes, deploys and restarts.
 * ```
 * WorkflowModule.forRoot { store = SqlWorkflowStore(ds)
 *     workflow("order") { ctx ->
 *         val payment = ctx.step("charge", retries = 3) { payments.charge(ctx.input["card"]) }
 *         ctx.waitForEvent("approved", timeout = Duration.ofDays(2)) ?: return@workflow "expired"
 *         ctx.step("ship") { shipping.create(payment) }
 *         ctx.sleep("survey-delay", Duration.ofDays(3))
 *         ctx.step("survey") { mail.send(...) }
 *     } }
 * val id = engine.start("order", mapOf("card" to "tok_1")); engine.signal(id, "approved")
 * ```
 */
@Provided
class WorkflowEngine(private val options: WorkflowOptions) : OnApplicationBootstrap, OnShutdown {
    private val log = Logger("Workflow")
    private val running = AtomicBoolean(false)
    private val active = java.util.concurrent.Semaphore(options.concurrency)
    private val exec = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()
    @Volatile private var thread: Thread? = null
    @Volatile private var scheduler: io.kest.core.Supervisor? = null
    private val store get() = options.store
    init { store.init() }

    fun start(name: String, input: Map<String, Any?> = emptyMap(), id: String = UUID.randomUUID().toString()): String {
        require(name in options.defs) { "No workflow named '$name'" }
        store.insert(WorkflowRun(id, name, Json.stringify(input), RunStatus.RUNNING, null, null, 0, null, 0, options.clock()))
        thread?.let { java.util.concurrent.locks.LockSupport.unpark(it) }
        return id
    }

    /** Delivers an event to a run that waits for it (or will wait: it is remembered). */
    fun signal(runId: String, event: String, data: Any? = null) {
        store.putStep(runId, "signal:$event", Json.stringify(data)); store.wake(runId, event)
        thread?.let { java.util.concurrent.locks.LockSupport.unpark(it) }
    }

    fun status(id: String): WorkflowRun? = store.get(id)
    fun runs(limit: Int = 100): List<WorkflowRun> = store.list(limit)
    /** The finished run's result as JSON values; throws [WorkflowFailedException] if it failed. */
    fun result(id: String): Any? = status(id)?.let { if (it.status == RunStatus.FAILED) throw WorkflowFailedException(id, it.error ?: "failed") else it.result?.let(Json::parse) }

    /** Waits (polling) until the run completes or fails. */
    fun await(id: String, timeout: Duration = Duration.ofSeconds(30)): WorkflowRun {
        val end = System.nanoTime() + timeout.toNanos()
        while (true) {
            val r = status(id) ?: throw IllegalArgumentException("No run $id")
            if (r.status == RunStatus.COMPLETED || r.status == RunStatus.FAILED) return r
            if (System.nanoTime() > end) throw WorkflowTimeoutException("Run $id is ${r.status} after $timeout")
            Thread.sleep(20)
        }
    }

    override fun onApplicationBootstrap() { if (options.run) start() }
    override fun onShutdown() { stop() }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        // supervised: a scheduler that fails unexpectedly is started again, so runs that are due keep going
        scheduler = io.kest.core.supervisedThread("workflow-scheduler", maxRestarts = 100, withinSeconds = 60) { ctx ->
            thread = Thread.currentThread()
            while (running.get()) {
                ctx.heartbeat()
                val n = try { tick() } catch (e: InterruptedException) { throw e } catch (e: Throwable) { log.error("The scheduler failed: $e", e); 0 }
                if (n == 0) java.util.concurrent.locks.LockSupport.parkNanos(options.pollMillis * 1_000_000)
            }
        }
    }
    fun stop() { running.set(false); scheduler?.stop(); exec.shutdown(); exec.awaitTermination(2, java.util.concurrent.TimeUnit.SECONDS) }

    /** Claims what can proceed now and runs it on virtual threads; returns how many runs were started. */
    fun tick(): Int {
        val free = active.availablePermits(); if (free == 0) return 0
        val due = store.claim(options.clock(), options.leaseMillis, free)
        for (run in due) { active.acquire(); exec.execute { try { execute(run) } finally { active.release() } } }
        return due.size
    }

    private fun execute(run: WorkflowRun) {
        val def = options.defs[run.name]
        if (def == null) { store.finish(run.id, RunStatus.FAILED, null, "No workflow named '${run.name}' is registered on this instance"); return }
        @Suppress("UNCHECKED_CAST") val ctx = WorkflowContext(run.id, run.name, Json.parseObject(run.input), store, options.clock)
        try { store.finish(run.id, RunStatus.COMPLETED, Json.stringify(def(ctx).let { Json.parse(Json.stringify(it)) }), null) }
        catch (_: WorkflowSuspended) { /* parked by the context */ }
        catch (e: Throwable) { log.error("Workflow ${run.name} ${run.id} failed: $e"); io.kest.core.ErrorHooks.report(e, "workflow", mapOf("workflow" to run.name, "run" to run.id)); store.finish(run.id, RunStatus.FAILED, null, "${e.javaClass.simpleName}: ${e.message}") }
    }
}

@Module(global = true)
class WorkflowModule {
    companion object {
        @JvmStatic fun register(configure: WorkflowOptions.() -> Unit): DynamicModule = forRoot(configure)
        @JvmStatic fun registerAsync(configure: WorkflowOptions.(io.kest.core.Resolver) -> Unit): DynamicModule = forRootAsync(configure)
        @JvmStatic fun forRoot(configure: WorkflowOptions.() -> Unit): DynamicModule {
            val options = WorkflowOptions().apply(configure)
            return DynamicModule(WorkflowModule::class, listOf(ProviderDef(type = WorkflowEngine::class, factory = { WorkflowEngine(options) })))
        }
        /** Workflows that use other providers: `forRootAsync { r -> val pay = r.get(PaymentService::class); workflow("order") { ... } }`. */
        @JvmStatic fun forRootAsync(configure: WorkflowOptions.(Resolver) -> Unit): DynamicModule =
            DynamicModule.async(WorkflowModule::class, listOf(WorkflowEngine::class)) { r -> forRoot { configure(r) } }
    }
}
