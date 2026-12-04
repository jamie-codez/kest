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
        @JvmStatic fun forRootAsync(configure: HttpClientOptions.(io.kest.core.Resolver) -> Unit): DynamicModule = registerAsync(configure)
        @JvmStatic fun registerAsync(configure: HttpClientOptions.(io.kest.core.Resolver) -> Unit): DynamicModule =
            DynamicModule.async(HttpClientModule::class, listOf(HttpClientService::class)) { r -> register { configure(r) } }
        @JvmStatic fun register(configure: HttpClientOptions.() -> Unit): DynamicModule {
            val o = HttpClientOptions().apply(configure)
            return DynamicModule(HttpClientModule::class, listOf(ProviderDef(type = HttpClientService::class, factory = { r -> HttpClientService(o) { r.getOrNull(Codec::class) } })))
        }
        @JvmStatic fun register(configure: java.util.function.Consumer<HttpClientOptions>): DynamicModule = register { configure.accept(this) }
        /** The name the other Kest modules use for [register]: `HttpClientModule.forRoot { baseUrl = "..." }`. */
        @JvmStatic fun forRoot(configure: HttpClientOptions.() -> Unit): DynamicModule = register(configure)
    }
}

/**
 * Several named HTTP clients in one application, each with its own base URL, headers, timeouts, retries and interceptors:
 * one for Google, one for Twitter, and so on. Inject the registry and pick one by name:
 *
 * ```
 * HttpClientsModule.register {
 *     client("google") { baseUrl = "https://www.googleapis.com"; header("authorization", "Bearer $token") }
 *     client("twitter") { baseUrl = "https://api.twitter.com"; retries = 2 }
 * }
 * // in a service
 * val clients by inject<HttpClients>()
 * clients["google"].get("/oauth2/v3/userinfo")
 * ```
 */
@io.kest.core.Provided   // registered by HttpClientsModule, so a constructor can take it
class HttpClients internal constructor(private val clients: Map<String, HttpClientService>) {
    /** The client registered under [name]. An unknown name fails with the names that exist, rather than returning nothing. */
    operator fun get(name: String): HttpClientService =
        clients[name] ?: throw io.kest.core.KestException("No HTTP client named '$name'. Registered: ${clients.keys}")

    /** The names registered, in registration order. */
    fun names(): Set<String> = clients.keys

    operator fun contains(name: String): Boolean = name in clients
}

/** The clients to register, each configured on its own. [defaults] apply to every client before its own settings. */
class HttpClientsOptions {
    internal val clients = LinkedHashMap<String, HttpClientOptions>()
    private var defaults: HttpClientOptions.() -> Unit = {}

    /** Settings every client starts from, such as a default timeout or a shared header. A client's own settings win. */
    fun defaults(configure: HttpClientOptions.() -> Unit) { defaults = configure }

    fun client(name: String, configure: HttpClientOptions.() -> Unit = {}) {
        require(name.isNotBlank()) { "a client needs a name" }
        require(name !in clients) { "a client named '$name' is registered twice" }
        clients[name] = HttpClientOptions().apply(defaults).apply(configure)
    }
}

/** NestJS `HttpModule.register` for several clients, the way `ClientsModule` registers several microservice clients. */
@Module(global = true)
class HttpClientsModule {
    companion object {
        @JvmStatic fun register(configure: HttpClientsOptions.() -> Unit): DynamicModule = registerAsync { HttpClientsOptions().apply(configure) }

        /** The clients are configured from the container, for example from a `ConfigService` (base URLs and keys from the environment). */
        @JvmStatic fun registerAsync(configure: (io.kest.core.Resolver) -> HttpClientsOptions): DynamicModule =
            DynamicModule(HttpClientsModule::class, listOf(ProviderDef(type = HttpClients::class, factory = { r ->
                val o = configure(r)
                HttpClients(o.clients.mapValues { (_, opts) -> HttpClientService(opts) { r.getOrNull(Codec::class) } })
            })))

        @JvmStatic fun register(configure: java.util.function.Consumer<HttpClientsOptions>): DynamicModule = register { configure.accept(this) }

        /** The name the other Kest modules use for [register]: `HttpClientsModule.forRoot { client("google") { ... } }`. */
        @JvmStatic fun forRoot(configure: HttpClientsOptions.() -> Unit): DynamicModule = register(configure)
        /** The name the other Kest modules use for [registerAsync]. */
        @JvmStatic fun forRootAsync(configure: (io.kest.core.Resolver) -> HttpClientsOptions): DynamicModule = registerAsync(configure)
        /** The typed form: `HttpClientsModule.forRootAsync<ConfigService> { config -> client("google") { ... } }`. */
        @kotlin.jvm.JvmName("typedForRootAsync")
        inline fun <reified A : Any> forRootAsync(crossinline configure: HttpClientsOptions.(A) -> Unit): DynamicModule =
            registerAsync { r -> HttpClientsOptions().apply { configure(r.get(A::class)) } }
        @JvmStatic fun forRoot(configure: java.util.function.Consumer<HttpClientsOptions>): DynamicModule = register(configure)
    }
}
