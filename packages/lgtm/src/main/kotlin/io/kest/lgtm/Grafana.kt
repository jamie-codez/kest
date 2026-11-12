package io.kest.lgtm

import io.kest.core.Json
import java.io.File

/**
 * A ready-made Grafana dashboard for a Kest service: request rate, 5xx ratio, latency percentiles, requests by status, requests in flight, the busiest routes, JVM heap and threads,
 * and the service's logs (Loki) and traces (Tempo). It expects the data sources provisioned by [LgtmStack] (uids `prometheus`, `loki`, `tempo`).
 */
object GrafanaDashboard {
    fun json(service: String, metricsJob: String = service): String = Json.stringify(dashboard(service, metricsJob))

    private val prom: Map<String, Any?> = mapOf("type" to "prometheus", "uid" to "prometheus")
    private fun target(expr: String, legend: String = "", ref: String = "A", instant: Boolean = false): Map<String, Any?> = mapOf("datasource" to prom, "expr" to expr, "legendFormat" to legend, "refId" to ref, "instant" to instant)
    private fun panel(id: Int, title: String, type: String, x: Int, y: Int, w: Int, h: Int, targets: List<Map<String, Any?>>, unit: String? = null, datasource: Map<String, Any?> = prom, extra: Map<String, Any?> = emptyMap()): Map<String, Any?> =
        mapOf<String, Any?>("id" to id, "title" to title, "type" to type, "gridPos" to mapOf("x" to x, "y" to y, "w" to w, "h" to h), "datasource" to datasource, "targets" to targets,
            "fieldConfig" to mapOf<String, Any?>("defaults" to (if (unit != null) mapOf("unit" to unit) else emptyMap<String, String>()), "overrides" to emptyList<Any>())) + extra

    private fun dashboard(service: String, job: String): Map<String, Any?> {
        val j = "job=\"$job\""
        fun q(p: Double) = "histogram_quantile($p, sum by (le) (rate(http_request_duration_seconds_bucket{$j}[5m])))"
        val loki: Map<String, Any?> = mapOf("type" to "loki", "uid" to "loki"); val tempo: Map<String, Any?> = mapOf("type" to "tempo", "uid" to "tempo")
        return linkedMapOf(
            "uid" to "kest-" + service.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(30), "title" to "$service (Kest)", "tags" to listOf("kest"), "schemaVersion" to 39, "version" to 1, "refresh" to "10s",
            "time" to mapOf("from" to "now-1h", "to" to "now"), "timezone" to "browser",
            "panels" to listOf(
                panel(1, "Requests per second", "stat", 0, 0, 6, 4, listOf(target("sum(rate(http_requests_total{$j}[1m]))")), "reqps"),
                panel(2, "5xx ratio", "stat", 6, 0, 6, 4, listOf(target("sum(rate(http_requests_total{$j,status=~\"5..\"}[5m])) / sum(rate(http_requests_total{$j}[5m]))")), "percentunit"),
                panel(3, "Requests in flight", "stat", 12, 0, 6, 4, listOf(target("sum(http_requests_in_flight{$j})")), null),
                panel(4, "Uptime", "stat", 18, 0, 6, 4, listOf(target("max(process_uptime_seconds{$j})")), "s"),
                panel(5, "Latency (p50, p95, p99)", "timeseries", 0, 4, 12, 8, listOf(target(q(0.5), "p50", "A"), target(q(0.95), "p95", "B"), target(q(0.99), "p99", "C")), "s"),
                panel(6, "Requests by status", "timeseries", 12, 4, 12, 8, listOf(target("sum by (status) (rate(http_requests_total{$j}[1m]))", "{{status}}")), "reqps"),
                panel(7, "Busiest routes", "table", 0, 12, 12, 8, listOf(target("topk(10, sum by (method, route) (rate(http_requests_total{$j}[5m])))", "", "A", true)), "reqps", extra = mapOf("transformations" to listOf(mapOf("id" to "labelsToFields", "options" to emptyMap<String, Any>())))),
                panel(8, "JVM memory used", "timeseries", 12, 12, 12, 8, listOf(target("sum by (area) (jvm_memory_used_bytes{$j})", "{{area}}")), "bytes"),
                panel(9, "Logs", "logs", 0, 20, 24, 9, listOf(mapOf("datasource" to loki, "expr" to "{service=\"$service\"}", "refId" to "A", "queryType" to "range")), null, loki),
                panel(10, "Recent traces", "table", 0, 29, 24, 8, listOf(mapOf("datasource" to tempo, "query" to "{resource.service.name=\"$service\"}", "queryType" to "traceql", "refId" to "A", "limit" to 20)), null, tempo),
            ),
        )
    }
}

/**
 * The files to run a local Grafana LGTM stack (Loki, Grafana, Tempo, Prometheus) next to your app: `LgtmStack.writeTo(File("observability"), "shop-api", appPort = 8080)`,
 * then `docker compose -f observability/docker-compose.yml up -d` and open Grafana at http://localhost:3000 (the dashboard is already there). For development and tests:
 * production needs persistent volumes, authentication and sizing (see the Grafana docs).
 */
object LgtmStack {
    fun files(service: String, appPort: Int = 8080, metricsPath: String = "/metrics"): Map<String, String> = linkedMapOf(
        "docker-compose.yml" to """
            services:
              prometheus:
                image: prom/prometheus:v2.55.1
                command: ["--config.file=/etc/prometheus/prometheus.yml", "--enable-feature=otlp-write-receiver,exemplar-storage"]
                volumes: ["./prometheus.yml:/etc/prometheus/prometheus.yml:ro"]
                ports: ["9090:9090"]
                extra_hosts: ["host.docker.internal:host-gateway"]
              loki:
                image: grafana/loki:3.3.2
                command: ["-config.file=/etc/loki/local-config.yaml"]
                ports: ["3100:3100"]
              tempo:
                image: grafana/tempo:2.6.1
                command: ["-config.file=/etc/tempo.yaml"]
                volumes: ["./tempo.yaml:/etc/tempo.yaml:ro"]
                ports: ["3200:3200", "4317:4317", "4318:4318"]
              grafana:
                image: grafana/grafana:11.3.0
                environment: { GF_AUTH_ANONYMOUS_ENABLED: "true", GF_AUTH_ANONYMOUS_ORG_ROLE: Admin }
                volumes: ["./grafana/provisioning:/etc/grafana/provisioning:ro", "./grafana/dashboards:/var/lib/grafana/dashboards:ro"]
                ports: ["3000:3000"]
                depends_on: [prometheus, loki, tempo]
        """.trimIndent() + "\n",
        "prometheus.yml" to """
            global: { scrape_interval: 10s }
            scrape_configs:
              - job_name: $service
                metrics_path: $metricsPath
                static_configs: [{ targets: ["host.docker.internal:$appPort"] }]
        """.trimIndent() + "\n",
        "tempo.yaml" to """
            server: { http_listen_port: 3200 }
            distributor:
              receivers:
                otlp: { protocols: { grpc: { endpoint: "0.0.0.0:4317" }, http: { endpoint: "0.0.0.0:4318" } } }
            storage:
              trace: { backend: local, wal: { path: /tmp/tempo/wal }, local: { path: /tmp/tempo/blocks } }
        """.trimIndent() + "\n",
        "grafana/provisioning/datasources/datasources.yaml" to """
            apiVersion: 1
            datasources:
              - { name: Prometheus, type: prometheus, uid: prometheus, url: "http://prometheus:9090", access: proxy, isDefault: true }
              - name: Loki
                type: loki
                uid: loki
                url: http://loki:3100
                access: proxy
                jsonData:
                  derivedFields: [{ name: trace_id, matcherType: label, matcherRegex: trace_id, url: "${'$'}{__value.raw}", datasourceUid: tempo }]
              - name: Tempo
                type: tempo
                uid: tempo
                url: http://tempo:3200
                access: proxy
                jsonData: { tracesToLogsV2: { datasourceUid: loki, filterByTraceID: true } }
        """.trimIndent() + "\n",
        "grafana/provisioning/dashboards/dashboards.yaml" to "apiVersion: 1\nproviders:\n  - { name: kest, type: file, options: { path: /var/lib/grafana/dashboards } }\n",
        "grafana/dashboards/$service.json" to GrafanaDashboard.json(service),
    )

    fun writeTo(dir: File, service: String, appPort: Int = 8080, metricsPath: String = "/metrics") {
        for ((name, text) in files(service, appPort, metricsPath)) File(dir, name).also { it.parentFile.mkdirs() }.writeText(text)
    }
}
