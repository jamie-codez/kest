package io.kest.lgtm

import io.kest.core.LogLevel
import io.kest.core.LogSink
import io.kest.core.ConsoleLogger
import io.kest.metrics.MetricsRegistry
import java.time.Duration
import java.time.Instant

private fun kv(k: String, v: Any?): Map<String, Any?> = mapOf("key" to k, "value" to when (v) { is Boolean -> mapOf("boolValue" to v); is Int, is Long -> mapOf("intValue" to v.toString()); is Double -> mapOf("doubleValue" to v); else -> mapOf("stringValue" to v.toString()) })
private fun resource(service: String, environment: String?, version: String?, extra: Map<String, String>) =
    mapOf("attributes" to (listOf(kv("service.name", service)) + listOfNotNull(environment?.let { kv("deployment.environment", it) }, version?.let { kv("service.version", it) }) + extra.map { kv(it.key, it.value) }))
private fun nanos(i: Instant) = (i.epochSecond * 1_000_000_000L + i.nano).toString()      // OTLP JSON writes 64-bit integers as strings

/**
 * Pushes a [MetricsRegistry] to an OpenTelemetry collector (or Prometheus with `--enable-feature=otlp-write-receiver`, Mimir, Grafana Cloud, Datadog...) over OTLP/HTTP with JSON.
 * Counters are sent as cumulative monotonic sums, gauges as gauges, histograms as explicit-bucket histograms, so rates computed by the backend match what a Prometheus scrape gives.
 * `endpoint` is the collector's base URL (`http://collector:4318`); the exporter adds `/v1/metrics`. Use it INSTEAD of scraping `/metrics`, for short-lived jobs or where scraping is not possible.
 */
class OtlpMetricsExporter @JvmOverloads constructor(
    private val registry: MetricsRegistry, private val endpoint: String, private val serviceName: String, private val environment: String? = null, private val version: String? = null,
    private val interval: Duration = Duration.ofSeconds(15), private val headers: Map<String, String> = emptyMap(), private val path: String = "/v1/metrics",
) : AutoCloseable {
    private val start = Instant.now()
    @Volatile private var running = true
    private val worker = Thread({ while (running) { try { Thread.sleep(interval.toMillis()) } catch (_: InterruptedException) { break }; try { export() } catch (_: Exception) { failures++ } } }, "kest-otlp-metrics").also { it.isDaemon = true }
    @Volatile var failures = 0L; private set

    /** Starts exporting every [interval]. */
    fun start(): OtlpMetricsExporter { worker.start(); return this }

    /** The OTLP JSON document for the current values (what [export] sends). */
    fun payload(): Map<String, Any?> {
        val now = Instant.now()
        val metrics = registry.snapshot().mapNotNull { m ->
            fun attrs(p: io.kest.metrics.MetricPoint) = p.labels.map { kv(it.key, it.value) }
            val times = mapOf("startTimeUnixNano" to nanos(start), "timeUnixNano" to nanos(now))
            val base = mutableMapOf<String, Any?>("name" to m.name, "description" to m.help)
            when (m.type) {
                "counter" -> base["sum"] = mapOf("aggregationTemporality" to 2, "isMonotonic" to true, "dataPoints" to m.points.map { times + mapOf("attributes" to attrs(it), "asDouble" to it.value) })
                "histogram" -> base["histogram"] = mapOf("aggregationTemporality" to 2, "dataPoints" to m.points.map { times + mapOf("attributes" to attrs(it), "count" to it.count.toString(), "sum" to it.sum, "explicitBounds" to it.bounds, "bucketCounts" to it.bucketCounts.map { c -> c.toString() }) })
                else -> { val pts = m.points.filter { !it.value.isNaN() }; if (pts.isEmpty()) return@mapNotNull null; base["gauge"] = mapOf("dataPoints" to pts.map { times + mapOf("attributes" to attrs(it), "asDouble" to it.value) }) }
            }
            base
        }
        return mapOf("resourceMetrics" to listOf(mapOf("resource" to resource(serviceName, environment, version, emptyMap()), "scopeMetrics" to listOf(mapOf("scope" to mapOf("name" to "io.kest"), "metrics" to metrics)))))
    }

    /** Sends the current values now. Throws when the collector does not accept them. */
    fun export() = Push.json(endpoint.trimEnd('/') + path, payload(), headers)
    override fun close() { running = false; worker.interrupt(); try { export() } catch (_: Exception) {} }
}

internal fun currentTrace(): Pair<String, String>? = io.opentelemetry.api.trace.Span.current().spanContext.takeIf { it.isValid }?.let { it.traceId to it.spanId }

/**
 * A log sink that ships every log line to an OpenTelemetry collector over OTLP/HTTP (`/v1/logs`), with the trace and span id of the request that wrote it,
 * so a trace in Tempo links to its log lines. Lines still go to [delegate] (the console by default).
 * ```
 * Logger.overrideLogger(OtlpLogSink("http://collector:4318", "shop-api"))
 * ```
 * Grafana Loki accepts the same format at `http://loki:3100/otlp`.
 */
class OtlpLogSink @JvmOverloads constructor(
    private val endpoint: String, private val serviceName: String, private val environment: String? = null, private val version: String? = null,
    private val delegate: LogSink? = ConsoleLogger(), private val headers: Map<String, String> = emptyMap(), private val minLevel: LogLevel = LogLevel.LOG, private val path: String = "/v1/logs",
) : LogSink, AutoCloseable {
    private class Rec(val time: Instant, val level: LogLevel, val context: String, val message: String, val error: Throwable?, val trace: Pair<String, String>?)
    private val shipper = Shipper<Rec>("otlp-logs") { batch -> Push.json(endpoint.trimEnd('/') + path, document(batch), headers) }
    val dropped get() = shipper.dropped.get(); val failed get() = shipper.failed.get()

    override fun write(level: LogLevel, context: String, message: String, error: Throwable?) {
        delegate?.write(level, context, message, error)
        if (level >= minLevel) shipper.add(Rec(Instant.now(), level, context, message, error, currentTrace()))
    }
    private fun severity(l: LogLevel) = when (l) { LogLevel.VERBOSE -> 1 to "TRACE"; LogLevel.DEBUG -> 5 to "DEBUG"; LogLevel.LOG -> 9 to "INFO"; LogLevel.WARN -> 13 to "WARN"; LogLevel.ERROR -> 17 to "ERROR"; LogLevel.FATAL -> 21 to "FATAL" }
    private fun record(r: Rec): Map<String, Any?> {
        val (num, text) = severity(r.level)
        val attrs = listOfNotNull(if (r.context.isNotEmpty()) kv("logger", r.context) else null, r.error?.let { kv("exception.type", it.javaClass.name) },
            r.error?.let { kv("exception.message", it.message ?: "") }, r.error?.let { kv("exception.stacktrace", it.stackTraceToString()) })
        val m = linkedMapOf<String, Any?>("timeUnixNano" to nanos(r.time), "severityNumber" to num, "severityText" to text, "body" to mapOf("stringValue" to r.message), "attributes" to attrs)
        r.trace?.let { (t, sp) -> m["traceId"] = t; m["spanId"] = sp }
        return m
    }
    private fun document(batch: List<Rec>): Map<String, Any?> {
        val scope = mapOf("scope" to mapOf("name" to "io.kest"), "logRecords" to batch.map(::record))
        return mapOf("resourceLogs" to listOf(mapOf("resource" to resource(serviceName, environment, version, emptyMap()), "scopeLogs" to listOf(scope))))
    }
    fun flush() = shipper.flush()
    override fun close() = shipper.close()
}
