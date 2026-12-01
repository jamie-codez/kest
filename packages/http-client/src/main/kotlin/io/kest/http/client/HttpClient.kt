package io.kest.http.client

import io.kest.core.DynamicModule
import io.kest.core.Module
import io.kest.core.ProviderDef
import io.kest.http.Codec
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient as JdkClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlin.reflect.KType
import kotlin.reflect.typeOf

class ClientRequest(val method: String, val url: String, val headers: Map<String, String>, val body: ByteArray?)

class ClientResponse(val status: Int, val headers: Map<String, List<String>>, val bytes: ByteArray, private val codec: () -> Codec?) {
    val ok: Boolean get() = status in 200..299
    val text: String get() = String(bytes)
    fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, true) }?.value?.firstOrNull()
    @Suppress("UNCHECKED_CAST") fun <T> json(type: KType): T = (codec() ?: throw IllegalStateException("No JSON codec available")).decode(bytes, type) as T
    inline fun <reified T> json(): T = json(typeOf<T>())
    /** Throws [HttpStatusException] unless the status is 2xx. */
    fun ensureOk(): ClientResponse = if (ok) this else throw HttpStatusException(status, text)
}

class HttpStatusException(val status: Int, val body: String) : RuntimeException("HTTP $status: ${body.take(200)}"), io.kest.core.HasStatusCode {
    override val statusCode: Int get() = status
}

/** Wraps a call: add headers, log, sign, measure. Call `next(request)` to continue. */
fun interface ClientInterceptor { fun intercept(request: ClientRequest, next: (ClientRequest) -> ClientResponse): ClientResponse }

class HttpClientOptions {
    var baseUrl: String = ""
    var timeout: Duration = Duration.ofSeconds(10)
    var connectTimeout: Duration = Duration.ofSeconds(5)
    val headers = LinkedHashMap<String, String>()
    /** Extra attempts after a failed one (network error or 5xx). */
    var retries: Int = 0
    var retryDelay: Duration = Duration.ofMillis(200)
    internal val interceptors = ArrayList<ClientInterceptor>()
    fun header(name: String, value: String) { headers[name] = value }
    fun interceptor(i: ClientInterceptor) { interceptors += i }
}

/** NestJS `HttpService`, over `java.net.http`. Calls block (cheap on virtual threads). Bodies that are not String/ByteArray are sent as JSON. */
@io.kest.core.Provided
class HttpClientService(private val o: HttpClientOptions, private val codec: () -> Codec?) {
    private val client = JdkClient.newBuilder().connectTimeout(o.connectTimeout).followRedirects(JdkClient.Redirect.NORMAL).build()

    @JvmOverloads fun get(path: String, query: Map<String, Any?> = emptyMap(), headers: Map<String, String> = emptyMap()) = request("GET", path, null, headers, query)
    @JvmOverloads fun delete(path: String, headers: Map<String, String> = emptyMap()) = request("DELETE", path, null, headers)
    @JvmOverloads fun post(path: String, body: Any? = null, headers: Map<String, String> = emptyMap()) = request("POST", path, body, headers)
    @JvmOverloads fun put(path: String, body: Any? = null, headers: Map<String, String> = emptyMap()) = request("PUT", path, body, headers)
    @JvmOverloads fun patch(path: String, body: Any? = null, headers: Map<String, String> = emptyMap()) = request("PATCH", path, body, headers)

    @JvmOverloads
    fun request(method: String, path: String, body: Any? = null, headers: Map<String, String> = emptyMap(), query: Map<String, Any?> = emptyMap()): ClientResponse {
        val qs = query.filterValues { it != null }.entries.joinToString("&") { (k, v) -> URLEncoder.encode(k, Charsets.UTF_8) + "=" + URLEncoder.encode(v.toString(), Charsets.UTF_8) }
        val url = (if (path.startsWith("http://") || path.startsWith("https://")) path else o.baseUrl.trimEnd('/') + "/" + path.trimStart('/')) + (if (qs.isEmpty()) "" else (if ('?' in path) "&" else "?") + qs)
        val hs = LinkedHashMap(o.headers).also { it.putAll(headers) }
        val bytes: ByteArray? = when (body) {
            null -> null
            is ByteArray -> body
            is String -> body.toByteArray()
            else -> (codec() ?: throw IllegalStateException("No JSON codec available to encode the body")).encode(body, null).also { hs.putIfAbsent("content-type", "application/json") }
        }
        val chain = o.interceptors.foldRight({ r: ClientRequest -> execute(r) }) { i, next -> { r: ClientRequest -> i.intercept(r, next) } }
        return chain(ClientRequest(method, url, hs, bytes))
    }

    private fun execute(r: ClientRequest): ClientResponse {
        var attempt = 0
        while (true) {
            try {
                val b = HttpRequest.newBuilder(URI(r.url)).timeout(o.timeout)
                    .method(r.method, if (r.body == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofByteArray(r.body))
                r.headers.forEach { (k, v) -> b.header(k, v) }
                val res = client.send(b.build(), HttpResponse.BodyHandlers.ofByteArray())
                if (res.statusCode() >= 500 && attempt < o.retries) { attempt++; Thread.sleep(o.retryDelay.toMillis() * (1L shl (attempt - 1))); continue }
                return ClientResponse(res.statusCode(), res.headers().map(), res.body(), codec)
            } catch (e: IOException) {
                if (attempt >= o.retries) throw e
                attempt++; Thread.sleep(o.retryDelay.toMillis() * (1L shl (attempt - 1)))
            }
        }
    }
}

/** NestJS `HttpModule.register(...)`. */
@Module(global = true)
class HttpClientModule {
    companion object {
        @JvmStatic fun register(configure: HttpClientOptions.() -> Unit): DynamicModule {
            val o = HttpClientOptions().apply(configure)
            return DynamicModule(HttpClientModule::class, listOf(ProviderDef(type = HttpClientService::class, factory = { r -> HttpClientService(o) { r.getOrNull(Codec::class) } })))
        }
        @JvmStatic fun register(configure: java.util.function.Consumer<HttpClientOptions>): DynamicModule = register { configure.accept(this) }
    }
}
