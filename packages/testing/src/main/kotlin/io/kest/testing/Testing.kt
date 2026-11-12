package io.kest.testing

import io.kest.core.Container
import io.kest.core.Kest
import io.kest.core.ModuleDescriptor
import io.kest.core.Overrides
import io.kest.http.HttpAdapter
import io.kest.http.HttpConfig
import io.kest.http.RunningServer
import io.kest.http.http
import io.kest.http.jdk.JdkHttpAdapter
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.reflect.KClass
import kotlin.reflect.typeOf

/** NestJS `Test.createTestingModule({...}).overrideProvider(...).compile()`. */
object Testing {
    inline fun <reified M : Any> createModule(noinline configure: Overrides.() -> Unit = {}): TestingModule =
        TestingModule(Kest.create(Kest.descriptorOf(M::class), configure))

    @JvmStatic fun createModule(module: Class<*>, configure: java.util.function.Consumer<Overrides>): TestingModule =
        TestingModule(Kest.create(module, configure))

    fun createModule(root: ModuleDescriptor, configure: Overrides.() -> Unit = {}) = TestingModule(Kest.create(root, configure))
}

class TestingModule(val container: Container) : AutoCloseable {
    inline fun <reified T : Any> get(): T = container.get(T::class)
    fun <T : Any> get(type: Class<T>): T = container.get(type)

    /** Starts the HTTP layer on a free port (`app.init()` + supertest). The server stops when this module closes. */
    @JvmOverloads
    fun startHttp(adapter: HttpAdapter = JdkHttpAdapter(0), configure: HttpConfig.() -> Unit = {}): TestServer {
        val server = container.http(adapter, null, configure)
        servers += server
        return TestServer(server)
    }

    private val servers = ArrayList<RunningServer>()
    override fun close() { servers.forEach { runCatching { it.stop() } }; container.close() }
}

class TestResponse(val status: Int, val headers: Map<String, List<String>>, val body: ByteArray) {
    val text: String get() = String(body)
    fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, true) }?.value?.firstOrNull()

    fun expectStatus(expected: Int): TestResponse { check(status == expected) { "expected status $expected but was $status: $text" }; return this }
    fun expectHeader(name: String, expected: String): TestResponse { check(header(name) == expected) { "expected header $name=$expected but was ${header(name)}" }; return this }
    fun expectBodyContains(fragment: String): TestResponse { check(fragment in text) { "expected the body to contain '$fragment' but it was: $text" }; return this }
}

/** A tiny HTTP client for tests: `server.get("/users").expectStatus(200)`. */
class TestServer(private val server: RunningServer) {
    private val client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()
    val port: Int get() = server.port
    val baseUrl: String get() = "http://localhost:${server.port}"

    @JvmOverloads fun get(path: String, headers: Map<String, String> = emptyMap()) = send("GET", path, null, headers)
    @JvmOverloads fun delete(path: String, headers: Map<String, String> = emptyMap()) = send("DELETE", path, null, headers)
    @JvmOverloads fun post(path: String, json: String? = null, headers: Map<String, String> = emptyMap()) = send("POST", path, json, headers)
    @JvmOverloads fun put(path: String, json: String? = null, headers: Map<String, String> = emptyMap()) = send("PUT", path, json, headers)
    @JvmOverloads fun patch(path: String, json: String? = null, headers: Map<String, String> = emptyMap()) = send("PATCH", path, json, headers)

    @JvmOverloads
    fun send(method: String, path: String, body: String?, headers: Map<String, String> = emptyMap()): TestResponse {
        val b = HttpRequest.newBuilder(URI("$baseUrl$path")).method(method, if (body == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(body))
        if (body != null && headers.keys.none { it.equals("content-type", true) }) b.header("content-type", "application/json")
        headers.forEach { (k, v) -> b.header(k, v) }
        val r = client.send(b.build(), HttpResponse.BodyHandlers.ofByteArray())
        return TestResponse(r.statusCode(), r.headers().map(), r.body())
    }
}
