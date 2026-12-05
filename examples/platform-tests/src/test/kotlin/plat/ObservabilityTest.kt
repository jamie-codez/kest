package plat

import io.kest.core.*
import io.kest.http.*
import io.kest.http.client.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.metrics.*
import io.kest.opentelemetry.*
import io.kest.testing.*
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import org.junit.jupiter.api.Test
import java.util.concurrent.Executors
import kotlin.test.*

@Injectable
open class Pricing {
    @Timed("pricing_seconds") @Counted("pricing_calls_total") open fun quote(n: Int): Int { if (n < 0) error("negative"); return n * 2 }
    @Traced("price-lookup") open fun lookup(id: String): String = "price-$id"
}

@Controller("/items")
class ItemsApi(private val pricing: Pricing, private val client: HttpClientService?) {
    @Get("/{id}") fun get(@PathParam id: String) = mapOf("id" to id, "price" to pricing.lookup(id), "quote" to pricing.quote(id.length))
    @Get("/{id}/boom") fun boom(@PathParam id: String): String = throw IllegalStateException("kaput")
    @Get("/relay") fun relay(@QueryParam port: Int): String = client!!.request("GET", "http://127.0.0.1:$port/items/9").text
}
@Module(imports = [JacksonJsonModule::class], providers = [Pricing::class], controllers = [ItemsApi::class]) class ObsModule

class ObservabilityTest {
    @Test fun `metrics are counted exactly by many threads, exposed in Prometheus format, and fold ids out of route labels`() {
        val registry = MetricsRegistry()
        val m = Testing.createModule<ObsModule> { import(MetricsModule.forRoot { this.registry = registry; jvm = true }, io.kest.http.client.HttpClientModule.register { }, OpenTelemetryModule.forRoot { serviceName = "metrics-test" }) }
        val s = m.startHttp(NettyHttpAdapter(0)) { useMetrics(registry) }
        try {
            // 16 threads, 200 requests each
            val pool = Executors.newFixedThreadPool(16)
            try { (1..16).map { pool.submit { repeat(200) { n -> s.get("/items/${n + 1000}").also { r -> check(r.status == 200) } } } }.forEach { it.get() } } finally { pool.shutdown() }
            assertEquals(500, s.get("/items/1/boom").status)
            val scrape = s.get("/metrics"); assertEquals(200, scrape.status); assertTrue(scrape.header("content-type")!!.startsWith("text/plain; version=0.0.4"))
            val t = scrape.text
            assertTrue("http_requests_total{method=\"GET\",route=\"/items/{id}\",status=\"200\"} 3200" in t, "3200 requests, none lost: " + t.lineSequence().filter { it.startsWith("http_requests_total") }.toList())
            assertTrue("http_requests_total{method=\"GET\",route=\"/items/{id}/boom\",status=\"500\"} 1" in t)
            assertTrue("http_request_duration_seconds_count{method=\"GET\",route=\"/items/{id}\"} 3200" in t && "http_request_duration_seconds_bucket{method=\"GET\",route=\"/items/{id}\",le=\"+Inf\"} 3200" in t)
            assertTrue("# TYPE http_request_duration_seconds histogram" in t && "# HELP http_requests_total" in t)
            for (jvm in listOf("jvm_memory_used_bytes{area=\"heap\"}", "jvm_threads_live", "process_uptime_seconds", "jvm_gc_collections_total")) assertTrue(jvm in t, "$jvm is exposed")
            assertTrue("/metrics" !in t.lineSequence().filter { it.startsWith("http_requests_total") }.joinToString(), "scrapes are not counted")
            // method decorators
            val p = m.get<Pricing>(); assertEquals(6, p.quote(3)); assertFailsWith<IllegalStateException> { p.quote(-1) }
            assertEquals(3201.0, registry.counter("pricing_calls_total", "x", "class", "method", "outcome").value("Pricing", "quote", "ok"), "3200 from the requests plus this call, counted across 16 threads")
            assertEquals(1.0, registry.counter("pricing_calls_total", "x", "class", "method", "outcome").value("Pricing", "quote", "error"))
            assertEquals(1L, registry.histogram("pricing_seconds", "x", labelNames = arrayOf("class", "method", "outcome")).count("Pricing", "quote", "error"))
        } finally { m.close() }
    }

    @Test fun `registry basics`() {
        val r = MetricsRegistry()
        val c = r.counter("jobs_total", "Jobs", "kind"); c.inc("a"); c.inc(2.0, "a"); c.inc("b")
        assertEquals(3.0, c.value("a")); assertSame(c, r.counter("jobs_total", "Jobs", "kind"), "the same name gives the same metric")
        assertFailsWith<IllegalArgumentException> { r.gauge("jobs_total") }
        assertFailsWith<IllegalArgumentException> { c.inc(-1.0, "a") }
        assertFailsWith<IllegalArgumentException> { c.inc("too", "many") }
        val g = r.gauge("depth", "Queue depth"); g.set(5.0); g.inc(); g.dec(2.0); assertEquals(4.0, g.value())
        val h = r.histogram("lat", "Latency", doubleArrayOf(0.1, 1.0)); h.observe(0.05); h.observe(0.5); h.observe(5.0)
        val text = r.expose()
        assertTrue("lat_bucket{le=\"0.1\"} 1" in text && "lat_bucket{le=\"1\"} 2" in text && "lat_bucket{le=\"+Inf\"} 3" in text && "lat_count 3" in text, text)
        r.gauge("live", "From a callback") { 42.0 }; assertTrue("live 42" in r.expose())
        assertEquals("/users/{id}/posts/{id}", HttpMetricsMiddleware.normalize("/users/42/posts/9f1c2d3e-0000-1111-2222-333344445555"))
        assertFailsWith<IllegalArgumentException> { r.counter("bad name") }
    }

    @Test fun `tracing continues the callers trace, nests spans, and follows outgoing calls into another service`() {
        val exporter = InMemorySpanExporter.create()
        val inner = Testing.createModule<ObsModule> { import(OpenTelemetryModule.forRoot { serviceName = "inner"; this.exporter = exporter; immediate = true }) }
        val tracingInner = inner.get<Tracing>()
        val innerServer = inner.startHttp(NettyHttpAdapter(0)) { useTracing(tracingInner) }
        val outerTracing = Tracing.create { serviceName = "outer"; this.exporter = exporter; immediate = true }
        val outer = Testing.createModule<ObsModule> {
            provide<Tracing> { outerTracing }; provide<TracedAspect> { TracedAspect(outerTracing) }
            import(io.kest.http.client.HttpClientModule.register { interceptor(TracingClientInterceptor(outerTracing)) })
        }
        val outerServer = outer.startHttp(NettyHttpAdapter(0)) { useTracing(outerTracing) }
        try {
            // 1. a caller's trace is continued, and @Traced nests under the server span
            val traceId = "4bf92f3577b34da6a3ce929d0e0e4736"; val parentId = "00f067aa0ba902b7"
            val r = innerServer.get("/items/7", mapOf("traceparent" to "00-$traceId-$parentId-01"))
            assertEquals(200, r.status); assertTrue(r.header("traceparent")!!.contains(traceId), "the response carries the trace: ${r.header("traceparent")}")
            val spans = exporter.finishedSpanItems.filter { it.traceId == traceId }
            val server = spans.single { it.kind == SpanKind.SERVER }; val lookup = spans.single { it.name == "price-lookup" }
            assertEquals("GET /items/{id}", server.name); assertEquals(parentId, server.parentSpanId, "the server span is a child of the caller's span")
            assertEquals(server.spanId, lookup.parentSpanId, "@Traced is a child of the request span")
            assertEquals(200L, server.attributes.get(io.opentelemetry.api.common.AttributeKey.longKey("http.response.status_code")))

            // 2. an error is recorded on the span
            exporter.reset(); assertEquals(500, innerServer.get("/items/1/boom").status)
            val failed = exporter.finishedSpanItems.single { it.kind == SpanKind.SERVER }
            assertEquals(io.opentelemetry.api.trace.StatusCode.ERROR, failed.status.statusCode)

            // 3. one trace across two services: outer calls inner through the traced client
            exporter.reset()
            val relayed = outerServer.get("/items/relay?port=${innerServer.port}"); assertEquals(200, relayed.status, relayed.text)
            val all = exporter.finishedSpanItems
            assertEquals(1, all.map { it.traceId }.distinct().size, "a single trace: ${all.map { it.name + "@" + it.resource.getAttribute(io.opentelemetry.api.common.AttributeKey.stringKey("service.name")) }}")
            val outerServerSpan = all.single { it.kind == SpanKind.SERVER && it.resource.getAttribute(io.opentelemetry.api.common.AttributeKey.stringKey("service.name")) == "outer" }
            val clientSpan = all.single { it.kind == SpanKind.CLIENT }; val innerServerSpan = all.single { it.kind == SpanKind.SERVER && it.resource.getAttribute(io.opentelemetry.api.common.AttributeKey.stringKey("service.name")) == "inner" }
            assertEquals(outerServerSpan.spanId, clientSpan.parentSpanId); assertEquals(clientSpan.spanId, innerServerSpan.parentSpanId, "traceparent crossed the HTTP call")
        } finally { outer.close(); inner.close(); outerTracing.close() }
    }
}
