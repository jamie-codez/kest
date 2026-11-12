package plat

import com.sun.net.httpserver.HttpServer
import io.kest.ai.*
import io.kest.ai.ChatMessage
import io.kest.core.*
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.*

data class OrderView(val id: String, val status: String, val items: List<String>)
@Injectable
class OrderTools {
    @AiTool("find_order", "Looks an order up by its id") fun find(id: String): OrderView = OrderView(id, "shipped", listOf("A1", "B2"))
    @AiTool("cancel_order", "Cancels an order") fun cancel(id: String, reason: String?, notify: Boolean?): String = if (id == "locked") error("order is locked") else "cancelled $id${reason?.let { " ($it)" } ?: ""}"
    @AiTool("add", "Adds two whole numbers") fun add(a: Int, b: Int): Int = a + b
}
@Module(providers = [OrderTools::class]) class AiApp

class AiTest {
    private class Seen(val path: String, val headers: Map<String, String>, val body: Map<String, Any?>)
    private fun server(seen: MutableList<Seen>, answers: (Int, Map<String, Any?>) -> String): HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { x ->
            val body = Json.parseObject(String(x.requestBody.readAllBytes()))
            seen += Seen(x.requestURI.path, x.requestHeaders.entries.associate { it.key.lowercase() to it.value.first() }, body)
            val out = answers(seen.size, body); x.sendResponseHeaders(200, out.toByteArray().size.toLong()); x.responseBody.use { it.write(out.toByteArray()) }
        }; start()
    }

    @Test fun `Anthropic Messages API - request shape, a tool loop through @AiTool methods, errors reported to the model`() {
        val seen = CopyOnWriteArrayList<Seen>()
        val srv = server(seen) { n, _ -> when (n) {
            1 -> """{"content":[{"type":"text","text":"Let me check."},{"type":"tool_use","id":"tu_1","name":"find_order","input":{"id":"1042"}}],"stop_reason":"tool_use","usage":{"input_tokens":100,"output_tokens":20}}"""
            2 -> """{"content":[{"type":"tool_use","id":"tu_2","name":"cancel_order","input":{"id":"locked"}},{"type":"tool_use","id":"tu_3","name":"add","input":{"a":2,"b":3}}],"stop_reason":"tool_use","usage":{"input_tokens":150,"output_tokens":30}}"""
            else -> """{"content":[{"type":"text","text":"It shipped, but the order is locked so I could not cancel it."}],"stop_reason":"end_turn","usage":{"input_tokens":200,"output_tokens":15}}""" } }
        try {
            val model = AnthropicModel("sk-test", "claude-sonnet-5-5", "http://127.0.0.1:${srv.address.port}", maxTokens = 512)
            val app = Kest.create<AiApp> { import(AiModule.forRoot { this.model = model }) }
            try {
                val ai = app.get(AiService::class)
                assertEquals(setOf("find_order", "cancel_order", "add"), ai.tools.names)
                val result = ai.agent("You help with orders.").run("Where is order 1042? Cancel it if you can.")
                assertEquals("It shipped, but the order is locked so I could not cancel it.", result.text); assertEquals("answer", result.stoppedBy); assertEquals(3, result.steps.size)
                assertEquals(450, result.usage.inputTokens); assertEquals(65, result.usage.outputTokens)
                assertTrue("\"id\":\"1042\"" in result.steps[0].toolResults[0].first && "shipped" in result.steps[0].toolResults[0].first, "the tool's return value was sent as JSON text")
                assertEquals(listOf("order is locked" to true, "5" to false), result.steps[1].toolResults, "an exception is reported as an error, the other call still ran")

                val first = seen[0]; assertEquals("/v1/messages", first.path); assertEquals("sk-test", first.headers["x-api-key"]); assertEquals("2023-06-01", first.headers["anthropic-version"])
                assertEquals("claude-sonnet-5-5", first.body["model"]); assertEquals(512L, (first.body["max_tokens"] as Number).toLong()); assertEquals("You help with orders.", first.body["system"])
                @Suppress("UNCHECKED_CAST") val tools = (first.body["tools"] as List<Map<String, Any?>>).associateBy { it["name"] }
                @Suppress("UNCHECKED_CAST") val cancel = tools["cancel_order"]!!["input_schema"] as Map<String, Any?>
                assertEquals(listOf("id"), cancel["required"], "only non-nullable parameters without a nullable type are required"); assertEquals("integer", (((tools["add"]!!["input_schema"] as Map<*, *>)["properties"] as Map<*, *>)["a"] as Map<*, *>)["type"])
                @Suppress("UNCHECKED_CAST") val third = seen[2].body["messages"] as List<Map<String, Any?>>
                assertEquals(listOf("user", "assistant", "user", "assistant", "user"), third.map { it["role"] })
                @Suppress("UNCHECKED_CAST") val results = third.last()["content"] as List<Map<String, Any?>>
                assertEquals(listOf("tu_2", "tu_3"), results.map { it["tool_use_id"] }, "the results of one step share one user turn"); assertEquals(true, results[0]["is_error"]); assertEquals(false, results[1]["is_error"])
            } finally { app.close() }
        } finally { srv.stop(0) }
    }

    @Test fun `OpenAI-compatible API - request shape and tool calls with JSON-string arguments`() {
        val seen = CopyOnWriteArrayList<Seen>()
        val srv = server(seen) { n, _ -> if (n == 1) """{"choices":[{"message":{"role":"assistant","content":null,"tool_calls":[{"id":"call_a","type":"function","function":{"name":"add","arguments":"{\"a\":40,\"b\":2}"}}]},"finish_reason":"tool_calls"}],"usage":{"prompt_tokens":10,"completion_tokens":5}}"""
            else """{"choices":[{"message":{"role":"assistant","content":"The sum is 42."},"finish_reason":"stop"}],"usage":{"prompt_tokens":20,"completion_tokens":6}}""" }
        try {
            val tools = ToolRegistry().apply { add("add", "Adds numbers", mapOf("a" to "integer", "b" to "integer")) { args -> (args["a"] as Number).toInt() + (args["b"] as Number).toInt() } }
            val r = Agent(OpenAiCompatibleModel("sk-oa", "gpt-test", "http://127.0.0.1:${srv.address.port}/v1"), tools, "Be brief.").run("What is 40 + 2?")
            assertEquals("The sum is 42.", r.text); assertEquals(30, r.usage.inputTokens)
            assertEquals("/v1/chat/completions", seen[0].path); assertEquals("Bearer sk-oa", seen[0].headers["authorization"])
            @Suppress("UNCHECKED_CAST") val msgs = seen[0].body["messages"] as List<Map<String, Any?>>; assertEquals(listOf("system", "user"), msgs.map { it["role"] }); assertEquals("Be brief.", msgs[0]["content"])
            @Suppress("UNCHECKED_CAST") assertEquals("add", ((seen[0].body["tools"] as List<Map<String, Any?>>)[0]["function"] as Map<String, Any?>)["name"])
            @Suppress("UNCHECKED_CAST") val second = seen[1].body["messages"] as List<Map<String, Any?>>
            assertEquals(listOf("system", "user", "assistant", "tool"), second.map { it["role"] }); assertEquals("call_a", second[3]["tool_call_id"]); assertEquals("42", second[3]["content"])
            @Suppress("UNCHECKED_CAST") assertEquals("{\"a\":40,\"b\":2}", ((second[2]["tool_calls"] as List<Map<String, Any?>>)[0]["function"] as Map<String, Any?>)["arguments"], "arguments travel as a JSON string")
        } finally { srv.stop(0) }
    }

    @Test fun `agents stop at their limits and answer bad tool calls with an error instead of failing`() {
        val registry = ToolRegistry().apply { add("noop", "Does nothing") { _ -> "ok" } }
        val looping = FakeChatModel { _ -> FakeChatModel.call("noop") }
        val r = Agent(looping, registry, maxSteps = 3).run("go"); assertEquals("max_steps", r.stoppedBy); assertEquals(3, r.steps.size)

        val bad = FakeChatModel.scripted(FakeChatModel.call("missing_tool"), FakeChatModel.call("noop", mapOf("unexpected" to 1)), FakeChatModel.text("done"))
        val r2 = Agent(bad, registry).run("go"); assertEquals("done", r2.text)
        assertTrue(r2.steps[0].toolResults[0].let { it.second && "no tool named 'missing_tool'" in it.first && "noop" in it.first }, "an unknown tool is an error that lists the real ones")

        val many = FakeChatModel.scripted(ChatMessage(Role.ASSISTANT, "", (1..5).map { ToolCall("c$it", "noop", emptyMap()) }), FakeChatModel.text("ok"))
        val r3 = Agent(many, registry, maxToolCallsPerStep = 2).run("go"); assertEquals(2, r3.steps[0].toolCalls.size)
        assertEquals(5, r3.messages.count { it.role == Role.TOOL }, "every call gets an answer, the extra ones say they were not run"); assertTrue(r3.messages.filter { it.role == Role.TOOL }.drop(2).all { it.isError && "Not run" in it.content })

        val tools = ToolRegistry(Kest.create<AiApp>()); assertEquals("Missing argument 'id'" to true, tools.call("find_order", emptyMap())); assertEquals("Argument 'a' must be integer" to true, tools.call("add", mapOf("a" to "x", "b" to 1)))
        val m = FakeChatModel.scripted(FakeChatModel.text("hi")); Agent(m, registry, system = "sys").run("hello", listOf(ChatMessage.user("earlier"), ChatMessage.assistant("reply")))
        assertEquals(listOf("earlier", "reply", "hello"), m.requests[0].messages.map { it.content }, "history comes first"); assertEquals("sys", m.requests[0].system)
    }

    @Test fun `embeddings and the knowledge base find the closest texts, with filters`() {
        // a fake embedding model: three dimensions counting the words refund, ship and login
        val seen = CopyOnWriteArrayList<Seen>()
        val srv = server(seen) { _, body -> @Suppress("UNCHECKED_CAST") val inputs = body["input"] as List<String>
            """{"data":[""" + inputs.mapIndexed { i, t -> """{"index":$i,"embedding":[${t.lowercase().windowed(6).count { it == "refund" }},${t.lowercase().windowed(4).count { it == "ship" }},${t.lowercase().windowed(5).count { it == "login" }}]}""" }.reversed().joinToString(",") + "]}" }   // returned out of order on purpose
        try {
            val kb = KnowledgeBase(OpenAiEmbeddings("k", "emb-test", "http://127.0.0.1:${srv.address.port}/v1"))
            kb.addAll(mapOf("r1" to "Refund requests take five days. A refund goes to the card.", "s1" to "We ship worldwide; shipping takes a week.", "l1" to "Reset your login with the email link."))
            kb.add("r2", "Partial refund policy when shipping is late", mapOf("lang" to "en")); kb.add("r3", "Politique de refund et shipping", mapOf("lang" to "fr"))
            assertEquals("emb-test", seen[0].body["model"]); assertEquals("/v1/embeddings", seen[0].path)
            assertEquals("r1", kb.search("how do I get a refund?", k = 1).single().id, "closest by cosine similarity"); assertEquals("s1", kb.search("when will it ship").first().id); assertEquals("l1", kb.search("login problem").first().id)
            assertEquals(listOf("r2"), kb.search("refund", 5) { it["lang"] == "en" }.map { it.id }, "a metadata filter"); assertTrue(kb.search("refund", 2).all { it.score > 0.5 }, "scores are cosine similarities")
            assertTrue(kb.store.remove("r1")); assertEquals(4, kb.store.size); assertEquals(emptyList(), InMemoryVectorStore().search(floatArrayOf(1f, 0f)), "an empty store"); assertEquals(emptyList(), kb.search("nothing relevant at all xyz"), "a zero vector matches nothing")
        } finally { srv.stop(0) }
        assertFailsWith<KestException> { Kest.create<AiApp> { import(AiModule.forRoot { }) }.get(AiService::class).knowledgeBase() }
        assertEquals("(no model)", Kest.create<AiApp> { import(AiModule.forRoot { model = FakeChatModel { _ -> ChatMessage.assistant("(no model)") } }) }.get(AiService::class).chat("hi"))
    }
}
