package tutorials.rabbit

import io.kest.http.jdk.JdkHttpAdapter
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The API and billing talk over a real RabbitMQ queue (tools/test-infra.sh up brokers). Skips itself when the broker is not up. */
class RabbitServicesTest {
    private fun up(port: Int) = try { Socket().use { it.connect(InetSocketAddress("localhost", port), 500); true } } catch (e: Exception) { false }

    @Test fun `the API gets invoices from billing over RabbitMQ, and tells billing about cancellations`() {
        assumeTrue(up(55672), "rabbitmq is not running (tools/test-infra.sh up brokers)")
        val uri = "amqp://guest:guest@localhost:55672"
        val queue = "tutorial-billing-${System.nanoTime()}"
        val billing = billingApp()
        val billingService = billing.serveBilling(uri, queue)
        val api = apiApp(uri, queue)
        val server = api.serveApi(JdkHttpAdapter(0))
        val base = "http://127.0.0.1:${server.port}"
        val http = HttpClient.newHttpClient()
        fun post(path: String, json: String? = null): Pair<Int, String> {
            val b = HttpRequest.newBuilder(URI("$base$path")).header("content-type", "application/json")
                .POST(if (json == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(json))
            val r = http.send(b.build(), HttpResponse.BodyHandlers.ofString())
            return r.statusCode() to r.body()
        }
        try {
            val placed = post("/orders", """{"orderId":"o-42","amountCents":1999}""")
            assertEquals(201, placed.first, placed.second)
            assertTrue(placed.second.contains("\"number\":\"INV-1\"") && placed.second.contains("\"orderId\":\"o-42\""), placed.second)

            assertEquals(400, post("/orders", """{"orderId":"","amountCents":1}""").first, "validation happens before the broker is asked")

            assertEquals(200, post("/orders/o-42/cancel").first)
            val until = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(10)
            val inBilling = billing.get(Invoices::class)
            while (inBilling.cancelled.isEmpty() && System.currentTimeMillis() < until) Thread.sleep(20)
            assertEquals(listOf("o-42"), inBilling.cancelled.toList(), "billing received the cancellation event")
        } finally {
            server.stop()
            api.close()
            billingService.close()
            billing.close()
        }
    }
}
