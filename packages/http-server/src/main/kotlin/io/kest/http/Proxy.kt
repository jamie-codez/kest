package io.kest.http

import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest as JRequest
import java.net.http.HttpResponse as JResponse
import java.time.Duration

/**
 * Sends a request to another HTTP server and returns its answer: the glue between a Kest API and a front end (Next.js, Nuxt, a single-page app server) so both are served from ONE address.
 * Hop-by-hop headers are dropped, `X-Forwarded-For`, `-Host` and `-Proto` are added, redirects are passed to the client (not followed), the body is buffered (no streaming), and
 * `Set-Cookie` headers keep their separate values. An unreachable upstream answers 502, a slow one 504.
 */
class ReverseProxy @JvmOverloads constructor(private val target: String, private val timeout: Duration = Duration.ofSeconds(30)) {
    private val base = URI(target.trimEnd('/'))
    private val client: HttpClient = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(5)).build()
    private val dropRequest = setOf("host", "connection", "keep-alive", "proxy-authenticate", "proxy-authorization", "te", "trailer", "transfer-encoding", "upgrade", "content-length", "expect")
    private val dropResponse = setOf("connection", "keep-alive", "proxy-authenticate", "proxy-authorization", "te", "trailer", "transfer-encoding", "upgrade", "content-length")

    fun forward(request: HttpRequest): HttpResponse {
        val query = if (request.query.isEmpty()) "" else "?" + request.query.entries.joinToString("&") { (k, vs) -> vs.joinToString("&") { v -> URLEncoder.encode(k, Charsets.UTF_8) + "=" + URLEncoder.encode(v, Charsets.UTF_8) } }
        val uri = URI(base.scheme + "://" + base.authority + base.path.trimEnd('/') + (if (request.path.startsWith("/")) request.path else "/" + request.path) + query)
        val body = if (request.method in setOf(HttpMethod.GET, HttpMethod.HEAD, HttpMethod.DELETE, HttpMethod.OPTIONS) && request.body.isEmpty()) JRequest.BodyPublishers.noBody() else JRequest.BodyPublishers.ofByteArray(request.body)
        val b = JRequest.newBuilder(uri).timeout(timeout).method(request.method.name, body)
        for ((name, values) in request.headers) if (name.lowercase() !in dropRequest) values.forEach { runCatching { b.header(name, it) } }
        request.header("host")?.let { b.header("x-forwarded-host", it) }
        b.header("x-forwarded-proto", request.header("x-forwarded-proto") ?: "http")
        b.header("x-forwarded-for", listOfNotNull(request.header("x-forwarded-for"), request.remoteAddress).joinToString(", ").ifEmpty { "unknown" })
        val res = try { client.send(b.build(), JResponse.BodyHandlers.ofByteArray()) }
            catch (e: java.net.http.HttpTimeoutException) { return error(504, "The upstream did not answer in time") }
            catch (e: java.io.IOException) { return error(502, "Bad gateway: cannot reach the upstream (${e.javaClass.simpleName})") }
        val headers = LinkedHashMap<String, String>(); val cookies = ArrayList<String>()
        for ((name, values) in res.headers().map()) {
            val n = name.lowercase()
            if (n in dropResponse) continue
            if (n == "set-cookie") cookies += values else headers[n] = values.joinToString(", ")
        }
        return HttpResponse(res.statusCode(), headers, res.body(), cookies)
    }

    private fun error(status: Int, message: String) = HttpResponse(status, mapOf("content-type" to "application/json"), """{"statusCode":$status,"message":${io.kest.core.Json.stringify(message)},"error":"${if (status == 504) "Gateway Timeout" else "Bad Gateway"}"}""".toByteArray())
}

/**
 * Serves everything that no Kest route answers from another server, so one address serves your API and your front end:
 * ```
 * app.http(adapter) { setGlobalPrefix("api"); useReverseProxy("http://localhost:3000") }       // /api/... is Kest, every other path is Next.js
 * ```
 * Kest routes and mounted endpoints win; only a request that would be a 404 is forwarded. [except] lists path prefixes that must stay a 404 from Kest (a mistyped `/api/...` should not return the front end's HTML).
 */
@JvmOverloads
fun HttpConfig.useReverseProxy(target: String, except: List<String> = listOf("/api"), timeout: Duration = Duration.ofSeconds(30)) {
    val proxy = ReverseProxy(target, timeout)
    val skip = except.map { "/" + it.trim('/') }
    fallback { request -> if (skip.any { request.path == it || request.path.startsWith("$it/") }) null else proxy.forward(request) }
}
