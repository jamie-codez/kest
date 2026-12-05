package plat

import com.sun.net.httpserver.HttpServer
import io.kest.core.*
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.*
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import kotlin.test.*

@Controller("/hello") class ProxyHello { @Get fun hello() = "from kest" }
@Module(imports = [JacksonJsonModule::class], controllers = [ProxyHello::class]) class ProxyApp

class ReverseProxyTest {
    private fun upstream(): HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            val body = String(ex.requestBody.readAllBytes())
            when (ex.requestURI.path) {
                "/old" -> { ex.responseHeaders.add("location", "/new"); ex.sendResponseHeaders(302, -1) }
                "/gone" -> ex.sendResponseHeaders(404, -1)
                "/cookies" -> { ex.responseHeaders.add("set-cookie", "a=1; Path=/"); ex.responseHeaders.add("set-cookie", "b=2; Path=/"); ex.sendResponseHeaders(200, -1) }
                else -> {
                    val text = "${ex.requestMethod} ${ex.requestURI.rawPath}?${ex.requestURI.rawQuery} body=$body fwdHost=${ex.requestHeaders.getFirst("x-forwarded-host")} fwdProto=${ex.requestHeaders.getFirst("x-forwarded-proto")} custom=${ex.requestHeaders.getFirst("x-custom")} conn=${ex.requestHeaders.getFirst("x-forwarded-for")}"
                    ex.responseHeaders.add("content-type", "text/html"); ex.responseHeaders.add("x-upstream", "yes"); val b = text.toByteArray(); ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.write(b)
                }
            }
            ex.close()
        }
        start()
    }

    @Test fun `unknown paths go to the front end, Kest routes win, and the answer is passed through`() {
        val up = upstream()
        val m = Testing.createModule<ProxyApp>()
        val s = m.startHttp(NettyHttpAdapter(0)) { useReverseProxy("http://127.0.0.1:${up.address.port}") }
        try {
            assertEquals("from kest", s.get("/hello").text, "a Kest route is answered by Kest")
            val page = s.get("/dashboard/settings?tab=billing&x=a%20b", mapOf("x-custom" to "yes"))
            assertEquals(200, page.status); assertEquals("yes", page.header("x-upstream"))
            assertTrue("GET /dashboard/settings?" in page.text && "tab=billing" in page.text && "x=a+b" in page.text, "path and query arrive: ${page.text}")
            assertTrue("custom=yes" in page.text && "fwdProto=http" in page.text && "fwdHost=127.0.0.1" in page.text, "headers: ${page.text}")
            val post = s.post("/form", "{\"a\":1}"); assertTrue("POST /form" in post.text && "body={\"a\":1}" in post.text, "a body is forwarded: ${post.text}")
            assertEquals(404, s.get("/gone").status, "the upstream's status is kept")
            val old = s.get("/old"); assertEquals(302, old.status); assertEquals("/new", old.header("location"), "redirects are passed on, not followed")
            assertEquals(404, s.get("/api/nothing").status); assertTrue("Cannot GET" in s.get("/api/nothing").text, "/api is never sent to the front end")
            val c = s.get("/cookies"); assertEquals(2, c.headers["set-cookie"]?.size, "each cookie stays a separate header: ${c.headers}")
        } finally { m.close(); up.stop(0) }
    }

    @Test fun `an unreachable front end is a 502`() {
        val m = Testing.createModule<ProxyApp>()
        val s = m.startHttp(NettyHttpAdapter(0)) { useReverseProxy("http://127.0.0.1:1") }
        try { val r = s.get("/anything"); assertEquals(502, r.status, r.text); assertContains(r.text, "Bad gateway") } finally { m.close() }
    }

    @Test fun `a static front end export is served from the root while API routes still work`() {
        val dir = java.nio.file.Files.createTempDirectory("next-out").toFile()
        java.io.File(dir, "index.html").writeText("<h1>home</h1>"); java.io.File(dir, "about").mkdirs(); java.io.File(dir, "about/index.html").writeText("<h1>about</h1>")
        java.io.File(dir, "_next/static").mkdirs(); java.io.File(dir, "_next/static/app.js").writeText("console.log(1)")
        val m = Testing.createModule<ProxyApp>()
        val s = m.startHttp(NettyHttpAdapter(0)) { serveStatic("/", dir.absolutePath, index = "index.html", maxAgeSeconds = 3600) }
        try {
            assertEquals("<h1>home</h1>", s.get("/").text); assertEquals("<h1>about</h1>", s.get("/about/").text)
            assertEquals("console.log(1)", s.get("/_next/static/app.js").text); assertEquals("from kest", s.get("/hello").text, "API routes still win")
            assertEquals(404, s.get("/nope").status)
            println("ABOUT_NO_SLASH=" + s.get("/about").status)
        } finally { m.close(); dir.deleteRecursively() }
    }
}
