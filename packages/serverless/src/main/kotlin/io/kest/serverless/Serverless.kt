package io.kest.serverless

import io.kest.core.Container
import io.kest.core.Json
import io.kest.core.runSuspend
import io.kest.http.*
import java.util.Base64

/**
 * Runs the HTTP application behind AWS Lambda (API Gateway REST API, HTTP API v2, and Lambda function URLs): the whole pipeline (middleware, guards, pipes, filters, validation)
 * answers an event instead of a socket. Create it once per Lambda container, outside the handler, so start-up cost is paid once.
 * ```
 * class Handler : RequestStreamHandler {
 *     override fun handleRequest(input: InputStream, output: OutputStream, context: Context) = output.write(app.handle(input.readBytes().decodeToString()).encodeToByteArray())
 *     companion object { val app = ServerlessHttp(Kest.create<AppModule>()) { enableCors() } }
 * }
 * ```
 * Start-up time matters in serverless: compile-time wiring means no classpath scanning or reflection at start, but a JVM still needs hundreds of milliseconds; use SnapStart or provisioned concurrency
 * for latency-sensitive functions. WebSocket, Server-Sent Events and other streaming responses are not supported (a streamed body is collected and returned whole).
 */
class ServerlessHttp(container: Container, codec: Codec? = null, configure: HttpConfig.() -> Unit = {}) {
    private lateinit var app: HttpApplication
    init {
        container.http(object : HttpAdapter {
            override fun start(app: HttpApplication): RunningServer { this@ServerlessHttp.app = app; return object : RunningServer { override val port = 0; override fun stop() {} } }
        }, codec, configure)
    }

    /** One API Gateway / function URL event in, the response document out (both JSON text). */
    fun handle(eventJson: String): String {
        val event = Json.parseObject(eventJson)
        val v2 = event["version"] == "2.0" || event.containsKey("rawPath")
        @Suppress("UNCHECKED_CAST") val ctxHttp = (event["requestContext"] as? Map<String, Any?>)?.get("http") as? Map<String, Any?>
        val method = ((if (v2) ctxHttp?.get("method") else event["httpMethod"]) as? String ?: "GET").uppercase()
        val path = (if (v2) event["rawPath"] else event["path"]) as? String ?: "/"
        val query = LinkedHashMap<String, MutableList<String>>()
        if (v2) (event["rawQueryString"] as? String)?.takeIf { it.isNotEmpty() }?.split('&')?.forEach { kv -> query.getOrPut(dec(kv.substringBefore('='))) { ArrayList() } += dec(kv.substringAfter('=', "")) }
        else {
            @Suppress("UNCHECKED_CAST") (event["multiValueQueryStringParameters"] as? Map<String, List<Any?>>)?.forEach { (k, v) -> query[k] = v.map { it.toString() }.toMutableList() }
            @Suppress("UNCHECKED_CAST") if (query.isEmpty()) (event["queryStringParameters"] as? Map<String, Any?>)?.forEach { (k, v) -> query[k] = mutableListOf(v.toString()) }
        }
        val headers = LinkedHashMap<String, List<String>>()
        @Suppress("UNCHECKED_CAST") (event["multiValueHeaders"] as? Map<String, List<Any?>>)?.forEach { (k, v) -> headers[k.lowercase()] = v.map { it.toString() } }
        @Suppress("UNCHECKED_CAST") (event["headers"] as? Map<String, Any?>)?.forEach { (k, v) -> headers.putIfAbsent(k.lowercase(), listOf(v.toString())) }
        if (v2) (event["cookies"] as? List<*>)?.takeIf { it.isNotEmpty() }?.let { headers["cookie"] = listOf(it.joinToString("; ")) }
        val raw = event["body"] as? String
        val body = if (raw == null) ByteArray(0) else if (event["isBase64Encoded"] == true) Base64.getDecoder().decode(raw) else raw.toByteArray(Charsets.UTF_8)
        val source = (ctxHttp?.get("sourceIp") ?: ((event["requestContext"] as? Map<*, *>)?.get("identity") as? Map<*, *>)?.get("sourceIp")) as? String
        val res = try { runSuspend { app.handle(HttpRequest(HttpMethod.valueOf(method), path, query, headers, body, source)) } }
            catch (e: IllegalArgumentException) { HttpResponse(400, mapOf("content-type" to "application/json"), """{"statusCode":400,"message":"Unsupported method $method","error":"Bad Request"}""".toByteArray()) }
        val bytes = res.body
        val type = res.headers.entries.firstOrNull { it.key.equals("content-type", true) }?.value ?: ""
        val text = type.startsWith("text/") || "json" in type || "xml" in type || "javascript" in type || type.isEmpty()
        val binary = res.headers.keys.any { it.equals("content-encoding", true) } || !text
        val out = linkedMapOf<String, Any?>("statusCode" to res.status, "headers" to res.headers.filterKeys { !it.equals("content-length", true) && !it.equals("transfer-encoding", true) },
            "body" to if (binary) Base64.getEncoder().encodeToString(bytes) else String(bytes, Charsets.UTF_8), "isBase64Encoded" to binary)
        if (res.setCookies.isNotEmpty()) { if (v2) out["cookies"] = res.setCookies else out["multiValueHeaders"] = mapOf("set-cookie" to res.setCookies) }
        return Json.stringify(out)
    }
    private fun dec(s: String) = java.net.URLDecoder.decode(s, Charsets.UTF_8)
}
