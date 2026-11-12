package plat

import io.kest.core.*
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.metrics.*
import io.kest.testing.*
import org.junit.jupiter.api.Test
import kotlin.test.*

@Controller("/dash") class DashController { @Get("/ok") fun ok() = "ok"; @Get("/fail") fun fail(): String = throw IllegalStateException("x") }
@Module(imports = [JacksonJsonModule::class], controllers = [DashController::class]) class DashApp

class DashboardTest {
    @Test fun `the dashboard and alert rules are served and use metrics that really exist`() {
        val m = Testing.createModule<DashApp>()
        val reg = MetricsRegistry()
        val s = m.startHttp(NettyHttpAdapter(0)) { useMetrics(reg); useMetricsDashboard(service = "shop-api") }
        try {
            repeat(3) { s.get("/dash/ok") }; s.get("/dash/fail")
            val page = s.get("/_dashboard"); assertEquals(200, page.status)
            assertTrue("fetch('/metrics')" in page.text && "shop-api" in page.text, "the page reads the metrics endpoint")
            val rules = s.get("/_dashboard/alerts.yml").text
            assertTrue("alert: ShopApiHighErrorRate" in rules && "job=\"shop-api\"" in rules && "histogram_quantile(0.95" in rules, rules)
            val metrics = s.get("/metrics").text
            for (name in listOf("http_requests_total{", "http_request_duration_seconds_bucket{", "http_requests_in_flight")) assertTrue(name in metrics, "$name is exposed: $metrics")
            assertTrue("status=\"500\"" in metrics, "the failing route is counted as 5xx")
            assertTrue("errorRatio" !in rules && "0.1" in ProductionRules.yaml(errorRatio = 0.1))
        } finally { m.close() }
    }
}
