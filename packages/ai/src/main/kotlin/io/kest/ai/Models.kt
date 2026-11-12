package io.kest.ai

import io.kest.core.Json
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

enum class Role { SYSTEM, USER, ASSISTANT, TOOL }
class ToolCall(val id: String, val name: String, val arguments: Map<String, Any?>)
/** One message of a conversation. An assistant message may ask for [toolCalls]; the answer to each goes back as a TOOL message with the call's id in [toolCallId]. */
class ChatMessage(val role: Role, val content: String = "", val toolCalls: List<ToolCall> = emptyList(), val toolCallId: String? = null, val isError: Boolean = false) {
    companion object {
        fun user(text: String) = ChatMessage(Role.USER, text)
        fun assistant(text: String) = ChatMessage(Role.ASSISTANT, text)
        fun tool(callId: String, text: String, isError: Boolean = false) = ChatMessage(Role.TOOL, text, toolCallId = callId, isError = isError)
    }
}
/** A function the model may call. [schema] is a JSON Schema object for its arguments. */
class ToolSpec(val name: String, val description: String, val schema: Map<String, Any?>)
class Usage(val inputTokens: Int = 0, val outputTokens: Int = 0)
class ChatRequest(val messages: List<ChatMessage>, val system: String? = null, val tools: List<ToolSpec> = emptyList(), val maxTokens: Int? = null, val temperature: Double? = null)
class ChatResponse(val message: ChatMessage, val stopReason: String?, val usage: Usage = Usage())

class AiException(message: String, val status: Int? = null, cause: Throwable? = null) : RuntimeException(message, cause)

/** A language model. Implementations: [AnthropicModel], [OpenAiCompatibleModel] (OpenAI, Azure-style gateways, Ollama, vLLM, LM Studio...), [FakeChatModel] for tests. */
interface ChatModel { fun chat(request: ChatRequest): ChatResponse }

private val client: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
private fun post(url: String, headers: Map<String, String>, body: Map<String, Any?>, timeout: Duration): Map<String, Any?> {
    val b = HttpRequest.newBuilder(URI(url)).timeout(timeout).header("content-type", "application/json"); headers.forEach { (k, v) -> b.header(k, v) }
    val res = try { client.send(b.POST(HttpRequest.BodyPublishers.ofString(Json.stringify(body))).build(), HttpResponse.BodyHandlers.ofString()) } catch (e: java.io.IOException) { throw AiException("Cannot reach $url: ${e.message}", cause = e) }
    if (res.statusCode() !in 200..299) throw AiException("The model API answered HTTP ${res.statusCode()}: ${res.body().take(500)}", res.statusCode())
    return try { Json.parseObject(res.body()) } catch (e: IllegalArgumentException) { throw AiException("The model API returned something that is not JSON") }
}
@Suppress("UNCHECKED_CAST") private fun Any?.map() = this as? Map<String, Any?> ?: emptyMap()
@Suppress("UNCHECKED_CAST") private fun Any?.list() = this as? List<Any?> ?: emptyList()

/** Anthropic's Messages API (Claude). `AnthropicModel(apiKey = env("ANTHROPIC_API_KEY"), model = "claude-sonnet-5-5")`. */
class AnthropicModel @JvmOverloads constructor(private val apiKey: String, private val model: String = "claude-sonnet-5-5", private val baseUrl: String = "https://api.anthropic.com",
    private val maxTokens: Int = 1024, private val timeout: Duration = Duration.ofSeconds(120), private val version: String = "2023-06-01") : ChatModel {
    override fun chat(request: ChatRequest): ChatResponse {
        val messages = ArrayList<Map<String, Any?>>()
        for (m in request.messages) when (m.role) {
            Role.SYSTEM -> {}
            Role.USER -> messages += mapOf("role" to "user", "content" to m.content)
            Role.ASSISTANT -> messages += mapOf("role" to "assistant", "content" to if (m.toolCalls.isEmpty()) m.content else (if (m.content.isNotEmpty()) listOf(mapOf("type" to "text", "text" to m.content)) else emptyList()) + m.toolCalls.map { mapOf("type" to "tool_use", "id" to it.id, "name" to it.name, "input" to it.arguments) })
            // tool results are user turns; consecutive ones share a turn
            Role.TOOL -> { val block = mapOf("type" to "tool_result", "tool_use_id" to m.toolCallId, "content" to m.content, "is_error" to m.isError)
                val last = messages.lastOrNull(); @Suppress("UNCHECKED_CAST") if (last != null && last["role"] == "user" && last["content"] is List<*> && (last["content"] as List<Map<String, Any?>>).all { it["type"] == "tool_result" }) messages[messages.lastIndex] = mapOf("role" to "user", "content" to (last["content"] as List<*>) + block)
                else messages += mapOf("role" to "user", "content" to listOf(block)) }
        }
        val body = linkedMapOf<String, Any?>("model" to model, "max_tokens" to (request.maxTokens ?: maxTokens), "messages" to messages)
        (request.system ?: request.messages.firstOrNull { it.role == Role.SYSTEM }?.content)?.let { body["system"] = it }
        request.temperature?.let { body["temperature"] = it }
        if (request.tools.isNotEmpty()) body["tools"] = request.tools.map { mapOf("name" to it.name, "description" to it.description, "input_schema" to it.schema) }
        val r = post("$baseUrl/v1/messages", mapOf("x-api-key" to apiKey, "anthropic-version" to version), body, timeout)
        val blocks = r["content"].list().map { it.map() }
        val text = blocks.filter { it["type"] == "text" }.joinToString("") { it["text"].toString() }
        val calls = blocks.filter { it["type"] == "tool_use" }.map { ToolCall(it["id"].toString(), it["name"].toString(), it["input"].map()) }
        val u = r["usage"].map()
        return ChatResponse(ChatMessage(Role.ASSISTANT, text, calls), r["stop_reason"] as? String, Usage((u["input_tokens"] as? Number)?.toInt() ?: 0, (u["output_tokens"] as? Number)?.toInt() ?: 0))
    }
}

/** The chat-completions API that OpenAI introduced and many servers copy. `OpenAiCompatibleModel(apiKey, "gpt-4o")`, or `baseUrl = "http://localhost:11434/v1"` for Ollama. */
class OpenAiCompatibleModel @JvmOverloads constructor(private val apiKey: String?, private val model: String, private val baseUrl: String = "https://api.openai.com/v1",
    private val timeout: Duration = Duration.ofSeconds(120)) : ChatModel {
    override fun chat(request: ChatRequest): ChatResponse {
        val messages = ArrayList<Map<String, Any?>>()
        (request.system)?.let { messages += mapOf("role" to "system", "content" to it) }
        for (m in request.messages) messages += when (m.role) {
            Role.SYSTEM -> mapOf("role" to "system", "content" to m.content)
            Role.USER -> mapOf("role" to "user", "content" to m.content)
            Role.ASSISTANT -> if (m.toolCalls.isEmpty()) mapOf("role" to "assistant", "content" to m.content)
                else mapOf("role" to "assistant", "content" to m.content.ifEmpty { null }, "tool_calls" to m.toolCalls.map { mapOf("id" to it.id, "type" to "function", "function" to mapOf("name" to it.name, "arguments" to Json.stringify(it.arguments))) })
            Role.TOOL -> mapOf("role" to "tool", "tool_call_id" to m.toolCallId, "content" to m.content)
        }
        val body = linkedMapOf<String, Any?>("model" to model, "messages" to messages)
        request.maxTokens?.let { body["max_tokens"] = it }; request.temperature?.let { body["temperature"] = it }
        if (request.tools.isNotEmpty()) body["tools"] = request.tools.map { mapOf("type" to "function", "function" to mapOf("name" to it.name, "description" to it.description, "parameters" to it.schema)) }
        val r = post("$baseUrl/chat/completions", apiKey?.let { mapOf("authorization" to "Bearer $it") } ?: emptyMap(), body, timeout)
        val choice = r["choices"].list().firstOrNull().map(); val msg = choice["message"].map()
        val calls = msg["tool_calls"].list().map { it.map() }.map { c -> val f = c["function"].map(); ToolCall(c["id"].toString(), f["name"].toString(), runCatching { Json.parseObject(f["arguments"].toString()) }.getOrDefault(emptyMap())) }
        val u = r["usage"].map()
        return ChatResponse(ChatMessage(Role.ASSISTANT, (msg["content"] as? String) ?: "", calls), choice["finish_reason"] as? String, Usage((u["prompt_tokens"] as? Number)?.toInt() ?: 0, (u["completion_tokens"] as? Number)?.toInt() ?: 0))
    }
}

/** A scripted model for tests: each call takes the next reply from [replies] (or asks [respond]), and remembers what it was asked. No network, no cost, same answer every run. */
class FakeChatModel(private val respond: (ChatRequest) -> ChatMessage) : ChatModel {
    val requests = java.util.concurrent.CopyOnWriteArrayList<ChatRequest>()
    override fun chat(request: ChatRequest): ChatResponse { requests += request; return ChatResponse(respond(request), "end_turn", Usage(request.messages.sumOf { it.content.length / 4 }, 10)) }
    companion object {
        /** Replies in order: `FakeChatModel.scripted(FakeChatModel.call("find_order", mapOf("id" to "7")), FakeChatModel.text("It shipped."))`. */
        fun scripted(vararg replies: ChatMessage): FakeChatModel { val q = java.util.concurrent.ConcurrentLinkedQueue(replies.toList()); return FakeChatModel { _ -> q.poll() ?: ChatMessage.assistant("(no more scripted replies)") } }
        fun text(s: String) = ChatMessage.assistant(s)
        fun call(name: String, args: Map<String, Any?> = emptyMap(), id: String = "call_" + name) = ChatMessage(Role.ASSISTANT, "", listOf(ToolCall(id, name, args)))
    }
}

// ---------------------------------------------------------------- embeddings

interface EmbeddingModel { fun embed(texts: List<String>): List<FloatArray> }

/** `POST {baseUrl}/embeddings` as OpenAI defines it (also Ollama, vLLM, Voyage-compatible gateways). */
class OpenAiEmbeddings @JvmOverloads constructor(private val apiKey: String?, private val model: String = "text-embedding-3-small", private val baseUrl: String = "https://api.openai.com/v1", private val timeout: Duration = Duration.ofSeconds(60)) : EmbeddingModel {
    override fun embed(texts: List<String>): List<FloatArray> {
        if (texts.isEmpty()) return emptyList()
        val r = post("$baseUrl/embeddings", apiKey?.let { mapOf("authorization" to "Bearer $it") } ?: emptyMap(), mapOf("model" to model, "input" to texts), timeout)
        val data = r["data"].list().map { it.map() }.sortedBy { (it["index"] as? Number)?.toInt() ?: 0 }
        if (data.size != texts.size) throw AiException("Asked for ${texts.size} embeddings, got ${data.size}")
        return data.map { d -> d["embedding"].list().map { (it as Number).toFloat() }.toFloatArray() }
    }
}

class VectorMatch(val id: String, val score: Double, val text: String, val metadata: Map<String, String>)
interface VectorStore {
    fun add(id: String, vector: FloatArray, text: String, metadata: Map<String, String> = emptyMap())
    fun remove(id: String): Boolean
    /** The [k] closest by cosine similarity (1.0 = same direction), best first. */
    fun search(vector: FloatArray, k: Int = 5, filter: (Map<String, String>) -> Boolean = { true }): List<VectorMatch>
    val size: Int
}

/** Everything in memory: right for thousands to low hundreds of thousands of vectors in one process. For more, put a vector database behind [VectorStore]. */
class InMemoryVectorStore : VectorStore {
    private class Item(val vector: FloatArray, val norm: Double, val text: String, val metadata: Map<String, String>)
    private val items = java.util.concurrent.ConcurrentHashMap<String, Item>()
    override val size get() = items.size
    private fun norm(v: FloatArray): Double = Math.sqrt(v.sumOf { (it * it).toDouble() })
    override fun add(id: String, vector: FloatArray, text: String, metadata: Map<String, String>) { items[id] = Item(vector, norm(vector), text, metadata) }
    override fun remove(id: String) = items.remove(id) != null
    override fun search(vector: FloatArray, k: Int, filter: (Map<String, String>) -> Boolean): List<VectorMatch> {
        val qn = norm(vector); if (qn == 0.0) return emptyList()
        return items.entries.filter { filter(it.value.metadata) && it.value.vector.size == vector.size }.map { (id, it) ->
            var dot = 0.0; for (i in vector.indices) dot += vector[i] * it.vector[i]
            VectorMatch(id, if (it.norm == 0.0) 0.0 else dot / (qn * it.norm), it.text, it.metadata)
        }.sortedByDescending { it.score }.take(k)
    }
}

/** Store texts and find the ones closest in meaning to a question: `kb.add("doc1", "Refunds take 5 days")`, `kb.search("how long do refunds take?")`. */
class KnowledgeBase(private val embeddings: EmbeddingModel, val store: VectorStore = InMemoryVectorStore()) {
    fun add(id: String, text: String, metadata: Map<String, String> = emptyMap()) = store.add(id, embeddings.embed(listOf(text)).single(), text, metadata)
    fun addAll(texts: Map<String, String>) { val ids = texts.keys.toList(); embeddings.embed(ids.map { texts.getValue(it) }).forEachIndexed { i, v -> store.add(ids[i], v, texts.getValue(ids[i])) } }
    fun search(question: String, k: Int = 5, filter: (Map<String, String>) -> Boolean = { true }): List<VectorMatch> = store.search(embeddings.embed(listOf(question)).single(), k, filter)
}
