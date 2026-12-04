package io.kest.queue

import io.kest.core.*
import java.time.Duration
import java.util.PriorityQueue
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Makes a provider the worker for queue [value]: `@Processor("emails")`. [concurrency] jobs run at once on this instance (each on its own virtual thread); several instances add up. */
@Discoverable
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class Processor(
    val value: String, val concurrency: Int = 1,
    /** At most this many jobs start per [limitPerMillis], across every worker of this queue, on every instance when the store is shared (BullMQ `limiter`). 0 = no limit. */
    val limitMax: Int = 0, val limitPerMillis: Long = 1000,
)

/** Runs for jobs named [value] (`"*"` = any name not claimed by another method). The first parameter is the job data; a `Job` parameter gets the job itself. */
@Discoverable
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Process(val value: String = "*")

class JobOptions @JvmOverloads constructor(
    /** Wait this long before the job may run. */
    val delay: Duration = Duration.ZERO,
    /** Total tries (1 = no retry). */
    val attempts: Int = 1,
    /** Wait before a retry; doubles each time when [exponentialBackoff]. */
    val backoff: Duration = Duration.ZERO,
    val exponentialBackoff: Boolean = false,
    /** Higher runs first among waiting jobs. */
    val priority: Int = 0,
    val jobId: String? = null,
    /** Run again and again on a schedule; see [Repeat]. [add][Queue.add] then returns the repeat key to give to [Queue.removeRepeatable]. */
    val repeat: Repeat? = null,
)

/** How often a repeatable job runs: every so often, or on a cron schedule (`0 0 9 * * MON-FRI`, 5 or 6 fields). */
class Repeat private constructor(val everyMillis: Long, val cron: String?, val zone: String) {
    internal fun nextAfter(millis: Long): Long = if (cron != null) io.kest.schedule.CronSchedule(cron).next(java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.of(zone)))?.toInstant()?.toEpochMilli()
        ?: throw IllegalArgumentException("'$cron' never fires") else millis + everyMillis
    internal fun json() = Json.stringify(mapOf("everyMs" to everyMillis, "cron" to cron, "zone" to zone))
    companion object {
        @JvmStatic fun every(interval: Duration): Repeat { require(!interval.isNegative && !interval.isZero) { "the interval must be positive" }; return Repeat(interval.toMillis(), null, "UTC") }
        @JvmStatic @JvmOverloads fun cron(expression: String, zone: String = "UTC"): Repeat { io.kest.schedule.CronSchedule(expression); return Repeat(0, expression, zone) }
        internal fun parse(json: String): Repeat = Json.parseObject(json).let { Repeat((it["everyMs"] as Number).toLong(), it["cron"] as String?, it["zone"] as String) }
    }
}

/** A job as stored: JSON data, so any store (memory, Redis) can hold it. */
class JobRecord(
    val id: String, val queue: String, val name: String, val dataJson: String,
    val attempts: Int, val backoffMs: Long, val exponential: Boolean, val priority: Int,
    val runAt: Long, val attemptsMade: Int = 0, val seq: Long = 0,
    /** The [Repeat] as JSON and the key that identifies the repeating job, when this job is one occurrence of a repeatable one. */
    val repeat: String? = null, val repeatKey: String? = null,
) {
    fun retry(): JobRecord = JobRecord(id, queue, name, dataJson, attempts, backoffMs, exponential, priority, 0, attemptsMade + 1, seq, repeat, repeatKey)
    fun toJson(): String = Json.stringify(mapOf("id" to id, "queue" to queue, "name" to name, "data" to dataJson, "attempts" to attempts, "backoffMs" to backoffMs,
        "exponential" to exponential, "priority" to priority, "runAt" to runAt, "attemptsMade" to attemptsMade, "seq" to seq, "repeat" to repeat, "repeatKey" to repeatKey))
    companion object {
        fun fromJson(s: String): JobRecord { val m = Json.parseObject(s); return JobRecord(m["id"] as String, m["queue"] as String, m["name"] as String, m["data"] as String,
            (m["attempts"] as Number).toInt(), (m["backoffMs"] as Number).toLong(), m["exponential"] as Boolean, (m["priority"] as Number).toInt(),
            (m["runAt"] as Number).toLong(), (m["attemptsMade"] as Number).toInt(), (m["seq"] as Number).toLong(), m["repeat"] as String?, m["repeatKey"] as String?) }
    }
}

class JobCounts(val waiting: Long, val delayed: Long, val active: Long, val completed: Long, val failed: Long)

/** Where jobs live. Implement it for another backend; the contract is "at-least-once, each job to one worker at a time". */
interface QueueStore {
    fun enqueue(job: JobRecord)
    /** Waits up to [waitMs] for a due job and marks it active; null if none. */
    fun take(queue: String, waitMs: Long): JobRecord?
    fun complete(job: JobRecord)
    /** The try failed but the job will run again: it is no longer active (and not completed). */
    fun release(job: JobRecord)
    /** The job failed for good. */
    fun fail(job: JobRecord, error: String)
    fun counts(queue: String): JobCounts
    fun failed(queue: String): List<Pair<JobRecord, String>>
    fun nextSeq(): Long

    /** Adds the job unless one with the same id was added before; true when it was added. Repeatable jobs use it so that several instances never schedule the same run twice. */
    fun enqueueIfAbsent(job: JobRecord): Boolean { enqueue(job); return true }
    /** How many milliseconds the caller must wait before starting another job of [queue] under "at most [max] per [windowMs]"; 0 = go ahead (and the start is counted). */
    fun acquireRate(queue: String, max: Int, windowMs: Long): Long = 0
    /** Stops a repeatable job: its occurrences already waiting still run, but no new ones are scheduled. */
    fun removeRepeatable(queue: String, key: String) {}
    fun isRepeatableRemoved(queue: String, key: String): Boolean = false
    /** Undoes [removeRepeatable] and forgets the start marker, so adding the same repeatable job again starts it afresh. */
    fun restoreRepeatable(queue: String, key: String) {}
    fun close() {}
}

class InMemoryQueueStore : QueueStore {
    private class Q {
        val wait = PriorityQueue<JobRecord>(compareByDescending<JobRecord> { it.priority }.thenBy { it.seq })
        val delayed = PriorityQueue<JobRecord>(compareBy { it.runAt })
        var active = 0L; var completed = 0L
        val failed = ArrayList<Pair<JobRecord, String>>()
    }
    private val queues = ConcurrentHashMap<String, Q>()
    private val lock = ReentrantLock(); private val changed = lock.newCondition()
    private val seq = AtomicLong()
    private fun q(name: String) = queues.getOrPut(name) { Q() }

    override fun nextSeq() = seq.incrementAndGet()

    private val seen = ConcurrentHashMap.newKeySet<String>()
    override fun enqueueIfAbsent(job: JobRecord): Boolean { if (!seen.add("${job.queue}:${job.id}")) return false; enqueue(job); return true }
    private val removed = ConcurrentHashMap.newKeySet<String>()
    override fun removeRepeatable(queue: String, key: String) { removed += "$queue:$key" }
    override fun isRepeatableRemoved(queue: String, key: String) = "$queue:$key" in removed
    override fun restoreRepeatable(queue: String, key: String) { removed -= "$queue:$key"; seen -= "$queue:rep:$key:start" }
    private class Window(var start: Long, var count: Int)
    private val windows = ConcurrentHashMap<String, Window>()
    override fun acquireRate(queue: String, max: Int, windowMs: Long): Long = windows.computeIfAbsent(queue) { Window(0, 0) }.let { w -> synchronized(w) {
        val now = System.currentTimeMillis()
        if (now - w.start >= windowMs) { w.start = now; w.count = 0 }
        if (w.count < max) { w.count++; 0 } else w.start + windowMs - now
    } }

    override fun enqueue(job: JobRecord) = lock.withLock {
        val q = q(job.queue)
        if (job.runAt > System.currentTimeMillis()) q.delayed.add(job) else q.wait.add(job)
        changed.signalAll()
    }

    override fun take(queue: String, waitMs: Long): JobRecord? = lock.withLock {
        val q = q(queue); val deadline = System.currentTimeMillis() + waitMs
        while (true) {
            val now = System.currentTimeMillis()
            while (q.delayed.peek()?.let { it.runAt <= now } == true) q.wait.add(q.delayed.poll())
            q.wait.poll()?.let { q.active++; return@withLock it }
            val until = minOf(deadline, q.delayed.peek()?.runAt ?: Long.MAX_VALUE) - now
            if (until <= 0) { if (deadline <= now) return@withLock null else continue }
            changed.await(until, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        @Suppress("UNREACHABLE_CODE") null
    }

    override fun complete(job: JobRecord) { lock.withLock { q(job.queue).let { it.active--; it.completed++ } } }
    override fun release(job: JobRecord) { lock.withLock { q(job.queue).active-- } }
    override fun fail(job: JobRecord, error: String) { lock.withLock { q(job.queue).let { it.active--; it.failed += job to error } } }
    override fun counts(queue: String) = lock.withLock { q(queue).let { JobCounts(it.wait.size.toLong(), it.delayed.size.toLong(), it.active, it.completed, it.failed.size.toLong()) } }
    override fun failed(queue: String) = lock.withLock { q(queue).failed.toList() }
}

/** A handle on one named queue. */
class Queue internal constructor(val name: String, private val service: QueueService) {
    /** Adds a job; returns its id. [data] is stored as JSON. */
    @JvmOverloads fun add(jobName: String, data: Any? = null, options: JobOptions = JobOptions()): String = service.add(name, jobName, data, options)
    fun counts(): JobCounts = service.store.counts(name)
    /** Stops the repeatable job whose key [add] returned. */
    fun removeRepeatable(key: String) = service.store.removeRepeatable(name, key)
    fun failedJobs(): List<Pair<JobRecord, String>> = service.store.failed(name)
    fun on(event: String, listener: (JobRecord, Any?) -> Unit) = service.listen(name, event, listener)
}

/** The queue manager, like NestJS `@InjectQueue`: `queues.queue("emails").add("send", mapOf(...))`. Workers start with the application. */
@Provided
class QueueService(private val container: Container, val store: QueueStore, private val codec: () -> io.kest.http.Codec) : OnApplicationBootstrap, OnApplicationShutdown {
    private val log = Logger("Queue")
    private val running = AtomicBoolean(false)
    private val supervisors = java.util.concurrent.CopyOnWriteArrayList<io.kest.core.Supervisor>()
    private val listeners = ConcurrentHashMap<String, CopyOnWriteArrayList<(JobRecord, Any?) -> Unit>>()

    fun queue(name: String) = Queue(name, this)

    internal fun add(queue: String, name: String, data: Any?, o: JobOptions): String {
        val json = if (data == null) "null" else String(codec().encode(data, null))
        if (o.repeat != null) {
            val key = o.jobId ?: "$name:${o.repeat.json()}"
            val at = o.repeat.nextAfter(System.currentTimeMillis())
            if (store.isRepeatableRemoved(queue, key)) store.restoreRepeatable(queue, key)
            // the first occurrence has a fixed id: adding the same repeatable job twice (every instance does at start-up) schedules it once
            store.enqueueIfAbsent(JobRecord("rep:$key:start", queue, name, json, o.attempts.coerceAtLeast(1), o.backoff.toMillis(), o.exponentialBackoff, o.priority, at, 0, store.nextSeq(), o.repeat.json(), key))
            return key
        }
        val id = o.jobId ?: UUID.randomUUID().toString()
        store.enqueue(JobRecord(id, queue, name, json, o.attempts.coerceAtLeast(1), o.backoff.toMillis(), o.exponentialBackoff, o.priority,
            if (o.delay.isZero) 0 else System.currentTimeMillis() + o.delay.toMillis(), 0, store.nextSeq()))
        return id
    }

    internal fun listen(queue: String, event: String, l: (JobRecord, Any?) -> Unit) { listeners.getOrPut("$queue:$event") { CopyOnWriteArrayList() } += l }
    private fun emit(queue: String, event: String, job: JobRecord, payload: Any?) = listeners["$queue:$event"]?.forEach { runCatching { it(job, payload) } }

    override fun onApplicationBootstrap() {
        running.set(true)
        val methods = container.methodsWith<Process>().groupBy { it.owner }
        for ((instance, p, _) in container.classesWith(Processor::class)) {
            val mine = methods[instance::class].orEmpty()
            // each worker runs under a supervisor: an unexpected failure restarts the worker instead of silently ending it
            val supervisor = io.kest.core.Supervisor("queue-${p.value}", maxRestarts = 50, withinSeconds = 60)
            repeat(p.concurrency.coerceAtLeast(1)) { n ->
                supervisor.add(io.kest.core.ChildSpec("worker-$n") { _ -> work(p.value, mine, p.limitMax, p.limitPerMillis) })
            }
            supervisors += supervisor.start()
        }
    }

    private fun work(queue: String, methods: List<BoundMethod<Process>>, limitMax: Int = 0, limitPerMillis: Long = 1000) {
        while (running.get()) {
            // a rate limit is shared by every worker of the queue (and every instance, with a shared store): wait for a slot before taking a job
            if (limitMax > 0) { var wait = store.acquireRate(queue, limitMax, limitPerMillis); while (wait > 0 && running.get()) { Thread.sleep(minOf(wait, 200)); wait = store.acquireRate(queue, limitMax, limitPerMillis) }; if (!running.get()) break }
            val job = try { store.take(queue, 500) } catch (e: Exception) { if (running.get()) { log.error("Taking a job from '$queue' failed: ${e.message}"); Thread.sleep(500) }; continue } ?: continue
            // a repeatable job schedules its next run as soon as this one starts, so a slow run does not push the schedule back; the id makes the run unique across instances
            if (job.repeat != null && job.repeatKey != null && !store.isRepeatableRemoved(queue, job.repeatKey)) {
                val rep = Repeat.parse(job.repeat); val next = rep.nextAfter(maxOf(System.currentTimeMillis(), job.runAt))
                store.enqueueIfAbsent(JobRecord("rep:${job.repeatKey}:$next", queue, job.name, job.dataJson, job.attempts, job.backoffMs, job.exponential, job.priority, next, 0, store.nextSeq(), job.repeat, job.repeatKey))
            } else if (job.repeat != null && job.repeatKey != null) { store.complete(job); continue }
            val m = methods.firstOrNull { it.annotation.value == job.name } ?: methods.firstOrNull { it.annotation.value == "*" }
            if (m == null) { store.fail(job, "No @Process method for job '${job.name}'"); emit(queue, "failed", job, "no processor"); continue }
            try {
                val args = arrayOfNulls<Any?>(m.method.params.size); var dataUsed = false
                m.method.params.forEachIndexed { i, p ->
                    args[i] = when {
                        p.type.classifier == JobRecord::class -> job
                        !dataUsed -> { dataUsed = true; if (job.dataJson == "null" && p.type.isMarkedNullable) null else codec().decode(job.dataJson.toByteArray(), p.type) }
                        else -> null
                    }
                }
                val result = runSuspend { m.invoke(*args) }
                store.complete(job); emit(queue, "completed", job, result)
            } catch (e: Throwable) {
                val cause = if (e is java.lang.reflect.InvocationTargetException) e.cause ?: e else e
                if (job.attemptsMade + 1 < job.attempts) {
                    val delay = if (job.exponential) job.backoffMs shl job.attemptsMade else job.backoffMs
                    val next = job.retry(); store.release(job)
                    store.enqueue(JobRecord(next.id, next.queue, next.name, next.dataJson, next.attempts, next.backoffMs, next.exponential, next.priority,
                        if (delay > 0) System.currentTimeMillis() + delay else 0, next.attemptsMade, store.nextSeq(), next.repeat, next.repeatKey))
                    emit(queue, "retrying", job, cause.message)
                } else { log.error("Job ${job.id} ('${job.name}') failed after ${job.attemptsMade + 1} attempt(s): ${cause.message}"); io.kest.core.ErrorHooks.report(cause, "queue", mapOf("queue" to queue, "job" to job.name, "attempts" to (job.attemptsMade + 1).toString())); store.fail(job, cause.message ?: cause.toString()); emit(queue, "failed", job, cause.message) }
            }
        }
    }

    override fun onApplicationShutdown(signal: String?) { running.set(false); supervisors.forEach { it.stop() }; store.close() }
}

class QueueOptions {
    var store: QueueStore = InMemoryQueueStore()
    /** How many times a subscriber of the [QueueEventBus] is tried again after a failed delivery, and how long it waits in between. */
    var eventBusRetries: Int = 3
    var eventBusRetryDelay: java.time.Duration = java.time.Duration.ofMillis(100)
}

/** NestJS `BullModule.forRoot(...)`. */
@Module(global = true)
class QueueModule {
    companion object {
        @JvmStatic fun register(configure: QueueOptions.() -> Unit): DynamicModule = forRoot(configure)
        @JvmStatic fun register(configure: java.util.function.Consumer<QueueOptions>): DynamicModule = forRoot(configure)
        @JvmStatic fun registerAsync(configure: QueueOptions.(io.kest.core.Resolver) -> Unit): DynamicModule = forRootAsync(configure)
        @JvmStatic fun forRoot(configure: QueueOptions.() -> Unit = {}): DynamicModule {
            val o = QueueOptions().apply(configure)
            return DynamicModule(QueueModule::class, listOf(
                ProviderDef(type = QueueService::class, factory = { r -> QueueService(r.get(Container::class), o.store) { r.get(io.kest.http.Codec::class) } }),
                ProviderDef(type = QueueEventBus::class, factory = { QueueEventBus(o.eventBusRetries, o.eventBusRetryDelay) }),
            ))
        }
        @JvmStatic fun forRootAsync(configure: QueueOptions.(io.kest.core.Resolver) -> Unit): DynamicModule =
            DynamicModule.async(QueueModule::class, listOf(QueueService::class, QueueEventBus::class)) { r -> forRoot { configure(r) } }
        @kotlin.jvm.JvmName("typedAsync")
        inline fun <reified A : Any> forRootAsync(crossinline configure: QueueOptions.(A) -> Unit): DynamicModule = forRootAsync { r -> configure(r.get(A::class)) }
        @JvmStatic fun forRoot(configure: java.util.function.Consumer<QueueOptions>): DynamicModule = forRoot { configure.accept(this) }
    }
}
