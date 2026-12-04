package tutorials.mcp

import io.kest.http.jdk.JdkHttpAdapter
import io.kest.mcp.McpServer
import io.kest.mcp.McpTestClient
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** What an assistant sees: the tools, resources and prompts; the calls it can make; and the bearer token in front of /mcp. */
class InventoryMcpTest {
    @Test fun `the assistant sees the tools, resources and prompts, and can call them`() {
        val app = inventoryMcpApp()
        try {
            val mcp = McpTestClient(app.get(McpServer::class))
            assertEquals("inventory", (mcp.initialize()["serverInfo"] as Map<*, *>)["name"])
            assertEquals(setOf("find_product", "restock"), mcp.tools().map { it["name"] }.toSet())
            assertTrue("Ceramic mug" in mcp.call("find_product", mapOf("sku" to "A1")).text)
            assertTrue("Glass jug" in mcp.read("inventory://low-stock"))
            assertEquals("user" to "Read inventory://low-stock, then propose an amount for each product and wait for approval before calling restock.",
                mcp.prompt("restock_plan").single())

            assertEquals("Glass jug now has 11 in stock", mcp.call("restock", mapOf("sku" to "B2", "amount" to 10)).text)
            val refused = mcp.call("restock", mapOf("sku" to "B2", "amount" to 9999))
            assertTrue(refused.isError, "a bad amount is reported to the assistant, not run")
            assertTrue("between 1 and 500" in refused.text)
            assertTrue(mcp.call("restock", mapOf("sku" to "ZZ", "amount" to 1)).isError, "an unknown SKU is an error result")
            assertFailsWith<McpServer.McpError> { mcp.call("delete_everything") }
        } finally {
            app.close()
        }
    }

    @Test fun `the endpoint needs the bearer token`() {
        val app = inventoryMcpApp("secret-for-this-assistant")
        val server = app.serveInventoryMcp(JdkHttpAdapter(0))
        val base = "http://localhost:${server.port}/mcp"
        val http = HttpClient.newHttpClient()
        val initialize = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18"}}"""
        fun post(auth: String?) = http.send(
            HttpRequest.newBuilder(URI(base)).header("content-type", "application/json").apply { if (auth != null) header("authorization", auth) }
                .POST(HttpRequest.BodyPublishers.ofString(initialize)).build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        try {
            assertEquals(401, post(null).statusCode(), "no token, no access")
            assertEquals(401, post("Bearer wrong").statusCode())
            val ok = post("Bearer secret-for-this-assistant")
            assertEquals(200, ok.statusCode(), ok.body())
            assertTrue(ok.body().contains("\"name\":\"inventory\""), ok.body())
        } finally {
            server.stop()
            app.close()
        }
    }
}
