plugins { id("com.google.devtools.ksp") }   // generates LgtmModule_Kest
description = "Kest LGTM stack: logs to Loki, traces to Tempo, metrics to Prometheus or Mimir (scrape or OTLP), Grafana dashboards, and OTLP metrics and logs exporters"
dependencies {
    api(project(":metrics"))
    api(project(":opentelemetry"))
}
