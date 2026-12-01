package io.kest.lgtm

import io.kest.metrics.MetricsRegistry
import kotlin.test.*

class OtlpMetricsExporterTest {
    @Test fun `the payload carries every metric in the registry`() {
        val registry = MetricsRegistry()
        registry.counter("orders_total", "Orders placed").inc()
        val exporter = OtlpMetricsExporter(registry, "http://localhost:4318", "shop")
        try {
            assertTrue("orders_total" in exporter.payload().toString(), exporter.payload().toString())
        } finally {
            exporter.close()
        }
    }
}
