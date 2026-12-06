package tutorials.modularmonolith

import io.kest.core.Kest
import io.kest.events.EventEmitterModule
import io.kest.http.http
import io.kest.http.jdk.JdkHttpAdapter
import io.kest.validation.ValidationPipe
import org.junit.jupiter.api.Test
import java.net.HttpURLConnection
import java.net.URI
import kotlin.test.assertEquals

/** An order crosses from Orders to Billing through the event alone, and the modules keep their edges. */
class MonolithTest {
    private fun post(base: String, body: String): Pair<Int, String> {
        val conn = URI("$base/orders").toURL().openConnection() as HttpURLConnection
        conn.requestMethod = "POST"; conn.doOutput = true; conn.setRequestProperty("content-type", "application/json")
        conn.outputStream.use { it.write(body.toByteArray()) }
        val status = conn.responseCode
        val text = (if (status < 400) conn.inputStream else conn.errorStream).use { it.readBytes().decodeToString() }
        return status to text
    }

    @Test fun `an order is placed, reserves stock, and Billing invoices it through the event`() {
        val app = Kest.create<ShopMonolith> { import(EventEmitterModule.forRoot()) }
        val server = app.http(JdkHttpAdapter(0)) { usePipes(ValidationPipe::class) }
        try {
            val base = "http://127.0.0.1:${server.port}"
            val (created, body) = post(base, """{"userId":"ada","sku":"book","quantity":2}""")
            assertEquals(201, created)
            assertEquals(true, body.contains("\"ord_1\""), body)
            assertEquals(1, app.get(Invoices::class).issued.size, "Billing issued one invoice for the order")
            assertEquals(404, post(base, """{"userId":"nobody","sku":"book","quantity":1}""").first, "an unknown user is refused by Users")
            assertEquals(409, post(base, """{"userId":"grace","sku":"book","quantity":5}""").first, "Inventory refuses more than it has")
        } finally { server.stop(); app.close() }
    }
}
