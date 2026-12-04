package tutorials.mongocrud

import io.kest.http.jdk.JdkHttpAdapter
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The catalog over HTTP against the MongoDB from tools/test-infra.sh. Skips itself when no MongoDB is listening. */
class ProductCatalogTest {
    private val http = HttpClient.newHttpClient()

    private class Reply(val status: Int, val body: String)

    private fun call(base: String, method: String, path: String, json: String? = null): Reply {
        val b = HttpRequest.newBuilder(URI("$base$path"))
            .method(method, if (json == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(json))
        if (json != null) b.header("content-type", "application/json")
        val r = http.send(b.build(), HttpResponse.BodyHandlers.ofString())
        return Reply(r.statusCode(), r.body())
    }

    private fun field(json: String, name: String): String = Regex("\"$name\":\"([^\"]*)\"").find(json)!!.groupValues[1]

    private fun reachable(port: Int) = try { Socket().use { it.connect(InetSocketAddress("localhost", port), 300) }; true } catch (_: Exception) { false }

    @Test fun `create, read, partially update, list and delete a product`() {
        assumeTrue(reachable(57017), "MongoDB is not running on localhost:57017 (tools/test-infra.sh up db)")
        val app = productCatalogApp()
        val server = app.serveProducts(JdkHttpAdapter(0))
        val base = "http://localhost:${server.port}"
        try {
            val created = call(base, "POST", "/products", """{"name":"Kettle","sku":"KET-${System.nanoTime()}","priceCents":2499}""")
            assertEquals(201, created.status, created.body)
            val id = field(created.body, "id")
            assertTrue(created.body.contains("\"priceCents\":2499"))

            val one = call(base, "GET", "/products/$id")
            assertEquals(200, one.status)
            assertTrue(one.body.contains("\"name\":\"Kettle\""), one.body)

            val patched = call(base, "PATCH", "/products/$id", """{"priceCents":1999,"active":false}""")
            assertEquals(200, patched.status, patched.body)
            assertTrue(patched.body.contains("\"priceCents\":1999"), patched.body)
            assertTrue(patched.body.contains("\"name\":\"Kettle\""), "a partial update keeps the fields it did not send")
            assertTrue(patched.body.contains("\"active\":false"), patched.body)

            val listed = call(base, "GET", "/products")
            assertEquals(200, listed.status)
            assertTrue(listed.body.contains(id), "the new product is in the list")

            assertEquals(400, call(base, "POST", "/products", """{"name":"","sku":"X","priceCents":1}""").status, "a blank name is a 400")
            assertEquals(400, call(base, "POST", "/products", """{"name":"Bad","sku":"X","priceCents":-5}""").status, "a negative price is a 400")

            assertEquals(200, call(base, "DELETE", "/products/$id").status)
            assertEquals(404, call(base, "GET", "/products/$id").status, "a deleted product is gone")
            assertEquals(404, call(base, "DELETE", "/products/$id").status, "deleting it twice is a 404")
            assertEquals(404, call(base, "PATCH", "/products/$id", """{"priceCents":1}""").status)
        } finally {
            server.stop()
            app.close()
        }
    }
}
