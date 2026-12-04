package tutorials.payments

import io.kest.http.jdk.JdkHttpAdapter
import io.kest.webhooks.WebhookSigning
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Webhooks are accepted only when signed with the secret and fresh, and an event that arrives twice is applied once. */
class PaymentsTest {
    private val http = HttpClient.newHttpClient()
    private val secret = "whsec_tutorial_secret"

    private fun send(base: String, path: String, body: String, headers: Map<String, String> = emptyMap(), method: String = "POST"): Pair<Int, String> {
        val b = HttpRequest.newBuilder(URI("$base$path")).header("content-type", "application/json")
        headers.forEach { (k, v) -> b.header(k, v) }
        b.method(method, if (method == "GET") HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(body))
        val r = http.send(b.build(), HttpResponse.BodyHandlers.ofString())
        return r.statusCode() to r.body()
    }

    private fun signed(id: String, body: String, at: Long = System.currentTimeMillis() / 1000, key: String = secret): Map<String, String> = mapOf(
        "webhook-id" to id,
        "webhook-timestamp" to at.toString(),
        "webhook-signature" to WebhookSigning.sign(key, id, at, body),
    )

    @Test fun `a signed webhook marks the payment, a forged or stale one is refused, and a repeat is applied once`() {
        val app = paymentsApp()
        val server = app.servePayments(JdkHttpAdapter(0))
        val base = "http://localhost:${server.port}"
        try {
            val created = send(base, "/payments", """{"orderId":"o-1","amountCents":4500}""")
            assertEquals(201, created.first, created.second)
            val paymentId = Regex("\"id\":\"([^\"]+)\"").find(created.second)!!.groupValues[1]
            assertTrue(created.second.contains("\"status\":\"requires_payment\""))

            val body = """{"id":"evt_1","type":"payment.succeeded","paymentId":"$paymentId"}"""
            assertEquals(401, send(base, "/webhooks/psp", body).first, "no signature is refused")
            assertEquals(401, send(base, "/webhooks/psp", body, signed("evt_1", body, key = "whsec_someone_else")).first, "a forged signature is refused")
            val stale = System.currentTimeMillis() / 1000 - 3600
            assertEquals(401, send(base, "/webhooks/psp", body, signed("evt_1", body, at = stale)).first, "an hour-old delivery is a replay and is refused")
            val tampered = signed("evt_1", body)
            assertEquals(401, send(base, "/webhooks/psp", body.replace("payment.succeeded", "payment.failed"), tampered).first, "a changed body does not match its signature")

            assertEquals("requires_payment", status(base, paymentId), "none of the refused webhooks changed anything")

            val good = send(base, "/webhooks/psp", body, signed("evt_1", body))
            assertEquals(200, good.first, good.second)
            assertEquals("paid", status(base, paymentId))

            val again = send(base, "/webhooks/psp", body, signed("evt_1", body))
            assertEquals(200, again.first, "the provider retries and we acknowledge it")
            assertTrue(again.second.contains("\"applied\":false"), "but a repeat is not applied again")

            val unknownKind = """{"id":"evt_2","type":"refund.issued","paymentId":"$paymentId"}"""
            assertEquals(400, send(base, "/webhooks/psp", unknownKind, signed("evt_2", unknownKind)).first)
        } finally {
            server.stop()
            app.close()
        }
    }

    private fun status(base: String, id: String): String = Regex("\"status\":\"([^\"]+)\"").find(send(base, "/payments/$id", "", method = "GET").second)!!.groupValues[1]
}
