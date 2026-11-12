package plat

import com.sun.net.httpserver.HttpServer
import io.kest.core.*
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.mcp.*
import io.kest.testing.*
import io.kest.webhooks.*
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

// ================================================================ webhooks
@Controller("/hooks")
class HookReceiver { @Post("/in") fun receive(@Body body: Map<String, Any?>): Map<String, Any?> = mapOf("got" to body["type"]) }
@Module(imports = [io.kest.json.jackson.JacksonJsonModule::class], controllers = [HookReceiver::class]) class HooksModule

// ================================================================ MCP
enum class Level { LOW, HIGH }
data class Product(val sku: String, val qty: Int, val tags: List<String> = emptyList())
@Injectable
class InventoryTools {
    @McpTool("find_product", "Looks a product up by SKU", readOnly = true) fun find(sku: String): Product? = if (sku == "A1") Product("A1", 7, listOf("new")) else null
    @McpTool("restock", "Adds stock") fun restock(sku: String, amount: Int, level: Level = Level.LOW, note: String?): String = "restocked $sku by $amount ($level) ${note ?: ""}".trim()
    @McpTool("explode", "Always fails") fun explode(): String = error("kaput")
    @McpTool fun tagged(tags: List<String>, flag: Boolean): Int = tags.size + if (flag) 100 else 0
    @McpResource("inventory://low-stock", "Low stock") fun lowStock(): List<Product> = listOf(Product("B2", 1))
    @McpPrompt("restock_plan", "Drafts a plan") fun plan(category: String): String = "Plan a restock for $category."
}
@Module(imports = [io.kest.json.jackson.JacksonJsonModule::class], providers = [InventoryTools::class]) class McpAppModule

class WebhooksMcpTest {
    private fun receiver(statuses: List<Int>, seen: MutableList<Map<String, String>>, bodies: MutableList<String>): HttpServer {
        val n = AtomicInteger()
        return HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/hook") { ex ->
                seen += ex.requestHeaders.entries.associate { it.key.lowercase() to it.value.first() }; bodies += String(ex.requestBody.readAllBytes())
                val st = statuses.getOrElse(n.getAndIncrement()) { statuses.last() }; ex.sendResponseHeaders(st, -1); ex.close()
            }
            start()
        }
    }

    @Test fun `webhooks are signed, retried with the same id, and not retried when the receiver refuses`() {
        val seen = CopyOnWriteArrayList<Map<String, String>>(); val bodies = CopyOnWriteArrayList<String>()
        val srv = receiver(listOf(500, 503, 200), seen, bodies)
        try {
            val sender = WebhookSender(WebhookSenderOptions().apply { blockPrivateNetworks = false; backoff = listOf(Duration.ofMillis(1)); sleeper = { Thread.sleep(1) } })
            val sub = sender.subscribe("http://127.0.0.1:${srv.address.port}/hook", "whsec_1", "order.*")
            val out = sender.publish("order.paid", mapOf("id" to 7))
            assertEquals(1, out.size); assertTrue(out[0].success); assertEquals(listOf(500, 503, 200), out[0].attempts.map { it.status })
            assertEquals(1, seen.map { it["webhook-id"] }.toSet().size, "the id is the same on every attempt: the receiver can de-duplicate")
            // the receiver can verify what it got
            val h = seen.last(); WebhookVerifier("whsec_1").verify({ h[it] }, bodies.last().toByteArray())
            assertFailsWith<WebhookVerificationException> { WebhookVerifier("other").verify({ h[it] }, bodies.last().toByteArray()) }
            assertFailsWith<WebhookVerificationException> { WebhookVerifier("whsec_1").verify({ h[it] }, (bodies.last() + " ").toByteArray()) }
            assertTrue(sender.publish("invoice.paid", 1).isEmpty(), "only matching subscriptions")

            // 4xx: the receiver said no, so stop
            seen.clear(); val srv2 = receiver(listOf(400), seen, bodies)
            try { val d = sender.deliver(WebhookSubscription("x", "http://127.0.0.1:${srv2.address.port}/hook", "s"), "e", "{}"); assertFalse(d.success); assertEquals(1, d.attempts.size) } finally { srv2.stop(0) }
            // gives up after maxAttempts
            val srv3 = receiver(listOf(500), seen, bodies)
            try { val d = WebhookSender(WebhookSenderOptions().apply { blockPrivateNetworks = false; maxAttempts = 3; sleeper = {} }).deliver(WebhookSubscription("x", "http://127.0.0.1:${srv3.address.port}/hook", "s"), "e", "{}"); assertFalse(d.success); assertEquals(3, d.attempts.size) } finally { srv3.stop(0) }
            // SSRF protection is on by default
            val blocked = WebhookSender().deliver(WebhookSubscription("x", "http://127.0.0.1:1/hook", "s"), "e", "{}"); assertFalse(blocked.success); assertContains(blocked.attempts.single().error!!, "private")
            assertNotNull(sub)
        } finally { srv.stop(0) }
    }

    @Test fun `incoming webhooks - Standard, GitHub and Stripe signatures, replay window, rotation, and the guard`() {
        val body = """{"type":"ping"}"""; val now = System.currentTimeMillis() / 1000
        val v = WebhookVerifier("s3cret")
        fun std(secret: String, ts: Long, id: String = "msg_1") = mapOf("webhook-id" to id, "webhook-timestamp" to "$ts", "webhook-signature" to WebhookSigning.sign(secret, id, ts, body))
        v.verify({ std("s3cret", now)[it] }, body.toByteArray())
        assertFailsWith<WebhookVerificationException> { v.verify({ std("s3cret", now - 4000)[it] }, body.toByteArray()) }          // replayed
        assertFailsWith<WebhookVerificationException> { v.verify({ std("wrong", now)[it] }, body.toByteArray()) }
        assertFailsWith<WebhookVerificationException> { v.verify({ null }, body.toByteArray()) }
        WebhookVerifier(listOf("new", "old")).verify({ std("old", now)[it] }, body.toByteArray())                                    // rotation
        val gh = mapOf("x-hub-signature-256" to "sha256=" + WebhookSigning.hmacHex("s3cret", body)); v.verify({ gh[it] }, body.toByteArray())
        assertFailsWith<WebhookVerificationException> { v.verify({ mapOf("x-hub-signature-256" to "sha256=00")[it] }, body.toByteArray()) }
        val stripe = mapOf("stripe-signature" to "t=$now,v1=${WebhookSigning.hmacHex("s3cret", "$now.$body")},v0=junk"); v.verify({ stripe[it] }, body.toByteArray())

        val m = Testing.createModule<HooksModule>()
        val s = m.startHttp(NettyHttpAdapter(0)) { useGuards(WebhookGuard("s3cret")) }
        try {
            assertEquals(401, s.post("/hooks/in", body).status, "unsigned")
            val h = std("s3cret", now); assertEquals("ping", Regex("\"got\":\"(\\w+)\"").find(s.post("/hooks/in", body, h).expectStatus(201).text)!!.groupValues[1])
            assertEquals(401, s.post("/hooks/in", body, std("nope", now)).status)
        } finally { m.close() }
    }

    private fun rpc(s: TestServer, json: String, headers: Map<String, String> = emptyMap()) = s.post("/mcp", json, headers)

    @Test fun `MCP server - initialize, tool schemas, calls, errors, resources, prompts, batches and auth`() {
        val m = Testing.createModule<McpAppModule> { import(McpModule.forRoot { name = "inventory"; bearerToken = "tok"; instructions = "Use find_product first."
            tool("echo", "Repeats text", mapOf("text" to "string")) { it["text"] } }) }
        val s = m.startHttp(NettyHttpAdapter(0)) { useMiddleware(m.get<McpServer>().middleware("/mcp")) }
        val auth = mapOf("Authorization" to "Bearer tok")
        fun call(json: String) = Json.parseObject(rpc(s, json, auth).expectStatus(200).text)
        @Suppress("UNCHECKED_CAST") fun Map<String, Any?>.result() = this["result"] as Map<String, Any?>
        try {
            assertEquals(401, rpc(s, """{"jsonrpc":"2.0","id":1,"method":"ping"}""").status, "no token")
            val init = call("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"t","version":"1"}}}""").result()
            assertEquals("2025-06-18", init["protocolVersion"]); assertEquals("inventory", (init["serverInfo"] as Map<*, *>)["name"]); assertEquals("Use find_product first.", init["instructions"])
            assertTrue((init["capabilities"] as Map<*, *>).keys.containsAll(listOf("tools", "resources", "prompts")))
            assertEquals(202, rpc(s, """{"jsonrpc":"2.0","method":"notifications/initialized"}""", auth).status, "a notification gets no body")

            @Suppress("UNCHECKED_CAST") val tools = (call("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}""").result()["tools"] as List<Map<String, Any?>>).associateBy { it["name"] }
            assertEquals(setOf("find_product", "restock", "explode", "tagged", "echo"), tools.keys)
            @Suppress("UNCHECKED_CAST") val schema = tools["restock"]!!["inputSchema"] as Map<String, Any?>
            assertEquals(listOf("sku", "amount", "level"), schema["required"], "non-nullable parameters are required"); assertEquals("integer", ((schema["properties"] as Map<*, *>)["amount"] as Map<*, *>)["type"])
            assertEquals(listOf("LOW", "HIGH"), ((schema["properties"] as Map<*, *>)["level"] as Map<*, *>)["enum"])
            assertEquals("array", (((tools["tagged"]!!["inputSchema"] as Map<*, *>)["properties"] as Map<*, *>)["tags"] as Map<*, *>)["type"])

            fun text(r: Map<String, Any?>) = ((r.result()["content"] as List<*>)[0] as Map<*, *>)["text"]
            assertEquals("""{"sku":"A1","qty":7,"tags":["new"]}""", text(call("""{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"find_product","arguments":{"sku":"A1"}}}""")).toString().let { Json.stringify(Json.parse(it)) }.replace(Regex("\\s"), "").let { it })
            assertEquals("null", text(call("""{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"find_product","arguments":{"sku":"zz"}}}""")))
            assertEquals("restocked A1 by 5 (HIGH) rush", text(call("""{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"restock","arguments":{"sku":"A1","amount":5,"level":"high","note":"rush"}}}""")))
            assertEquals("103", text(call("""{"jsonrpc":"2.0","id":6,"method":"tools/call","params":{"name":"tagged","arguments":{"tags":["a","b","c"],"flag":true}}}""")))
            assertEquals("hi", text(call("""{"jsonrpc":"2.0","id":7,"method":"tools/call","params":{"name":"echo","arguments":{"text":"hi"}}}""")))

            val failed = call("""{"jsonrpc":"2.0","id":8,"method":"tools/call","params":{"name":"explode","arguments":{}}}""").result()
            assertEquals(true, failed["isError"], "a tool that throws is reported to the model, not as a protocol error"); assertEquals("kaput", text(mapOf("result" to failed)))
            assertEquals(-32602, (((call("""{"jsonrpc":"2.0","id":9,"method":"tools/call","params":{"name":"restock","arguments":{"sku":"A1"}}}""")["error"]) as Map<*, *>)["code"] as Number).toInt(), "missing argument")
            assertEquals(-32602, (((call("""{"jsonrpc":"2.0","id":10,"method":"tools/call","params":{"name":"nope"}}""")["error"]) as Map<*, *>)["code"] as Number).toInt())
            assertEquals(-32601, (((call("""{"jsonrpc":"2.0","id":11,"method":"made/up"}""")["error"]) as Map<*, *>)["code"] as Number).toInt())
            assertEquals(-32700, ((Json.parseObject(rpc(s, "{oops", auth).text)["error"] as Map<*, *>)["code"] as Number).toInt())

            assertEquals("inventory://low-stock", ((call("""{"jsonrpc":"2.0","id":12,"method":"resources/list"}""").result()["resources"] as List<*>)[0] as Map<*, *>)["uri"])
            assertContains(((call("""{"jsonrpc":"2.0","id":13,"method":"resources/read","params":{"uri":"inventory://low-stock"}}""").result()["contents"] as List<*>)[0] as Map<*, *>)["text"].toString(), "B2")
            assertEquals(-32002, (((call("""{"jsonrpc":"2.0","id":14,"method":"resources/read","params":{"uri":"x://y"}}""")["error"]) as Map<*, *>)["code"] as Number).toInt())
            val prompt = call("""{"jsonrpc":"2.0","id":15,"method":"prompts/get","params":{"name":"restock_plan","arguments":{"category":"toys"}}}""").result()
            assertEquals("Plan a restock for toys.", (((prompt["messages"] as List<*>)[0] as Map<*, *>)["content"] as Map<*, *>)["text"])

            @Suppress("UNCHECKED_CAST") val batch = Json.parse(rpc(s, """[{"jsonrpc":"2.0","id":1,"method":"ping"},{"jsonrpc":"2.0","method":"notifications/initialized"},{"jsonrpc":"2.0","id":2,"method":"ping"}]""", auth).text) as List<Map<String, Any?>>
            assertEquals(listOf(1L, 2L), batch.map { (it["id"] as Number).toLong() }, "a batch answers the requests, not the notifications")
            assertEquals(405, s.get("/mcp", auth).status)
            assertEquals(404, s.get("/elsewhere").status)
        } finally { m.close() }
    }

    @Test fun `the in-process MCP test client lists and calls without HTTP`() {
        val m = Testing.createModule<McpAppModule> { import(McpModule.forRoot { name = "inventory" }) }
        try {
            val mcp = McpTestClient(m.get<McpServer>())
            assertEquals("inventory", (mcp.initialize()["serverInfo"] as Map<*, *>)["name"])
            assertTrue(mcp.tools().map { it["name"] }.containsAll(listOf("find_product", "restock")))
            assertTrue("A1" in mcp.call("find_product", mapOf("sku" to "A1")).text)
            assertTrue(mcp.call("explode").isError, "a tool that throws reports isError")
            assertTrue("B2" in mcp.read("inventory://low-stock"))
            assertEquals("user" to "Plan a restock for tools.", mcp.prompt("restock_plan", mapOf("category" to "tools")).single())
            assertFailsWith<McpServer.McpError> { mcp.call("nope") }
        } finally { m.close() }
    }
}
