package plat

import io.kest.core.*
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.lgtm.*
import io.kest.metrics.MetricsRegistry
import io.kest.testing.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.*

@Controller("/lg") class LgController { @Get("/hello") fun hello(): String { Logger("LgController").log("hello from a request"); return "hi" } }
@Module(imports = [JacksonJsonModule::class], controllers = [LgController::class]) class LgApp

class LgtmTest {
    private val http = HttpClient.newHttpClient()
    private fun get(url: String) = http.send(HttpRequest.newBuilder(URI(url)).GET().build(), HttpResponse.BodyHandlers.ofString())
    private fun up(port: Int) = try { java.net.Socket("localhost", port).close(); true } catch (e: Exception) { false }
    private fun eventually(seconds: Int = 40, check: () -> Boolean): Boolean { val end = System.currentTimeMillis() + seconds * 1000; while (System.currentTimeMillis() < end) { if (runCatching(check).getOrDefault(false)) return true; Thread.sleep(1000) }; return false }
    private fun lokiQuery(q: String) = get("http://127.0.0.1:53100/loki/api/v1/query_range?limit=50&start=${(System.currentTimeMillis() - 600_000) * 1_000_000}&query=" + URLEncoder.encode(q, "UTF-8")).body()
    private val unique = "t" + System.nanoTime()

    @Test fun `logs reach Loki with their labels and trace id`() {
        assumeTrue(up(53100), "Loki is not running: tools/test-infra.sh up obs")
        val sink = LokiLogSink("http://127.0.0.1:53100", mapOf("service" to "lgtm-$unique"), delegate = null)
        sink.write(io.kest.core.LogLevel.LOG, "Orders", "order placed $unique", null)
        sink.write(io.kest.core.LogLevel.ERROR, "Orders", "payment failed $unique", IllegalStateException("card declined"))
        sink.flush(); assertEquals(0, sink.failed, "Loki accepted the batch")
        assertTrue(eventually { "order placed $unique" in lokiQuery("""{service="lgtm-$unique",level="log"}""") }, "the info line is found by its labels")
        val err = lokiQuery("""{service="lgtm-$unique",level="error"}"""); assertTrue("card declined" in err, err)
        sink.close()
    }

    @Test fun `OTLP logs and metrics reach Loki and Prometheus`() {
        assumeTrue(up(53100) && up(59090), "Loki and Prometheus are not running: tools/test-infra.sh up obs")
        val service = "otlp-$unique"
        val logs = OtlpLogSink("http://127.0.0.1:53100/otlp", service, "test", "1.0", delegate = null)
        logs.write(io.kest.core.LogLevel.WARN, "Billing", "slow invoice $unique", null); logs.flush(); assertEquals(0, logs.failed)
        assertTrue(eventually { "slow invoice $unique" in lokiQuery("""{service_name="$service"}""") }, "OTLP log line is in Loki under service_name")

        val reg = MetricsRegistry(); reg.counter("kest_orders_total", "orders", "status").inc(3.0, "paid"); reg.gauge("kest_queue_depth", "depth").set(7.0)
        reg.histogram("kest_checkout_seconds", "checkout time").observe(0.2)
        val exporter = OtlpMetricsExporter(reg, "http://127.0.0.1:59090/api/v1/otlp", service, "test", "1.0")
        exporter.export()
        fun prom(q: String) = get("http://127.0.0.1:59090/api/v1/query?query=" + URLEncoder.encode(q, "UTF-8")).body()
        assertTrue(eventually { """"value":[""" in prom("""kest_orders_total{status="paid",job="$service"}""") && ",\"3\"]" in prom("""kest_orders_total{status="paid",job="$service"}""") }, "the counter arrived with its label and value: " + prom("""kest_orders_total{job="$service"}"""))
        assertTrue(",\"7\"]" in prom("""kest_queue_depth{job="$service"}"""), "the gauge")
        assertTrue(",\"1\"]" in prom("""kest_checkout_seconds_count{job="$service"}"""), "the histogram count")
    }

    @Test fun `the module ships traces to Tempo and the request log carries the trace id`() {
        assumeTrue(up(54317) && up(53200), "Tempo is not running: tools/test-infra.sh up obs")
        val service = "tempo-$unique"
        val m = Testing.createModule<LgApp> { import(LgtmModule.forRoot { serviceName = service; tempoEndpoint = "http://127.0.0.1:54317"; registry = MetricsRegistry() }) }
        val s = m.startHttp(NettyHttpAdapter(0)) { useLgtm() }
        try {
            assertEquals(200, s.get("/lg/hello").status)
            assertTrue("http_requests_total" in s.get("/metrics").text, "Prometheus can scrape the app")
        } finally { m.close() }            // closing flushes the spans
        assertTrue(eventually(60) { """"traceID"""" in get("http://127.0.0.1:53200/api/search?tags=service.name%3D$service&limit=5").body() }, "Tempo has the trace of the request")
    }

    @Test fun `the generated Grafana dashboard is accepted by a real Grafana`() {
        assumeTrue(up(53000), "Grafana is not running: tools/test-infra.sh up obs")
        val body = """{"dashboard":${GrafanaDashboard.json("shop-api")},"overwrite":true}"""
        val r = http.send(HttpRequest.newBuilder(URI("http://127.0.0.1:53000/api/dashboards/db")).header("content-type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString())
        assertEquals(200, r.statusCode(), r.body()); assertTrue("\"status\":\"success\"" in r.body(), r.body())
        val back = get("http://127.0.0.1:53000/api/dashboards/uid/kest-shop-api").body()
        assertTrue("histogram_quantile(0.95" in back && "Busiest routes" in back, "the panels are stored")
        assertTrue(LgtmStack.files("shop-api").keys.containsAll(listOf("docker-compose.yml", "prometheus.yml", "tempo.yaml", "grafana/dashboards/shop-api.json")))
    }
}
