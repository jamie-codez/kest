package store.pipeline

import io.kest.core.Kest
import io.kest.core.Threads
import io.kest.http.*
import io.kest.http.jdk.JdkHttpAdapter
import io.kest.http.netty.NettyHttpAdapter
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.io.ByteArrayInputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.zip.GZIPInputStream
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Runs every check against the JDK engine and the Netty engine: the pipeline must behave the same on both. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PipelineTest {
    private val client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()
    private lateinit var containers: List<io.kest.core.Container>
    private lateinit var servers: List<RunningServer>
    private lateinit var names: List<String>

    private fun configure(c: HttpConfig) = with(c) {
        enableVersioning(Versioning(VersioningType.URI))
        enableCors(CorsOptions(origins = listOf("http://a.test")))
        useCompression(100)
        useSecurityHeaders()
        useMiddleware(HeaderMiddleware::class, forRoutes = listOf("/pipe/**"))
        usePipes(FileValidationPipe(maxBytes = 1000, allowedTypes = setOf("text/plain")))
    }

    @BeforeAll fun start() {
        val cs = ArrayList<io.kest.core.Container>(); val ss = ArrayList<RunningServer>()
        for (adapter in listOf<HttpAdapter>(JdkHttpAdapter(0), NettyHttpAdapter(0))) {
            val c = Kest.create<PipeModule> { provide<Greeting> { Greeting("hi from a factory") } }
            cs += c; ss += c.http(adapter) { configure(this) }
        }
        containers = cs; servers = ss; names = listOf("jdk", "netty")
    }
    @AfterAll fun stop() { servers.forEach { it.stop() }; containers.forEach { it.close() } }

    private class Res(val status: Int, val body: ByteArray, val headers: java.net.http.HttpHeaders) {
        val text get() = String(body)
        fun h(name: String) = headers.firstValue(name).orElse(null)
    }
    private fun each(check: (call: (String, String, Map<String, String>, ByteArray?) -> Res, engine: String) -> Unit) {
        servers.forEachIndexed { i, s ->
            val call = { method: String, path: String, headers: Map<String, String>, body: ByteArray? ->
                val b = HttpRequest.newBuilder(URI("http://localhost:${s.port}$path")).method(method, if (body == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofByteArray(body))
                headers.forEach { (k, v) -> b.header(k, v) }
                val r = client.send(b.build(), HttpResponse.BodyHandlers.ofByteArray())
                Res(r.statusCode(), r.body(), r.headers())
            }
            try { check(call, names[i]) } catch (e: AssertionError) { throw AssertionError("[${names[i]}] ${e.message}", e) }
        }
    }
    private fun get(call: (String, String, Map<String, String>, ByteArray?) -> Res, path: String, h: Map<String, String> = emptyMap()) = call("GET", path, h, null)

    @Test fun `interceptor wraps the result, middleware decorates the response`() = each { call, _ ->
        val r = get(call, "/pipe/wrapped")
        assertEquals("""{"data":{"msg":"hello"}}""", r.text)
        assertEquals("1", r.h("x-mw"), "middleware bound to /pipe/** must run")
        assertEquals(null, get(call, "/v1/items").h("x-mw"), "and must not run elsewhere")
    }

    @Test fun `a filter turns an exception into a response and sees the handler`() = each { call, _ ->
        val r = get(call, "/pipe/teapot")
        assertEquals(418, r.status); assertTrue("short and stout" in r.text && "\"handler\":\"teapot\"" in r.text, r.text)
    }

    @Test fun `HttpCode SetHeader and Redirect decorators`() = each { call, _ ->
        val a = call("POST", "/pipe/accepted", emptyMap(), null)
        assertEquals(202, a.status); assertEquals("yes", a.h("x-custom"))
        val o = get(call, "/pipe/old")
        assertEquals(301, o.status); assertEquals("/pipe/wrapped", o.h("location"))
    }

    @Test fun `query lists, defaults, header defaults and ip`() = each { call, _ ->
        assertEquals("ids=[1, 2, 3] limit=10 xtra=none", get(call, "/pipe/params?ids=1&ids=2,3").text)
        assertEquals("ids=[] limit=5 xtra=z", get(call, "/pipe/params?limit=5", mapOf("xtra" to "z")).text)
        assertEquals(400, get(call, "/pipe/params?ids=abc").status)
        assertEquals("has-ip", get(call, "/pipe/ip").text)
    }

    @Test fun `cookies are read and set`() = each { call, _ ->
        val r = get(call, "/pipe/cookie", mapOf("cookie" to "seen=before"))
        assertEquals("before=before", r.text)
        val set = r.headers.allValues("set-cookie").single()
        assertTrue(set.startsWith("seen=yes%20please") && "HttpOnly" in set && "SameSite=Lax" in set, set)
    }

    @Test fun `multipart upload binds the file and the form fields, and the file pipe rejects bad files`() = each { call, _ ->
        fun multipart(filename: String, type: String, content: String): Pair<Map<String, String>, ByteArray> {
            val b = "----kestboundary"
            val body = "--$b\r\nContent-Disposition: form-data; name=\"title\"\r\n\r\nHello\r\n--$b\r\nContent-Disposition: form-data; name=\"count\"\r\n\r\n7\r\n" +
                "--$b\r\nContent-Disposition: form-data; name=\"doc\"; filename=\"$filename\"\r\nContent-Type: $type\r\n\r\n$content\r\n--$b--\r\n"
            return mapOf("content-type" to "multipart/form-data; boundary=$b") to body.toByteArray()
        }
        val ok = multipart("a.txt", "text/plain", "12345").let { call("POST", "/pipe/upload", it.first, it.second) }
        assertEquals("a.txt:5:text/plain:Hello:7", ok.text)
        val badType = multipart("a.png", "image/png", "x").let { call("POST", "/pipe/upload", it.first, it.second) }
        assertEquals(415, badType.status, badType.text)
        val tooBig = multipart("b.txt", "text/plain", "x".repeat(2000)).let { call("POST", "/pipe/upload", it.first, it.second) }
        assertEquals(413, tooBig.status, tooBig.text)
    }

    @Test fun `server-sent events and file downloads stream`() = each { call, _ ->
        val sse = get(call, "/pipe/sse")
        assertTrue(sse.h("content-type")!!.startsWith("text/event-stream"))
        assertEquals("event: t\ndata: tick 0\n\nevent: t\ndata: tick 1\n\nevent: t\ndata: tick 2\n\n", sse.text)
        val f = get(call, "/pipe/file")
        assertEquals("a,b\n1,2\n", f.text); assertEquals("attachment; filename=\"data.csv\"", f.h("content-disposition")); assertEquals("text/csv", f.h("content-type"))
    }

    @Test fun `a custom decorator brings its own interceptor and reads its own arguments`() = each { call, _ ->
        assertEquals("HELLO!!", get(call, "/pipe/shout").text)
    }

    @Test fun `URI versioning, global middleware and CORS`() = each { call, _ ->
        assertEquals("v1", get(call, "/v1/items").text); assertEquals("v2", get(call, "/v2/items").text)
        assertEquals(404, get(call, "/items").status)
        val pre = call("OPTIONS", "/pipe/wrapped", mapOf("origin" to "http://a.test", "access-control-request-method" to "POST", "access-control-request-headers" to "x-a"), null)
        assertEquals(204, pre.status); assertEquals("http://a.test", pre.h("access-control-allow-origin")); assertEquals("x-a", pre.h("access-control-allow-headers"))
        assertEquals(null, call("OPTIONS", "/pipe/wrapped", mapOf("origin" to "http://evil.test", "access-control-request-method" to "POST"), null).h("access-control-allow-origin"))
        assertEquals("http://a.test", get(call, "/v1/items", mapOf("origin" to "http://a.test")).h("access-control-allow-origin"))
    }

    @Test fun `compression and security headers`() = each { call, _ ->
        val r = get(call, "/pipe/big", mapOf("accept-encoding" to "gzip"))
        assertEquals("gzip", r.h("content-encoding"))
        assertTrue(String(GZIPInputStream(ByteArrayInputStream(r.body)).readAllBytes()).contains("xxxx"))
        assertEquals(null, get(call, "/pipe/big").h("content-encoding"), "no gzip unless the client asks")
        assertEquals("nosniff", r.h("x-content-type-options")); assertTrue(r.h("strict-transport-security") != null)
    }

    @Test fun `NonBlocking routes run on the I-O thread, the rest on virtual threads when the JVM has them, and blocking middleware disables the shortcut`() {
        fun threadOf(port: Int, path: String) = client.send(HttpRequest.newBuilder(URI("http://localhost:$port$path")).build(), HttpResponse.BodyHandlers.ofString()).body()
        // virtual threads exist from Java 21; on Java 11 to 20 the same work runs on a platform thread
        val virtual = if (Threads.virtualThreadsAvailable) "true" else "false"
        fun app(configure: HttpConfig.() -> Unit): Pair<io.kest.core.Container, RunningServer> {
            val c = Kest.create<PipeModule> { provide<Greeting> { Greeting("x") } }
            return c to c.http(NettyHttpAdapter(0), null, configure)
        }
        val (c1, plain) = app { enableCors(); useCompression(); useSecurityHeaders() }          // built-in middleware promises to be non-blocking
        val (c2, withMiddleware) = app { useMiddleware(HeaderMiddleware::class) }                // a middleware that makes no promise
        try {
            assertEquals(virtual, threadOf(plain.port, "/pipe/thread"), "default: a virtual thread on Java 21 and later")
            assertEquals("false", threadOf(plain.port, "/pipe/thread-nb"), "@NonBlocking: the I/O thread itself")
            assertEquals(virtual, threadOf(withMiddleware.port, "/pipe/thread-nb"), "middleware not declared non-blocking keeps even a @NonBlocking route off the I/O thread")
        } finally { plain.stop(); withMiddleware.stop(); c1.close(); c2.close() }
    }

    @Test fun `a factory provider (useFactory) is injected`() = each { call, _ -> assertEquals("hi from a factory", get(call, "/pipe/greet").text) }

    @Test fun `lifecycle hooks run in NestJS order`() {
        Lifecycle.events.clear()
        val c = Kest.create<PipeModule> { provide<Greeting> { Greeting("x") } }
        assertEquals(listOf("init", "bootstrap"), Lifecycle.events.toList())
        c.close("SIGTERM")
        assertEquals(listOf("init", "bootstrap", "destroy", "before:SIGTERM", "shutdown:SIGTERM"), Lifecycle.events.toList())
    }

    @Test fun `header versioning and a global prefix`() {
        val c = Kest.create<PipeModule> { provide<Greeting> { Greeting("x") } }
        val s = c.http(JdkHttpAdapter(0)) { enableVersioning(Versioning(VersioningType.HEADER, defaultVersion = "1")); setGlobalPrefix("api") }
        try {
            fun v(h: String?) = client.send(HttpRequest.newBuilder(URI("http://localhost:${s.port}/api/items")).also { if (h != null) it.header("x-api-version", h) }.build(), HttpResponse.BodyHandlers.ofString()).body()
            assertEquals("v1", v("1")); assertEquals("v2", v("2")); assertEquals("v1", v(null), "default version")
            assertEquals(404, client.send(HttpRequest.newBuilder(URI("http://localhost:${s.port}/items")).build(), HttpResponse.BodyHandlers.ofString()).statusCode())
        } finally { s.stop(); c.close() }
    }
}
