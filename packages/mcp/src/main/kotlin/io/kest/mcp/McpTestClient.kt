package io.kest.mcp

import io.kest.core.Container

/** One tool call's outcome: the text the model would read, and whether the tool reported an error. */
class McpToolResult(val text: String, val isError: Boolean)

/**
 * Talks to an [McpServer] in-process (no HTTP), for tests: what would an AI client see for this tool, resource or prompt?
 *
 * ```kotlin
 * val mcp = McpTestClient(module.get<McpServer>())
 * assertEquals(setOf("find_product"), mcp.tools().map { it["name"] }.toSet())
 * assertEquals("7", mcp.call("find_product", mapOf("sku" to "A1")).text)
 * ```
 */
class McpTestClient(private val server: McpServer) {
    constructor(container: Container, options: McpOptions = McpOptions()) : this(McpServer(container, options))
    private var next = 0

    /** Sends any JSON-RPC method and returns the `result`; a protocol error throws [McpServer.McpError] with its code. */
    @Suppress("UNCHECKED_CAST")
    fun request(method: String, params: Map<String, Any?> = emptyMap()): Map<String, Any?> {
        val reply = io.kest.core.runSuspend { server.handle(mapOf("jsonrpc" to "2.0", "id" to ++next, "method" to method, "params" to params)) } ?: error("no reply to $method")
        (reply["error"] as? Map<String, Any?>)?.let { throw McpServer.McpError((it["code"] as Number).toInt(), it["message"].toString()) }
        return reply["result"] as Map<String, Any?>
    }
    @Suppress("UNCHECKED_CAST") private fun list(method: String, key: String) = request(method)[key] as List<Map<String, Any?>>

    fun initialize(): Map<String, Any?> = request("initialize", mapOf("protocolVersion" to "2025-06-18"))
    fun tools(): List<Map<String, Any?>> = list("tools/list", "tools")
    fun resources(): List<Map<String, Any?>> = list("resources/list", "resources")
    fun prompts(): List<Map<String, Any?>> = list("prompts/list", "prompts")

    @Suppress("UNCHECKED_CAST")
    fun call(tool: String, arguments: Map<String, Any?> = emptyMap()): McpToolResult {
        val r = request("tools/call", mapOf("name" to tool, "arguments" to arguments))
        return McpToolResult(((r["content"] as List<Map<String, Any?>>).joinToString("\n") { it["text"].toString() }), r["isError"] == true)
    }
    @Suppress("UNCHECKED_CAST")
    fun read(uri: String): String = (request("resources/read", mapOf("uri" to uri))["contents"] as List<Map<String, Any?>>).joinToString("\n") { it["text"].toString() }
    @Suppress("UNCHECKED_CAST")
    fun prompt(name: String, arguments: Map<String, Any?> = emptyMap()): List<Pair<String, String>> =
        (request("prompts/get", mapOf("name" to name, "arguments" to arguments))["messages"] as List<Map<String, Any?>>).map { it["role"].toString() to (it["content"] as Map<String, Any?>)["text"].toString() }
}
