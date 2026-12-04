package io.kest.mcp

import io.kest.core.*
import io.kest.http.HttpMethod
import io.kest.http.HttpRequest
import io.kest.http.HttpResponse
import io.kest.http.Middleware
import kotlin.reflect.KClass
import kotlin.reflect.KType

/**
 * Model Context Protocol, the way AI assistants (Claude, IDE agents) call into your application. Mark provider methods and they are served as tools, resources and prompts:
 * ```
 * @Injectable class Inventory(private val repo: ProductRepository) {
 *     @McpTool("find_product", "Looks a product up by SKU") fun find(sku: String): Product? = repo.findBySku(sku)
 *     @McpResource("inventory://low-stock", "Products running low", "application/json") fun lowStock() = repo.lowStock()
 *     @McpPrompt("restock_plan", "Drafts a restock plan") fun plan(category: String) = "Plan a restock for $category using the inventory://low-stock resource."
 * }
 * startHttp(NettyHttpAdapter(8080)) { useMiddleware(mcp.middleware("/mcp")) }
 * ```
 * Parameter names become the tool's input schema (non-nullable parameters are required); the return value is sent as text (JSON for objects).
 */
@Discoverable @Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class McpTool(val name: String = "", val description: String = "", val readOnly: Boolean = false, val destructive: Boolean = false)

@Discoverable @Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class McpResource(val uri: String, val name: String = "", val mimeType: String = "application/json", val description: String = "")

@Discoverable @Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class McpPrompt(val name: String = "", val description: String = "")

/** A prompt result with several messages. A plain String return becomes one user message. */
class PromptMessage(val role: String, val text: String)

class McpOptions {
    var name = "kest-app"
    var version = "1.0.0"
    var instructions: String? = null
    /** Require `Authorization: Bearer <token>`. */
    var bearerToken: String? = null
    /** Custom check, run after the token check. */
    var authorize: (HttpRequest) -> Boolean = { true }
    /** When a browser sends an `Origin` header it must be listed (protects a local server from DNS rebinding). Empty: any. */
    var allowedOrigins: Set<String> = emptySet()
    internal val tools = LinkedHashMap<String, Entry>(); internal val resources = LinkedHashMap<String, Entry>(); internal val prompts = LinkedHashMap<String, Entry>()
    internal class Entry(val info: Map<String, Any?>, val run: suspend (Map<String, Any?>) -> Any?)

    /** A tool without an annotated method: `tool("echo", "Repeats text", mapOf("text" to "string")) { args -> args["text"] }`. Types: string, integer, number, boolean. */
    fun tool(name: String, description: String, params: Map<String, String> = emptyMap(), run: suspend (Map<String, Any?>) -> Any?) {
        tools[name] = Entry(mapOf("name" to name, "description" to description, "inputSchema" to mapOf("type" to "object", "properties" to params.mapValues { mapOf("type" to it.value) }, "required" to params.keys.toList())), run)
    }
}

/** The protocol: JSON-RPC 2.0, MCP revision 2025-06-18 over a single HTTP endpoint. */
@Provided
class McpServer(private val container: Container?, private val options: McpOptions = McpOptions()) {
    private val log = Logger("Mcp")
    private val discovered by lazy { discover() }

    private fun discover(): Triple<Map<String, McpOptions.Entry>, Map<String, McpOptions.Entry>, Map<String, McpOptions.Entry>> {
        val tools = LinkedHashMap(options.tools); val resources = LinkedHashMap(options.resources); val prompts = LinkedHashMap(options.prompts)
        container?.methodsWith(McpTool::class)?.forEach { b ->
            val a = b.annotation; val name = a.name.ifEmpty { b.method.name }
            val props = LinkedHashMap<String, Any?>(); val required = ArrayList<String>()
            b.method.params.forEach { p -> props[p.name] = schema(p.type); if (!p.type.isMarkedNullable) required += p.name }
            val annotations = mapOf("readOnlyHint" to a.readOnly, "destructiveHint" to a.destructive)
            tools[name] = McpOptions.Entry(mapOf("name" to name, "description" to a.description, "inputSchema" to mapOf("type" to "object", "properties" to props, "required" to required), "annotations" to annotations)) { args -> b.invoke(*b.method.params.map { p -> convert(args[p.name], p.type, p.name) }.toTypedArray()) }
        }
        container?.methodsWith(McpResource::class)?.forEach { b ->
            val a = b.annotation
            resources[a.uri] = McpOptions.Entry(mapOf("uri" to a.uri, "name" to a.name.ifEmpty { b.method.name }, "description" to a.description, "mimeType" to a.mimeType)) { _ -> b.invoke() }
        }
        container?.methodsWith(McpPrompt::class)?.forEach { b ->
            val a = b.annotation; val name = a.name.ifEmpty { b.method.name }
            prompts[name] = McpOptions.Entry(mapOf("name" to name, "description" to a.description, "arguments" to b.method.params.map { mapOf("name" to it.name, "required" to !it.type.isMarkedNullable) })) { args -> b.invoke(*b.method.params.map { p -> convert(args[p.name], p.type, p.name) }.toTypedArray()) }
        }
        return Triple(tools, resources, prompts)
    }

    private fun schema(t: KType): Map<String, Any?> {
        val c = t.classifier as? KClass<*> ?: return mapOf("type" to "string")
        return when {
            c == String::class -> mapOf("type" to "string")
            c == Int::class || c == Long::class || c == Short::class || c == Byte::class -> mapOf("type" to "integer")
            c == Double::class || c == Float::class -> mapOf("type" to "number")
            c == Boolean::class -> mapOf("type" to "boolean")
            c == List::class || c == Set::class -> mapOf("type" to "array", "items" to (t.arguments.firstOrNull()?.type?.let(::schema) ?: emptyMap()))
            c == Map::class -> mapOf("type" to "object")
            c.java.isEnum -> mapOf("type" to "string", "enum" to c.java.enumConstants.map { (it as Enum<*>).name })
            else -> mapOf("type" to "object")
        }
    }

    private fun convert(v: Any?, t: KType, name: String): Any? {
        if (v == null) { if (t.isMarkedNullable) return null; throw McpError(-32602, "Missing argument '$name'") }
        val c = t.classifier as? KClass<*> ?: return v
        return try { when {
            c == String::class -> v.toString(); c == Int::class -> (v as Number).toInt(); c == Long::class -> (v as Number).toLong(); c == Short::class -> (v as Number).toShort()
            c == Double::class -> (v as Number).toDouble(); c == Float::class -> (v as Number).toFloat(); c == Boolean::class -> v as Boolean
            c == Set::class -> (v as List<*>).toSet(); c.java.isEnum -> c.java.enumConstants.first { (it as Enum<*>).name.equals(v.toString(), true) }
            else -> v
        } } catch (e: ClassCastException) { throw McpError(-32602, "Argument '$name' must be ${schema(t)["type"]}") } catch (e: NoSuchElementException) { throw McpError(-32602, "Argument '$name' is not one of ${schema(t)["enum"]}") }
    }

    class McpError(val code: Int, message: String) : RuntimeException(message)

    /** Answers one JSON-RPC message; null for a notification (nothing to send back). */
    suspend fun handle(message: Map<String, Any?>): Map<String, Any?>? {
        val id = message["id"]; val method = message["method"] as? String ?: return error(id, -32600, "Invalid request")
        if (id == null) return null
        @Suppress("UNCHECKED_CAST") val params = message["params"] as? Map<String, Any?> ?: emptyMap()
        return try { mapOf("jsonrpc" to "2.0", "id" to id, "result" to dispatch(method, params)) }
        catch (e: McpError) { error(id, e.code, e.message ?: "error") }
        catch (e: Throwable) { log.error("$method failed: $e", e); error(id, -32603, "Internal error") }
    }

    private fun error(id: Any?, code: Int, message: String) = mapOf("jsonrpc" to "2.0", "id" to id, "error" to mapOf("code" to code, "message" to message))

    @Suppress("UNCHECKED_CAST")
    private suspend fun dispatch(method: String, params: Map<String, Any?>): Any? {
        val (tools, resources, prompts) = discovered
        return when (method) {
            "initialize" -> mapOf("protocolVersion" to ((params["protocolVersion"] as? String)?.takeIf { it in SUPPORTED } ?: SUPPORTED.first()),
                "capabilities" to buildMap<String, Any?> { if (tools.isNotEmpty()) put("tools", mapOf("listChanged" to false)); if (resources.isNotEmpty()) put("resources", mapOf("listChanged" to false, "subscribe" to false)); if (prompts.isNotEmpty()) put("prompts", mapOf("listChanged" to false)) },
                "serverInfo" to mapOf("name" to options.name, "version" to options.version)) + (options.instructions?.let { mapOf("instructions" to it) } ?: emptyMap())
            "ping" -> emptyMap<String, Any?>()
            "tools/list" -> mapOf("tools" to tools.values.map { it.info })
            "tools/call" -> {
                val tool = tools[params["name"] as? String] ?: throw McpError(-32602, "Unknown tool '${params["name"]}'")
                try {
                    val out = tool.run(params["arguments"] as? Map<String, Any?> ?: emptyMap())
                    mapOf("content" to listOf(mapOf("type" to "text", "text" to text(out))), "isError" to false)
                } catch (e: McpError) { throw e } catch (e: Throwable) { mapOf("content" to listOf(mapOf("type" to "text", "text" to (e.message ?: e.javaClass.simpleName))), "isError" to true) }
            }
            "resources/list" -> mapOf("resources" to resources.values.map { it.info })
            "resources/read" -> {
                val uri = params["uri"] as? String; val r = resources[uri] ?: throw McpError(-32002, "Resource not found: $uri")
                mapOf("contents" to listOf(mapOf("uri" to uri, "mimeType" to r.info["mimeType"], "text" to text(r.run(emptyMap())))))
            }
            "prompts/list" -> mapOf("prompts" to prompts.values.map { it.info })
            "prompts/get" -> {
                val p = prompts[params["name"] as? String] ?: throw McpError(-32602, "Unknown prompt '${params["name"]}'")
                val out = p.run(params["arguments"] as? Map<String, Any?> ?: emptyMap())
                val msgs = when (out) { is PromptMessage -> listOf(out); is List<*> -> out.map { it as PromptMessage }; else -> listOf(PromptMessage("user", text(out))) }
                mapOf("description" to p.info["description"], "messages" to msgs.map { mapOf("role" to it.role, "content" to mapOf("type" to "text", "text" to it.text)) })
            }
            else -> throw McpError(-32601, "Method not found: $method")
        }
    }

    private fun text(v: Any?): String = when (v) { null -> "null"; is String -> v; is Unit -> "ok"; else -> Json.stringify(v.let(::plain)) }

    /** Turns data classes into maps so they serialise as JSON objects. */
    private fun plain(v: Any?): Any? = when (v) {
        null, is String, is Number, is Boolean -> v
        is Map<*, *> -> v.entries.associate { it.key.toString() to plain(it.value) }
        is Iterable<*> -> v.map(::plain)
        is Enum<*> -> v.name
        else -> {
            // declaration order of the fields, so the JSON is stable; a property without a field falls back to its getter
            val out = LinkedHashMap<String, Any?>()
            var c: Class<*>? = v.javaClass
            val chain = generateSequence(c) { it.superclass }.takeWhile { it != Any::class.java }.toList().asReversed()
            for (k in chain) for (f in k.declaredFields) {
                if (java.lang.reflect.Modifier.isStatic(f.modifiers) || f.isSynthetic) continue
                val cap = f.name.replaceFirstChar { it.uppercase() }
                val getter = runCatching { v.javaClass.getMethod("get$cap") }.getOrNull() ?: runCatching { v.javaClass.getMethod("is$cap") }.getOrNull()
                out[f.name] = plain(if (getter != null) getter.invoke(v) else f.also { it.isAccessible = true }.get(v))
            }
            out
        }
    }

    /** Mount it: `useMiddleware(mcp.middleware("/mcp"))`. Accepts POSTed JSON-RPC (single or batch). */
    fun middleware(path: String = "/mcp") = Middleware { request, next ->
        if (request.path.trimEnd('/') != path.trimEnd('/')) return@Middleware next(request)
        val origin = request.header("origin")
        if (origin != null && options.allowedOrigins.isNotEmpty() && origin !in options.allowedOrigins) return@Middleware plain(403, "Origin not allowed")
        options.bearerToken?.let { t -> if (request.header("authorization") != "Bearer $t") return@Middleware HttpResponse(401, mapOf("www-authenticate" to "Bearer", "content-type" to "application/json"), """{"error":"unauthorized"}""".toByteArray()) }
        if (!options.authorize(request)) return@Middleware plain(403, "Forbidden")
        if (request.method != HttpMethod.POST) return@Middleware HttpResponse(405, mapOf("allow" to "POST"))
        val body = try { Json.parse(String(request.body, Charsets.UTF_8)) } catch (e: Exception) { return@Middleware json(error(null, -32700, "Parse error")) }
        @Suppress("UNCHECKED_CAST")
        when (body) {
            is Map<*, *> -> handle(body as Map<String, Any?>)?.let(::json) ?: HttpResponse(202)
            is List<*> -> body.mapNotNull { handle(it as? Map<String, Any?> ?: return@mapNotNull error(null, -32600, "Invalid request")) }.let { if (it.isEmpty()) HttpResponse(202) else json(it) }
            else -> json(error(null, -32600, "Invalid request"))
        }
    }
    private fun json(v: Any?) = HttpResponse(200, mapOf("content-type" to "application/json"), Json.stringify(v).toByteArray())
    private fun plain(status: Int, m: String) = HttpResponse(status, mapOf("content-type" to "text/plain"), m.toByteArray())

    private companion object { val SUPPORTED = listOf("2025-06-18", "2025-03-26", "2024-11-05") }
}

@Module(global = true)
class McpModule {
    companion object {
        @JvmStatic fun register(configure: McpOptions.() -> Unit = {}): DynamicModule = forRoot(configure)
        @JvmStatic fun forRootAsync(configure: McpOptions.(io.kest.core.Resolver) -> Unit): DynamicModule =
            DynamicModule.async(McpModule::class, listOf(McpServer::class)) { r -> forRoot { configure(r) } }
        @JvmStatic fun registerAsync(configure: McpOptions.(io.kest.core.Resolver) -> Unit): DynamicModule = forRootAsync(configure)
        @JvmStatic fun forRoot(configure: McpOptions.() -> Unit = {}): DynamicModule {
            val options = McpOptions().apply(configure)
            return DynamicModule(McpModule::class, listOf(ProviderDef(type = McpServer::class, factory = { r -> McpServer(r.get(Container::class), options) })))
        }
    }
}
