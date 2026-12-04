package io.kest.ai

import io.kest.core.*
import kotlin.reflect.KClass
import kotlin.reflect.KType

/**
 * Lets a model call this method. Parameter names and types become the JSON schema of its arguments (non-nullable parameters are required); the return value goes back to the model as text (JSON for objects).
 * ```
 * @Injectable class OrderTools(private val orders: OrderRepository) {
 *     @AiTool("find_order", "Looks an order up by its id") fun find(id: String): Order? = orders.findById(id)
 * }
 * ```
 * The same method can also be an `@McpTool` to serve it to outside assistants. A tool that throws is reported to the model as an error, so it can correct itself.
 */
@Discoverable
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class AiTool(val name: String = "", val description: String)

/** The tools the model may call: `@AiTool` methods found in the container, plus any you add by hand with [add]. */
class ToolRegistry(private val container: Container? = null) {
    private class Entry(val spec: ToolSpec, val run: suspend (Map<String, Any?>) -> Any?)
    private val added = LinkedHashMap<String, Entry>()
    // found on first use, not at construction: the container is still being built when the registry is created
    private val entries: Map<String, Entry> by lazy { LinkedHashMap<String, Entry>().also { it.putAll(discover()); it.putAll(added) } }
    private fun discover(): Map<String, Entry> = LinkedHashMap<String, Entry>().also { entries ->
        container?.methodsWith(AiTool::class)?.forEach { b ->
            val name = b.annotation.name.ifEmpty { b.method.name }
            val props = LinkedHashMap<String, Any?>(); val required = ArrayList<String>()
            b.method.params.forEach { p -> props[p.name] = schema(p.type); if (!p.type.isMarkedNullable) required += p.name }
            entries[name] = Entry(ToolSpec(name, b.annotation.description, mapOf("type" to "object", "properties" to props, "required" to required))) { args -> b.invoke(*b.method.params.map { p -> convert(args[p.name], p.type, p.name) }.toTypedArray()) }
        }
    }
    /** A tool without an annotated method: `add("now", "The current time") { _ -> Instant.now().toString() }`. [params] maps argument names to JSON types (`string`, `integer`, `number`, `boolean`). */
    fun add(name: String, description: String, params: Map<String, String> = emptyMap(), run: (Map<String, Any?>) -> Any?) {
        added[name] = Entry(ToolSpec(name, description, mapOf("type" to "object", "properties" to params.mapValues { mapOf("type" to it.value) }, "required" to params.keys.toList()))) { run(it) }
    }
    val specs: List<ToolSpec> get() = entries.values.map { it.spec }
    val names: Set<String> get() = entries.keys

    /** Runs a tool and returns what to tell the model. Unknown tools, bad arguments and exceptions come back as an error result. */
    fun call(name: String, args: Map<String, Any?>): Pair<String, Boolean> {
        val e = entries[name] ?: return "There is no tool named '$name'. Available: ${entries.keys.joinToString()}" to true
        return try { text(runSuspend { e.run(args) }) to false } catch (x: ToolArgumentException) { (x.message ?: "bad arguments") to true } catch (x: Throwable) { (x.message ?: x.javaClass.simpleName) to true }
    }

    private class ToolArgumentException(message: String) : RuntimeException(message)
    private fun schema(t: KType): Map<String, Any?> {
        val c = t.classifier as? KClass<*> ?: return mapOf("type" to "string")
        return when {
            c == String::class -> mapOf("type" to "string"); c == Int::class || c == Long::class || c == Short::class -> mapOf("type" to "integer"); c == Double::class || c == Float::class -> mapOf("type" to "number")
            c == Boolean::class -> mapOf("type" to "boolean"); c == List::class || c == Set::class -> mapOf("type" to "array", "items" to (t.arguments.firstOrNull()?.type?.let(::schema) ?: emptyMap()))
            c == Map::class -> mapOf("type" to "object"); c.java.isEnum -> mapOf("type" to "string", "enum" to c.java.enumConstants.map { (it as Enum<*>).name }); else -> mapOf("type" to "object")
        }
    }
    private fun convert(v: Any?, t: KType, name: String): Any? {
        if (v == null) { if (t.isMarkedNullable) return null; throw ToolArgumentException("Missing argument '$name'") }
        val c = t.classifier as? KClass<*> ?: return v
        return try { when { c == String::class -> v.toString(); c == Int::class -> (v as Number).toInt(); c == Long::class -> (v as Number).toLong(); c == Double::class -> (v as Number).toDouble(); c == Boolean::class -> v as Boolean
            c == Set::class -> (v as List<*>).toSet(); c.java.isEnum -> c.java.enumConstants.first { (it as Enum<*>).name.equals(v.toString(), true) }; else -> v } }
        catch (e: ClassCastException) { throw ToolArgumentException("Argument '$name' must be ${schema(t)["type"]}") } catch (e: NoSuchElementException) { throw ToolArgumentException("Argument '$name' must be one of ${schema(t)["enum"]}") }
    }
    private fun text(v: Any?): String = when (v) { null -> "null"; is String -> v; Unit -> "ok"; else -> Json.stringify(plain(v)) }
    private fun plain(v: Any?): Any? = when (v) {
        null, is String, is Number, is Boolean -> v; is Map<*, *> -> v.entries.associate { it.key.toString() to plain(it.value) }; is Iterable<*> -> v.map(::plain); is Enum<*> -> v.name
        else -> LinkedHashMap<String, Any?>().also { out -> generateSequence(v.javaClass) { it.superclass }.takeWhile { it != Any::class.java }.toList().asReversed().forEach { k -> k.declaredFields.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) && !it.isSynthetic }.forEach { f -> f.isAccessible = true; out[f.name] = plain(f.get(v)) } } }
    }
}

/** One thing that happened in an agent run. */
class AgentStep(val index: Int, val modelText: String, val toolCalls: List<ToolCall>, val toolResults: List<Pair<String, Boolean>>)
class AgentResult(val text: String, val steps: List<AgentStep>, val messages: List<ChatMessage>, val usage: Usage, val stoppedBy: String)

/**
 * A model that can use tools in a loop until it has an answer: ask, run the tools it asks for, show it the results, ask again. Stops when the model answers without asking for a tool, or after [maxSteps].
 * ```
 * val agent = Agent(model, ToolRegistry(container), system = "You help customers with orders.")
 * val result = agent.run("Where is order 1042?")        // result.text; result.steps shows each tool call
 * ```
 * Limits matter: [maxSteps] stops a model that loops, and [maxToolCallsPerStep] stops one that asks for hundreds of calls at once. Tools are your code, so what an agent can do is exactly what you give it.
 */
class Agent @JvmOverloads constructor(private val model: ChatModel, private val tools: ToolRegistry = ToolRegistry(), private val system: String? = null, private val maxSteps: Int = 10,
                                      private val maxToolCallsPerStep: Int = 8, private val maxTokens: Int? = null) {
    private val log = Logger("Agent")
    fun run(prompt: String, history: List<ChatMessage> = emptyList()): AgentResult = run(history + ChatMessage.user(prompt))

    fun run(conversation: List<ChatMessage>): AgentResult {
        val messages = ArrayList(conversation); val steps = ArrayList<AgentStep>(); var inTokens = 0; var outTokens = 0
        for (i in 1..maxSteps) {
            val r = model.chat(ChatRequest(messages.toList(), system, tools.specs, maxTokens)); inTokens += r.usage.inputTokens; outTokens += r.usage.outputTokens
            val reply = r.message; messages += reply
            if (reply.toolCalls.isEmpty()) { steps += AgentStep(i, reply.content, emptyList(), emptyList()); return AgentResult(reply.content, steps, messages, Usage(inTokens, outTokens), "answer") }
            val calls = reply.toolCalls.take(maxToolCallsPerStep)
            val results = calls.map { c -> tools.call(c.name, c.arguments).also { (out, err) -> log.debug("tool ${c.name}(${c.arguments}) -> ${if (err) "ERROR " else ""}${out.take(200)}") } }
            calls.forEachIndexed { n, c -> messages += ChatMessage.tool(c.id, results[n].first, results[n].second) }
            reply.toolCalls.drop(maxToolCallsPerStep).forEach { c -> messages += ChatMessage.tool(c.id, "Not run: at most $maxToolCallsPerStep tool calls are allowed per step.", true) }
            steps += AgentStep(i, reply.content, calls, results)
        }
        return AgentResult(steps.lastOrNull()?.modelText ?: "", steps, messages, Usage(inTokens, outTokens), "max_steps")
    }
}

class AiOptions {
    var model: ChatModel = FakeChatModel.scripted(ChatMessage.assistant("No model is configured: AiModule.forRoot { model = AnthropicModel(...) }"))
    var embeddings: EmbeddingModel? = null
    var vectorStore: VectorStore = InMemoryVectorStore()
}

/** Injectable entry point: the configured model, plus a tool registry built from the container's `@AiTool` methods. */
@Provided
class AiService(val model: ChatModel, val tools: ToolRegistry, val embeddings: EmbeddingModel?, val vectors: VectorStore) {
    fun chat(prompt: String, system: String? = null): String = model.chat(ChatRequest(listOf(ChatMessage.user(prompt)), system)).message.content
    fun agent(system: String? = null, maxSteps: Int = 10) = Agent(model, tools, system, maxSteps)
    fun knowledgeBase(): KnowledgeBase = KnowledgeBase(embeddings ?: throw KestException("No embedding model is configured: AiModule.forRoot { embeddings = OpenAiEmbeddings(...) }"), vectors)
}

@Module(global = true)
class AiModule {
    companion object {
        @JvmStatic fun register(configure: AiOptions.() -> Unit): DynamicModule = forRoot(configure)
        @JvmStatic fun registerAsync(configure: AiOptions.(io.kest.core.Resolver) -> Unit): DynamicModule = forRootAsync(configure)
        /** `import(AiModule.forRoot { model = AnthropicModel(env("ANTHROPIC_API_KEY")); embeddings = OpenAiEmbeddings(env("OPENAI_API_KEY")) })` */
        @JvmStatic fun forRoot(configure: AiOptions.() -> Unit): DynamicModule {
            val o = AiOptions().apply(configure)
            return DynamicModule(AiModule::class, listOf(
                ProviderDef(type = AiService::class, factory = { r -> AiService(o.model, ToolRegistry(r.get(Container::class)), o.embeddings, o.vectorStore) }),
                ProviderDef(type = ChatModel::class, factory = { o.model }),
            ))
        }
        @JvmStatic fun forRootAsync(configure: AiOptions.(Resolver) -> Unit): DynamicModule =
            DynamicModule.async(AiModule::class, listOf(AiService::class, ChatModel::class)) { r -> forRoot { configure(r) } }
    }
}
