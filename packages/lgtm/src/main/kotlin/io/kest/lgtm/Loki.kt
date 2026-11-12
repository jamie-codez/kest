package io.kest.lgtm

import io.kest.core.ConsoleLogger
import io.kest.core.Json
import io.kest.core.LogLevel
import io.kest.core.LogSink
import java.time.Instant

/**
 * Ships logs to Grafana Loki (the "L" of LGTM) through its push API. Each line is one JSON object (`message`, `context`, `trace_id`, `span_id`, `error`) under the labels
 * `service`, `level` and your own [labels] (keep labels few and low-cardinality: a user id is not a label). The trace id lets Grafana jump from a log line to its trace in Tempo.
 * ```
 * Logger.overrideLogger(LokiLogSink("http://loki:3100", labels = mapOf("service" to "shop-api", "env" to "prod")))
 * ```
 * Logging never waits for Loki: lines are batched in the background, and the oldest are dropped if Loki is down ([dropped]). Lines still go to [delegate] (the console by default).
 */
class LokiLogSink @JvmOverloads constructor(
    private val url: String, private val labels: Map<String, String> = mapOf("service" to "kest-app"), private val delegate: LogSink? = ConsoleLogger(),
    private val minLevel: LogLevel = LogLevel.LOG, private val headers: Map<String, String> = emptyMap(),
) : LogSink, AutoCloseable {
    private class Line(val time: Instant, val level: LogLevel, val text: String)
    private val shipper = Shipper<Line>("loki") { batch ->
        val streams = batch.groupBy { it.level }.map { (level, lines) ->
            mapOf("stream" to (labels + ("level" to level.name.lowercase())), "values" to lines.map { listOf((it.time.epochSecond * 1_000_000_000L + it.time.nano).toString(), it.text) })
        }
        Push.json(url.trimEnd('/') + "/loki/api/v1/push", mapOf("streams" to streams), headers)
    }
    val dropped get() = shipper.dropped.get(); val failed get() = shipper.failed.get(); val sent get() = shipper.sent.get()

    override fun write(level: LogLevel, context: String, message: String, error: Throwable?) {
        delegate?.write(level, context, message, error)
        if (level < minLevel) return
        val trace = currentTrace()
        val line = linkedMapOf<String, Any?>("message" to message, "context" to context.ifEmpty { null }, "trace_id" to trace?.first, "span_id" to trace?.second,
            "error" to error?.let { mapOf("type" to it.javaClass.name, "message" to it.message, "stack" to it.stackTraceToString()) }).filterValues { it != null }
        shipper.add(Line(Instant.now(), level, Json.stringify(line)))
    }
    fun flush() = shipper.flush()
    override fun close() = shipper.close()
}

/** Writes to several sinks (the console and Loki, say). */
class CompositeLogSink(private vararg val sinks: LogSink) : LogSink {
    override fun write(level: LogLevel, context: String, message: String, error: Throwable?) { for (s in sinks) s.write(level, context, message, error) }
}
