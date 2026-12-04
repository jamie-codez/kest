package tutorials.ecommerce

import io.kest.http.jdk.JdkHttpAdapter
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Checkout over HTTP: totals, stock moving, and the all-or-nothing rule when one line cannot be filled. */
class ShopTest {
    private val http = HttpClient.newHttpClient()

    private fun call(base: String, method: String, path: String, json: String? = null): Pair<Int, String> {
        val b = HttpRequest.newBuilder(URI("$base$path"))
            .method(method, if (json == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(json))
        if (json != null) b.header("content-type", "application/json")
        val r = http.send(b.build(), HttpResponse.BodyHandlers.ofString())
        return r.statusCode() to r.body()
    }

    private fun idOf(reply: Pair<Int, String>): Long {
        assertEquals(201, reply.first, reply.second)
        return Regex("\"id\":(\\d+)").find(reply.second)!!.groupValues[1].toLong()
    }

    /** The stock of a product as the catalogue reports it. */
    private fun stockOf(base: String, id: Long): Long {
        val body = call(base, "GET", "/shop/products").second
        return Regex("\\{\"id\":$id,\"name\":\"[^\"]*\",\"priceCents\":\\d+,\"stock\":(\\d+)}").find(body)!!.groupValues[1].toLong()
    }

    @Test fun `checkout takes stock and totals the order, and a short line rolls the whole order back`() {
        val app = shopApp()
        val server = app.serveShop(JdkHttpAdapter(0))
        val base = "http://localhost:${server.port}"
        try {
            assertEquals("[]", call(base, "GET", "/shop/products").second, "the catalogue starts empty")
            val kettle = idOf(call(base, "POST", "/shop/products", """{"name":"Kettle","priceCents":500,"stock":3}"""))
            val mug = idOf(call(base, "POST", "/shop/products", """{"name":"Mug","priceCents":1200,"stock":1}"""))

            val ok = call(base, "POST", "/shop/orders", """{"items":[{"productId":$kettle,"quantity":2},{"productId":$mug,"quantity":1}]}""")
            assertEquals(201, ok.first, ok.second)
            assertTrue(ok.second.contains("\"totalCents\":2200"), ok.second)
            assertEquals(1L, stockOf(base, kettle))
            assertEquals(0L, stockOf(base, mug))

            val orderId = Regex("\"id\":(\\d+)").find(ok.second)!!.groupValues[1]
            val fetched = call(base, "GET", "/shop/orders/$orderId")
            assertEquals(200, fetched.first)
            assertTrue(fetched.second.contains("\"productId\":$kettle,\"quantity\":2,\"unitCents\":500"), fetched.second)

            // the kettle is still in stock, but the mug is gone: nothing is written and the kettle stock does not move
            val short = call(base, "POST", "/shop/orders", """{"items":[{"productId":$kettle,"quantity":1},{"productId":$mug,"quantity":1}]}""")
            assertEquals(409, short.first, short.second)
            assertEquals(1L, stockOf(base, kettle), "a failed checkout leaves the stock where it was")

            assertEquals(404, call(base, "POST", "/shop/orders", """{"items":[{"productId":999999,"quantity":1}]}""").first, "an unknown product is a 404")
            assertEquals(400, call(base, "POST", "/shop/orders", """{"items":[{"productId":$kettle,"quantity":0}]}""").first, "a zero quantity is a 400")
            assertEquals(400, call(base, "POST", "/shop/orders", """{"items":[]}""").first, "an empty basket is a 400")
            assertEquals(404, call(base, "GET", "/shop/orders/999999").first)
            assertFalse(call(base, "GET", "/shop/products").second.contains("\"stock\":-"), "stock never goes negative")
        } finally {
            server.stop()
            app.close()
        }
    }
}
