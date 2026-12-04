plugins { id("com.google.devtools.ksp") }   // generates OpenTelemetryModule_Kest
description = "Kest OpenTelemetry: distributed tracing (a span per HTTP request, W3C trace context in and out, @Traced method decorator) exported over OTLP or to any SpanExporter"
dependencies {
    api(project(":http-server"))
    api(project(":http-client"))
    api(project(":microservices"))
    api("io.opentelemetry:opentelemetry-api:1.44.1")
    api("io.opentelemetry:opentelemetry-sdk:1.44.1")
    api("io.opentelemetry:opentelemetry-exporter-otlp:1.44.1")
}
