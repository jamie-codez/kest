package io.kest.metrics

import kotlin.test.*

class MetricsRegistryTest {
    @Test fun `a counter counts per label set and is exposed in the Prometheus text format`() {
        val registry = MetricsRegistry()
        val requests = registry.counter("http_requests_total", "Requests handled", "method")
        requests.inc("GET")
        requests.inc(2.0, "GET")
        requests.inc("POST")
        assertEquals(3.0, requests.value("GET"))
        val text = registry.expose()
        assertTrue("http_requests_total{method=\"GET\"} 3" in text, text)
        assertTrue("http_requests_total{method=\"POST\"} 1" in text, text)
    }

    @Test fun `asking for the same name again gives the same metric, and another kind of metric under it is refused`() {
        val registry = MetricsRegistry()
        assertSame(registry.gauge("queue_depth", "Depth"), registry.gauge("queue_depth", "Depth"))
        assertFailsWith<IllegalArgumentException> { registry.counter("queue_depth") }
    }

    @Test fun `a counter only goes up`() {
        val counter = MetricsRegistry().counter("events_total")
        assertFailsWith<IllegalArgumentException> { counter.inc(-1.0) }
    }

    @Test fun `an invalid metric name is refused`() {
        assertFailsWith<IllegalArgumentException> { MetricsRegistry().counter("bad name") }
    }
}
