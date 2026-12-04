package io.kest.metrics

import io.kest.core.AspectWrapper
import io.kest.core.DynamicModule
import io.kest.core.MethodAspect
import io.kest.core.MethodCall
import io.kest.core.Module
import io.kest.core.ProviderDef
import io.kest.http.HttpConfig
import io.kest.http.HttpMethod
import io.kest.http.HttpRequest
import io.kest.http.HttpResponse
import io.kest.http.Middleware
import java.lang.management.ManagementFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.DoubleAdder
import java.util.concurrent.atomic.LongAdder

/**
 * Everything here is safe to call from any number of threads at once: updates use lock-free adders, so a hot path pays a few nanoseconds and never blocks.
 * (That is the point of running on the JVM: handlers on many threads share one registry with no coordination.)
 */
sealed class Metric(val name: String, val help: String, val labelNames: List<String>) {
    abstract val type: String
    internal abstract fun write(sb: StringBuilder)
    /** The current values as data, for exporters that push (OTLP) instead of being scraped. */
    internal abstract fun points(): List<MetricPoint>
    protected fun labelMap(values: List<String>): Map<String, String> = labelNames.indices.associate { labelNames[it] to values[it] }
    protected fun labels(values: List<String>, extra: String = ""): String {
        val parts = labelNames.indices.map { "${labelNames[it]}=\"${escape(values[it])}\"" } + (if (extra.isEmpty()) emptyList() else listOf(extra))
        return if (parts.isEmpty()) "" else parts.joinToString(",", "{", "}")
    }
    protected fun header(sb: StringBuilder) { sb.append("# HELP ").append(name).append(' ').append(help.replace("\n", " ")).append('\n').append("# TYPE ").append(name).append(' ').append(type).append('\n') }
    internal fun num(d: Double) = if (d == Math.rint(d) && Math.abs(d) < 1e15) d.toLong().toString() else d.toString()
    private fun escape(v: String) = v.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
}

/** One time series: its labels and value; a histogram also has [count], [sum] and cumulative-free [bucketCounts] (one count per bucket, the last is the overflow). */
class MetricPoint(val labels: Map<String, String>, val value: Double = 0.0, val count: Long = 0, val sum: Double = 0.0, val bounds: List<Double> = emptyList(), val bucketCounts: List<Long> = emptyList())

/** A metric with all its current series (see [MetricsRegistry.snapshot]). [type] is `counter`, `gauge` or `histogram`. */
class MetricSnapshot(val name: String, val help: String, val type: String, val points: List<MetricPoint>)

class Counter internal constructor(name: String, help: String, labelNames: List<String>) : Metric(name, help, labelNames) {
    override val type get() = "counter"
    private val series = ConcurrentHashMap<List<String>, DoubleAdder>()
    private fun at(v: List<String>): DoubleAdder { require(v.size == labelNames.size) { "$name takes labels $labelNames" }; return series.computeIfAbsent(v) { DoubleAdder() } }
    fun inc(amount: Double, vararg labelValues: String) { require(amount >= 0) { "a counter only goes up" }; at(labelValues.toList()).add(amount) }
    fun inc(vararg labelValues: String) = inc(1.0, *labelValues)
    fun inc() = inc(1.0)
    fun value(vararg labelValues: String): Double = series[labelValues.toList()]?.sum() ?: 0.0
    override fun write(sb: StringBuilder) { header(sb); series.forEach { (l, v) -> sb.append(name).append(labels(l)).append(' ').append(num(v.sum())).append('\n') } }
    override fun points() = series.map { (l, v) -> MetricPoint(labelMap(l), v.sum()) }
}

class Gauge internal constructor(name: String, help: String, labelNames: List<String>) : Metric(name, help, labelNames) {
    override val type get() = "gauge"
    private val series = ConcurrentHashMap<List<String>, java.util.concurrent.atomic.AtomicReference<Double>>()
    private fun at(v: List<String>) = series.computeIfAbsent(v) { java.util.concurrent.atomic.AtomicReference(0.0) }
    fun set(value: Double, vararg labelValues: String) { at(labelValues.toList()).set(value) }
    fun inc(amount: Double, vararg labelValues: String) { at(labelValues.toList()).updateAndGet { it + amount } }
    fun inc() = inc(1.0)
    fun dec(amount: Double, vararg labelValues: String) = inc(-amount, *labelValues)
    fun dec() = inc(-1.0)
    fun value(vararg labelValues: String): Double = series[labelValues.toList()]?.get() ?: 0.0
    override fun write(sb: StringBuilder) { header(sb); series.forEach { (l, v) -> sb.append(name).append(labels(l)).append(' ').append(num(v.get())).append('\n') } }
    override fun points() = series.map { (l, v) -> MetricPoint(labelMap(l), v.get()) }
}

/** Buckets are upper bounds in the unit you observe (seconds for durations). */
class Histogram internal constructor(name: String, help: String, labelNames: List<String>, val buckets: DoubleArray) : Metric(name, help, labelNames) {
    override val type get() = "histogram"
    private class Series(n: Int) { val counts = Array(n + 1) { LongAdder() }; val sum = DoubleAdder(); val count = LongAdder() }
    private val series = ConcurrentHashMap<List<String>, Series>()
    fun observe(value: Double, vararg labelValues: String) {
        require(labelValues.size == labelNames.size) { "$name takes labels $labelNames" }
        val s = series.computeIfAbsent(labelValues.toList()) { Series(buckets.size) }
        var i = buckets.indexOfFirst { value <= it }; if (i < 0) i = buckets.size
        s.counts[i].increment(); s.sum.add(value); s.count.increment()
    }
    fun count(vararg labelValues: String): Long = series[labelValues.toList()]?.count?.sum() ?: 0
    fun sum(vararg labelValues: String): Double = series[labelValues.toList()]?.sum?.sum() ?: 0.0
    override fun points() = series.map { (l, s) -> MetricPoint(labelMap(l), count = s.count.sum(), sum = s.sum.sum(), bounds = buckets.toList(), bucketCounts = s.counts.map { it.sum() }) }
    /** Times [block] in seconds. */
    inline fun <R> time(vararg labelValues: String, block: () -> R): R { val t = System.nanoTime(); try { return block() } finally { observe((System.nanoTime() - t) / 1e9, *labelValues) } }
    override fun write(sb: StringBuilder) {
        header(sb)
        series.forEach { (l, s) ->
            var cumulative = 0L
            for (i in buckets.indices) { cumulative += s.counts[i].sum(); sb.append(name).append("_bucket").append(labels(l, "le=\"${num(buckets[i])}\"")).append(' ').append(cumulative).append('\n') }
            cumulative += s.counts[buckets.size].sum()
            sb.append(name).append("_bucket").append(labels(l, "le=\"+Inf\"")).append(' ').append(cumulative).append('\n')
            sb.append(name).append("_sum").append(labels(l)).append(' ').append(num(s.sum.sum())).append('\n')
            sb.append(name).append("_count").append(labels(l)).append(' ').append(s.count.sum()).append('\n')
        }
    }
}

/** A gauge whose value is read when the metrics are scraped (queue depth, pool size, cache entries). */
class CallbackGauge internal constructor(name: String, help: String, private val read: () -> Double) : Metric(name, help, emptyList()) {
    override val type get() = "gauge"
    override fun write(sb: StringBuilder) { header(sb); sb.append(name).append(' ').append(num(runCatching(read).getOrDefault(Double.NaN))).append('\n') }
    override fun points() = listOf(MetricPoint(emptyMap(), runCatching(read).getOrDefault(Double.NaN)))
}

/** A metric family computed fresh on every scrape, with labels. */
class Collector(name: String, help: String, labelNames: List<String>, override val type: String, private val read: () -> Map<List<String>, Double>) : Metric(name, help, labelNames) {
    override fun write(sb: StringBuilder) { header(sb); read().forEach { (l, v) -> sb.append(name).append(labels(l)).append(' ').append(num(v)).append('\n') } }
    override fun points() = read().map { (l, v) -> MetricPoint(labelMap(l), v) }
}

class MetricsRegistry {
    private val metrics = java.util.concurrent.ConcurrentSkipListMap<String, Metric>()

    @Suppress("UNCHECKED_CAST")
    private fun <M : Metric> register(name: String, make: () -> M, check: (Metric) -> Boolean): M {
        require(Regex("[a-zA-Z_:][a-zA-Z0-9_:]*").matches(name)) { "'$name' is not a valid metric name" }
        val m = metrics.computeIfAbsent(name) { make() }
        if (!check(m)) throw IllegalArgumentException("'$name' is already registered as a different kind of metric")
        return m as M
    }

    /** Asking for the same name twice gives the same metric, so call sites need not share a variable. */
    fun counter(name: String, help: String = name, vararg labelNames: String): Counter = register(name, { Counter(name, help, labelNames.toList()) }) { it is Counter }
    fun gauge(name: String, help: String = name, vararg labelNames: String): Gauge = register(name, { Gauge(name, help, labelNames.toList()) }) { it is Gauge }
    fun histogram(name: String, help: String = name, buckets: DoubleArray = DEFAULT_BUCKETS, vararg labelNames: String): Histogram = register(name, { Histogram(name, help, labelNames.toList(), buckets) }) { it is Histogram }
    fun gauge(name: String, help: String, read: () -> Double): CallbackGauge = register(name, { CallbackGauge(name, help, read) }) { it is CallbackGauge }
    fun collector(name: String, help: String, type: String, labelNames: List<String>, read: () -> Map<List<String>, Double>) = register(name, { Collector(name, help, labelNames, type, read) }) { it is Collector }

    /** Every metric with its current series, as data (for exporters that push, such as OTLP). */
    fun snapshot(): List<MetricSnapshot> = metrics.values.map { MetricSnapshot(it.name, it.help, it.type, it.points()) }

    /** The Prometheus text exposition format, version 0.0.4. */
    fun expose(): String = StringBuilder().also { sb -> metrics.values.forEach { it.write(sb) } }.toString()

    /** Registers the standard JVM and process metrics. */
    fun jvm(): MetricsRegistry {
        val mem = ManagementFactory.getMemoryMXBean(); val rt = ManagementFactory.getRuntimeMXBean(); val th = ManagementFactory.getThreadMXBean(); val os = ManagementFactory.getOperatingSystemMXBean()
        collector("jvm_memory_used_bytes", "Memory in use", "gauge", listOf("area")) { mapOf(listOf("heap") to mem.heapMemoryUsage.used.toDouble(), listOf("nonheap") to mem.nonHeapMemoryUsage.used.toDouble()) }
        collector("jvm_memory_max_bytes", "Memory limit (-1: none)", "gauge", listOf("area")) { mapOf(listOf("heap") to mem.heapMemoryUsage.max.toDouble(), listOf("nonheap") to mem.nonHeapMemoryUsage.max.toDouble()) }
        gauge("jvm_threads_live", "Live threads") { th.threadCount.toDouble() }
        gauge("jvm_threads_peak", "Peak live threads") { th.peakThreadCount.toDouble() }
        collector("jvm_gc_collections_total", "Garbage collections", "counter", listOf("gc")) { ManagementFactory.getGarbageCollectorMXBeans().associate { listOf(it.name) to it.collectionCount.toDouble() } }
        collector("jvm_gc_pause_seconds_total", "Time spent collecting garbage", "counter", listOf("gc")) { ManagementFactory.getGarbageCollectorMXBeans().associate { listOf(it.name) to it.collectionTime / 1000.0 } }
        gauge("jvm_classes_loaded", "Loaded classes") { ManagementFactory.getClassLoadingMXBean().loadedClassCount.toDouble() }
        gauge("process_uptime_seconds", "Uptime") { rt.uptime / 1000.0 }
        gauge("system_cpu_count", "Processors available") { os.availableProcessors.toDouble() }
        gauge("system_load_average", "One-minute load average") { os.systemLoadAverage }
        (os as? com.sun.management.OperatingSystemMXBean)?.let { x -> gauge("process_cpu_usage", "Recent CPU use of this process, 0 to 1") { x.processCpuLoad } }
        return this
    }

    companion object {
        @JvmField val DEFAULT_BUCKETS = doubleArrayOf(0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.5, 5.0, 10.0)
        /** The registry `@Timed` and `@Counted` use when no module provides one. */
        @JvmStatic val default = MetricsRegistry()
    }
}

// ---------------------------------------------------------------- HTTP

/**
 * Counts and times every request: `http_requests_total{method,route,status}`, `http_request_duration_seconds{method,route}` and `http_requests_in_flight`.
 * `route` is the path with ids folded to `{id}` (numbers, UUIDs and long hex strings), so the label stays small however many records you have.
 */
class HttpMetricsMiddleware(private val registry: MetricsRegistry, private val ignore: Set<String> = setOf("/metrics")) : Middleware {
    private val total = registry.counter("http_requests_total", "HTTP requests", "method", "route", "status")
    private val duration = registry.histogram("http_request_duration_seconds", "HTTP request duration", labelNames = arrayOf("method", "route"))
    private val inFlight = registry.gauge("http_requests_in_flight", "Requests being handled")
    override suspend fun handle(request: HttpRequest, next: suspend (HttpRequest) -> HttpResponse): HttpResponse {
        if (request.path in ignore) return next(request)
        val route = normalize(request.path); val method = request.method.name
        inFlight.inc(); val t = System.nanoTime()
        var status = 500
        try { return next(request).also { status = it.status } }
        finally { inFlight.dec(); duration.observe((System.nanoTime() - t) / 1e9, method, route); total.inc(1.0, method, route, status.toString()) }
    }
    companion object {
        private val id = Regex("^(\\d+|[0-9a-fA-F]{8}-[0-9a-fA-F-]{27}|[0-9a-fA-F]{16,})$")
        fun normalize(path: String) = path.split('/').joinToString("/") { if (id.matches(it)) "{id}" else it }.ifEmpty { "/" }
    }
}

/**
 * Serves `GET /metrics` in Prometheus format and measures every request.
 * `container.http(adapter) { useMetrics(registry) }`; `jvm = true` adds the JVM and process metrics. The endpoint skips the global guards so a scraper needs no token.
 */
@JvmOverloads
fun HttpConfig.useMetrics(registry: MetricsRegistry = MetricsRegistry.default, path: String = "/metrics", jvm: Boolean = true) {
    if (jvm) registry.jvm()
    useMiddleware(HttpMetricsMiddleware(registry, setOf(path)), nonBlocking = true)
    mount(HttpMethod.GET, path) { HttpResponse(200, mapOf("content-type" to "text/plain; version=0.0.4; charset=utf-8", "cache-control" to "no-store"), registry.expose().toByteArray()) }
}

// ---------------------------------------------------------------- method decorators

/**
 * Times the method into the histogram [name] (seconds) with the label `outcome` = `ok` or `error`, and counts it. `@Timed("checkout_seconds") open fun checkout(...)`.
 * The class and method must be `open`, like every method decorator.
 */
@MethodAspect(TimedAspect::class)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class Timed(val name: String = "method_duration_seconds", val help: String = "")

class TimedAspect @JvmOverloads constructor(private val registry: MetricsRegistry = MetricsRegistry.default) : AspectWrapper {
    override fun around(annotation: Annotation, call: MethodCall): Any? {
        val a = annotation as Timed
        val h = registry.histogram(a.name, a.help.ifEmpty { "Duration of ${call.className}.${call.method}" }, labelNames = arrayOf("class", "method", "outcome"))
        val t = System.nanoTime()
        var outcome = "ok"
        try { return call.proceed() } catch (e: Throwable) { outcome = "error"; throw e }
        finally { h.observe((System.nanoTime() - t) / 1e9, call.className, call.method, outcome) }
    }
}

/** Counts calls into the counter [name] with the labels `class`, `method` and `outcome`. */
@MethodAspect(CountedAspect::class)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class Counted(val name: String = "method_calls_total", val help: String = "")

class CountedAspect @JvmOverloads constructor(private val registry: MetricsRegistry = MetricsRegistry.default) : AspectWrapper {
    override fun around(annotation: Annotation, call: MethodCall): Any? {
        val a = annotation as Counted
        val c = registry.counter(a.name, a.help.ifEmpty { "Calls of ${call.className}.${call.method}" }, "class", "method", "outcome")
        try { return call.proceed().also { c.inc(1.0, call.className, call.method, "ok") } } catch (e: Throwable) { c.inc(1.0, call.className, call.method, "error"); throw e }
    }
}

/** `Kest.run<AppModule> { import(MetricsModule.forRoot { jvm = true }) }` makes [MetricsRegistry] injectable and points `@Timed` / `@Counted` at it. */
@Module(global = true)
class MetricsModule {
    class Options { var jvm = true; var registry: MetricsRegistry = MetricsRegistry() }
    companion object {
        @JvmStatic fun register(configure: Options.() -> Unit): DynamicModule = forRoot(configure)
        @JvmStatic fun registerAsync(configure: Options.(io.kest.core.Resolver) -> Unit): DynamicModule = forRootAsync(configure)
        @JvmStatic fun forRootAsync(configure: Options.(io.kest.core.Resolver) -> Unit): DynamicModule =
            DynamicModule.async(MetricsModule::class, listOf(MetricsRegistry::class, TimedAspect::class, CountedAspect::class)) { r -> forRoot { configure(r) } }
        @kotlin.jvm.JvmName("typedAsync")
        inline fun <reified A : Any> forRootAsync(crossinline configure: Options.(A) -> Unit): DynamicModule = forRootAsync { r -> configure(r.get(A::class)) }

        @JvmStatic fun forRoot(configure: Options.() -> Unit = {}): DynamicModule {
            val o = Options().apply(configure); if (o.jvm) o.registry.jvm()
            return DynamicModule(MetricsModule::class, listOf(
                ProviderDef(type = MetricsRegistry::class, factory = { o.registry }),
                ProviderDef(type = TimedAspect::class, factory = { TimedAspect(o.registry) }),
                ProviderDef(type = CountedAspect::class, factory = { CountedAspect(o.registry) }),
            ))
        }
    }
}
