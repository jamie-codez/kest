package io.kest.schedule

import io.kest.core.*
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Runs the method on a cron schedule: `@Cron("0 30 9 * * MON-FRI")` (second minute hour day-of-month month day-of-week; 5 fields = second 0). */
@Discoverable
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Cron(val value: String, val name: String = "", val timeZone: String = "", val allowOverlap: Boolean = false)

/** Runs the method every [value] milliseconds, starting one interval after startup. */
@Discoverable
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Interval(val value: Long, val name: String = "", val allowOverlap: Boolean = false)

/** Runs the method once, [value] milliseconds after startup. */
@Discoverable
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Timeout(val value: Long, val name: String = "")

/** Common cron expressions, like NestJS `CronExpression`. */
object CronExpression {
    const val EVERY_SECOND = "* * * * * *"
    const val EVERY_5_SECONDS = "*/5 * * * * *"
    const val EVERY_10_SECONDS = "*/10 * * * * *"
    const val EVERY_30_SECONDS = "*/30 * * * * *"
    const val EVERY_MINUTE = "0 * * * * *"
    const val EVERY_5_MINUTES = "0 */5 * * * *"
    const val EVERY_HOUR = "0 0 * * * *"
    const val EVERY_DAY_AT_MIDNIGHT = "0 0 0 * * *"
    const val EVERY_DAY_AT_NOON = "0 0 12 * * *"
    const val EVERY_WEEKDAY_AT_9AM = "0 0 9 * * MON-FRI"
    const val EVERY_WEEK = "0 0 0 * * 0"
    const val EVERY_1ST_DAY_OF_MONTH_AT_MIDNIGHT = "0 0 0 1 * *"
}

/** A parsed cron expression. Supports `*`, `a-b`, `a,b`, `*&#47;n`, `a-b/n`, `?`, month names (JAN) and day names (MON). Sunday is 0 or 7. */
class CronSchedule(expression: String) {
    private val sec: BooleanArray; private val min: BooleanArray; private val hour: BooleanArray
    private val dom: BooleanArray; private val month: BooleanArray; private val dow: BooleanArray
    private val domStar: Boolean; private val dowStar: Boolean

    init {
        val f = expression.trim().split(Regex("\\s+")).let { if (it.size == 5) listOf("0") + it else it }
        require(f.size == 6) { "A cron expression needs 5 or 6 fields, got ${f.size}: '$expression'" }
        sec = field(f[0], 0, 59); min = field(f[1], 0, 59); hour = field(f[2], 0, 23)
        dom = field(f[3], 1, 31); month = field(f[4], 1, 12, MONTHS); dow = field(f[5], 0, 7, DAYS).also { it[0] = it[0] || it[7] }
        domStar = f[3] == "*" || f[3] == "?"; dowStar = f[5] == "*" || f[5] == "?"
    }

    /** The first fire time strictly after [after], or null if none within 8 years. */
    fun next(after: ZonedDateTime): ZonedDateTime? {
        var t = after.withNano(0).plusSeconds(1)
        val limit = after.plusYears(8)
        while (t.isBefore(limit)) {
            if (!month[t.monthValue]) { t = t.plusMonths(1).withDayOfMonth(1).withHour(0).withMinute(0).withSecond(0); continue }
            if (!dayMatches(t)) { t = t.plusDays(1).withHour(0).withMinute(0).withSecond(0); continue }
            if (!hour[t.hour]) { t = t.plusHours(1).withMinute(0).withSecond(0); continue }
            if (!min[t.minute]) { t = t.plusMinutes(1).withSecond(0); continue }
            if (!sec[t.second]) { t = t.plusSeconds(1); continue }
            return t
        }
        return null
    }

    private fun dayMatches(t: ZonedDateTime): Boolean {
        val d = dom[t.dayOfMonth]; val w = dow[t.dayOfWeek.value % 7]
        return if (!domStar && !dowStar) d || w else d && w       // both restricted: either matches (classic cron)
    }

    private fun field(text: String, lo: Int, hi: Int, names: Map<String, Int> = emptyMap()): BooleanArray {
        val out = BooleanArray(maxOf(hi, 7) + 1)
        for (part in text.split(',')) {
            val (range, step) = part.split('/').let { it[0] to (it.getOrNull(1)?.toInt() ?: 1) }
            val (a, b) = when {
                range == "*" || range == "?" -> lo to hi
                '-' in range -> range.split('-').let { num(it[0], names) to num(it[1], names) }
                else -> num(range, names).let { it to if (part.contains('/')) hi else it }
            }
            require(a in lo..hi && b in lo..hi && a <= b && step > 0) { "Invalid cron field '$text'" }
            var v = a; while (v <= b) { out[v] = true; v += step }
        }
        return out
    }

    private fun num(s: String, names: Map<String, Int>) = names[s.uppercase()] ?: s.toIntOrNull() ?: throw IllegalArgumentException("Invalid cron value '$s'")

    companion object {
        private val MONTHS = listOf("JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC").withIndex().associate { it.value to it.index + 1 }
        private val DAYS = listOf("SUN", "MON", "TUE", "WED", "THU", "FRI", "SAT").withIndex().associate { it.value to it.index }
    }
}

/**
 * NestJS `SchedulerRegistry`: runs the discovered `@Cron` / `@Interval` / `@Timeout` methods once the application has started,
 * and lets you add, stop and remove jobs at runtime. Jobs run on virtual threads; a failing run is logged and the job continues.
 */
@io.kest.core.Provided
class SchedulerRegistry(private val container: Container) : OnApplicationBootstrap, OnApplicationShutdown {
    private val log = Logger("Scheduler")
    private val pool = ScheduledThreadPoolExecutor(1) { r -> Thread(r, "kest-scheduler").apply { isDaemon = true } }.apply { removeOnCancelPolicy = true }
    private class Job(val kind: String, var future: ScheduledFuture<*>?, val body: suspend () -> Unit, val overlap: Boolean, val running: AtomicBoolean = AtomicBoolean(false))
    private val jobs = ConcurrentHashMap<String, Job>()

    override fun onApplicationBootstrap() {
        for (b in container.methodsWith<Cron>()) addCron(b.annotation.name.ifEmpty { "${b.owner.simpleName}.${b.method.name}" }, b.annotation.value,
            b.annotation.timeZone.ifEmpty { null }?.let(ZoneId::of) ?: ZoneId.systemDefault(), b.annotation.allowOverlap) { b.invoke() }
        for (b in container.methodsWith<Interval>()) addInterval(b.annotation.name.ifEmpty { "${b.owner.simpleName}.${b.method.name}" }, b.annotation.value, b.annotation.allowOverlap) { b.invoke() }
        for (b in container.methodsWith<Timeout>()) addTimeout(b.annotation.name.ifEmpty { "${b.owner.simpleName}.${b.method.name}" }, b.annotation.value) { b.invoke() }
    }

    override fun onApplicationShutdown(signal: String?) { pool.shutdownNow() }

    @JvmOverloads
    fun addCron(name: String, expression: String, zone: ZoneId = ZoneId.systemDefault(), allowOverlap: Boolean = false, body: suspend () -> Unit) {
        val schedule = CronSchedule(expression)
        val job = register(name, Job("cron", null, body, allowOverlap))
        // Each fire is armed from the boundary it was scheduled for, not from the wall clock. A wake-up a fraction early
        // (the delay is not exact) would otherwise see the same boundary still ahead and fire it again. A late wake-up
        // skips the fires it missed, as before.
        fun arm(after: ZonedDateTime) {
            val next = schedule.next(after) ?: return
            val delay = java.time.Duration.between(ZonedDateTime.now(zone), next).toNanos().coerceAtLeast(0)
            job.future = pool.schedule({
                if (jobs[name] === job) {
                    run(name, job)
                    val fired = ZonedDateTime.now(zone)
                    arm(if (fired.isAfter(next)) fired else next)
                }
            }, delay, TimeUnit.NANOSECONDS)
        }
        arm(ZonedDateTime.now(zone))
    }

    @JvmOverloads
    fun addInterval(name: String, millis: Long, allowOverlap: Boolean = false, body: suspend () -> Unit) {
        val job = register(name, Job("interval", null, body, allowOverlap))
        job.future = pool.scheduleAtFixedRate({ run(name, job) }, millis, millis, TimeUnit.MILLISECONDS)
    }

    fun addTimeout(name: String, millis: Long, body: suspend () -> Unit) {
        val job = register(name, Job("timeout", null, body, true))
        job.future = pool.schedule({ run(name, job); jobs.remove(name, job) }, millis, TimeUnit.MILLISECONDS)
    }

    fun delete(name: String): Boolean = jobs.remove(name)?.also { it.future?.cancel(false) } != null
    fun jobNames(kind: String? = null): List<String> = jobs.filterValues { kind == null || it.kind == kind }.keys.sorted()
    fun has(name: String) = jobs.containsKey(name)

    private fun register(name: String, job: Job): Job {
        require(jobs.putIfAbsent(name, job) == null) { "A job named '$name' already exists" }
        return job
    }

    private fun run(name: String, job: Job) {
        if (!job.overlap && !job.running.compareAndSet(false, true)) { log.warn("Skipping '$name': the previous run is still going"); return }
        Threads.start {
            try { runSuspend { job.body() } } catch (e: Throwable) { log.error("Job '$name' failed: ${e.message}", e); io.kest.core.ErrorHooks.report(e, "schedule", mapOf("job" to name)) } finally { job.running.set(false) }
        }
    }
}

/** NestJS `ScheduleModule.forRoot()`. */
@Module(global = true)
class ScheduleModule {
    companion object {
        @JvmStatic fun register(): DynamicModule = forRoot()
        @JvmStatic fun forRoot(): DynamicModule =
            DynamicModule(ScheduleModule::class, listOf(ProviderDef(type = SchedulerRegistry::class, factory = { r -> SchedulerRegistry(r.get(Container::class)) })))
    }
}
