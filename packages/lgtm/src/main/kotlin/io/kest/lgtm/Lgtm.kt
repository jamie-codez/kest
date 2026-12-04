package io.kest.lgtm

import io.kest.core.*
import io.kest.http.HttpConfig
import io.kest.metrics.MetricsRegistry
import io.kest.metrics.useMetrics
import io.kest.opentelemetry.Tracing
import io.kest.opentelemetry.TracedAspect
import io.kest.opentelemetry.useTracing

class LgtmOptions {
    var serviceName = "kest-app"
    var environment: String? = null
    var version: String? = null
    /** Loki's base URL (`http://loki:3100`): log lines are pushed there. Blank: logs are not shipped. */
    var lokiUrl: String = ""
    /** Tempo's (or any collector's) OTLP/gRPC endpoint (`http://tempo:4317`): spans are exported there. Blank: spans are created but not exported. */
    var tempoEndpoint: String = ""
    /** An OTLP/HTTP base URL (`http://collector:4318`) to PUSH metrics to, instead of letting Prometheus scrape `/metrics`. Blank: no push. */
    var otlpMetricsEndpoint: String = ""
    var metricsPushInterval: java.time.Duration = java.time.Duration.ofSeconds(15)
    var minLogLevel: LogLevel = LogLevel.LOG
    /** Fraction of new traces kept (0..1). */
    var sampleRatio = 1.0
    /** Extra Loki labels. Keep them few: every distinct value makes a new stream. */
    var lokiLabels: Map<String, String> = emptyMap()
    var registry: MetricsRegistry = MetricsRegistry.default
}

/** Owns what the module started, so the application can flush and stop it (the container closes it on shutdown). */
@Provided
class LgtmService internal constructor(val options: LgtmOptions, val loki: LokiLogSink?, val metricsExporter: OtlpMetricsExporter?, val tracing: Tracing) : AutoCloseable {
    /** Sends everything waiting (logs, metrics) now, e.g. before a short-lived job exits. */
    fun flush() { loki?.flush(); try { metricsExporter?.export() } catch (_: Exception) {} }
    override fun close() { loki?.close(); metricsExporter?.close(); tracing.close() }
}

/**
 * The Grafana LGTM stack in one module: **L**oki (logs), **G**rafana (dashboards, see [LgtmStack]), **T**empo (traces), **M**imir or Prometheus (metrics).
 * ```
 * Kest.run<AppModule> {
 *     import(LgtmModule.forRoot {
 *         serviceName = "shop-api"; environment = "production"; version = "1.4.2"
 *         lokiUrl = "http://loki:3100"
 *         tempoEndpoint = "http://tempo:4317"
 *     })
 * }
 * app.http(adapter) { useLgtm() }          // /metrics for Prometheus, a span for every request, logs with their trace id
 * ```
 */
@Module(global = true)
class LgtmModule {
    companion object {
        @JvmStatic fun register(configure: LgtmOptions.() -> Unit = {}): DynamicModule = forRoot(configure)
        @JvmStatic fun forRootAsync(configure: LgtmOptions.(io.kest.core.Resolver) -> Unit): DynamicModule =
            DynamicModule.async(LgtmModule::class, listOf(LgtmService::class)) { r -> forRoot { configure(r) } }
        @JvmStatic fun registerAsync(configure: LgtmOptions.(io.kest.core.Resolver) -> Unit): DynamicModule = forRootAsync(configure)
        @JvmStatic fun forRoot(configure: LgtmOptions.() -> Unit = {}): DynamicModule {
            val o = LgtmOptions().apply(configure)
            val tracing = Tracing.create { serviceName = o.serviceName; serviceVersion = o.version ?: ""; otlpEndpoint = o.tempoEndpoint; sampleRatio = o.sampleRatio }
            val loki = if (o.lokiUrl.isNotBlank()) LokiLogSink(o.lokiUrl, mapOf("service" to o.serviceName) + (o.environment?.let { mapOf("env" to it) } ?: emptyMap()) + o.lokiLabels, minLevel = o.minLogLevel) else null
            if (loki != null) Logger.overrideLogger(loki)
            o.registry.jvm()
            val exporter = if (o.otlpMetricsEndpoint.isNotBlank()) OtlpMetricsExporter(o.registry, o.otlpMetricsEndpoint, o.serviceName, o.environment, o.version, o.metricsPushInterval).start() else null
            val service = LgtmService(o, loki, exporter, tracing)
            return DynamicModule(LgtmModule::class, listOf(
                ProviderDef(type = LgtmService::class, factory = { service }),
                ProviderDef(type = Tracing::class, factory = { tracing }),
                ProviderDef(type = TracedAspect::class, factory = { TracedAspect(tracing) }),
                ProviderDef(type = MetricsRegistry::class, factory = { o.registry }),
            ))
        }
    }
}

/** Serves `/metrics` (JVM and HTTP metrics for Prometheus) and opens a span for every request, continuing the caller's trace. Call it once, with [LgtmModule] imported. */
fun HttpConfig.useLgtm(metricsPath: String = "/metrics", ignoreTracing: Set<String> = setOf("/metrics", "/health")) {
    val service = container.get(LgtmService::class)
    useMetrics(service.options.registry, metricsPath)
    useTracing(service.tracing, ignoreTracing)
}
