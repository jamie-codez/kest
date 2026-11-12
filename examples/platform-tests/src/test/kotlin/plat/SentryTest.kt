package plat

import com.sun.net.httpserver.HttpServer
import io.kest.core.*
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.sentry.*
import io.kest.testing.*
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.*

@Controller("/err")
class ErrController {
    @Get("/boom") fun boom(): String = throw IllegalStateException("kaput in boom")
    @Get("/forbidden") fun forbidden(): String = throw ForbiddenException("no")
    @Get("/ok") fun ok() = "fine"
}
@Module(imports = [JacksonJsonModule::class], controllers = [ErrController::class]) class ErrApp

class SentryTest {
    private class Received(val path: String, val auth: String?, val body: String)

    private fun fakeSentry(inbox: LinkedBlockingQueue<Received>): HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex -> inbox += Received(ex.requestURI.path, ex.requestHeaders.getFirst("x-sentry-auth"), String(ex.requestBody.readAllBytes())); ex.sendResponseHeaders(200, -1); ex.close() }
        start()
    }

    @Test fun `an unhandled error is sent to Sentry with its stack and request, credentials removed, and client errors are not`() {
        val inbox = LinkedBlockingQueue<Received>(); val sentry = fakeSentry(inbox)
        val m = Testing.createModule<ErrApp> { import(SentryModule.forRoot { dsn = "http://abc123@127.0.0.1:${sentry.address.port}/42"; environment = "staging"; release = "1.2.3"; tags = mapOf("team" to "payments")
            beforeSend = { ev -> (ev["request"] as? Map<*, *>)?.let { ev["scrubbed"] = true }; ev } }) }
        val s = m.startHttp(NettyHttpAdapter(0))
        try {
            assertEquals(403, s.get("/err/forbidden", mapOf("Authorization" to "Bearer secret-token")).status)
            assertEquals(200, s.get("/err/ok").status)
            val r = s.get("/err/boom?x=1", mapOf("Authorization" to "Bearer secret-token", "X-Custom" to "yes", "Cookie" to "sid=abc"))
            assertEquals(500, r.status); assertFalse("kaput" in r.text, "the client never sees the message")

            val got = inbox.poll(5, TimeUnit.SECONDS) ?: fail("nothing reached Sentry")
            assertEquals("/api/42/envelope/", got.path); assertTrue(got.auth!!.contains("sentry_key=abc123") && got.auth.contains("sentry_version=7"), got.auth)
            val lines = got.body.trim().split("\n"); assertEquals(3, lines.size, "an envelope: header, item header, event")
            assertEquals("event", Json.parseObject(lines[1])["type"])
            val ev = Json.parseObject(lines[2])
            assertEquals("staging", ev["environment"]); assertEquals("1.2.3", ev["release"]); assertEquals(true, ev["scrubbed"], "beforeSend ran"); assertEquals(mapOf("team" to "payments"), ev["tags"])
            @Suppress("UNCHECKED_CAST") val exc = ((ev["exception"] as Map<String, Any?>)["values"] as List<Map<String, Any?>>).single()
            assertEquals("java.lang.IllegalStateException", exc["type"]); assertEquals("kaput in boom", exc["value"])
            @Suppress("UNCHECKED_CAST") val frames = (exc["stacktrace"] as Map<String, Any?>)["frames"] as List<Map<String, Any?>>
            assertEquals("boom", frames.last()["function"], "the oldest call first, so the throwing frame is last"); assertTrue(frames.last()["in_app"] == true)
            @Suppress("UNCHECKED_CAST") val req = ev["request"] as Map<String, Any?>
            assertEquals("GET", req["method"]); assertTrue("/err/boom" in req["url"].toString())
            @Suppress("UNCHECKED_CAST") val headers = (req["headers"] as Map<String, String>).mapKeys { it.key.lowercase() }
            assertEquals("yes", headers["x-custom"]); assertFalse("authorization" in headers || "cookie" in headers, "credentials are never sent: $headers")

            assertNull(inbox.poll(700, TimeUnit.MILLISECONDS), "the 403 and the 200 were not reported")
        } finally { m.close(); sentry.stop(0) }
    }

    @Test fun `an unreachable Sentry never slows or changes a response, sampling can silence it, and capture reports by hand`() {
        val m = Testing.createModule<ErrApp> { import(SentryModule.forRoot { dsn = "http://k@127.0.0.1:1/9" }) }       // nothing listens there
        val s = m.startHttp(NettyHttpAdapter(0))
        try {
            val t0 = System.nanoTime(); repeat(5) { assertEquals(500, s.get("/err/boom").status) }
            assertTrue((System.nanoTime() - t0) / 1_000_000 < 3000, "five failing requests were answered at once")
            val sentry = m.get<SentryReporter>(); val end = System.currentTimeMillis() + 5000; while (sentry.failed.get() < 1 && System.currentTimeMillis() < end) Thread.sleep(50)
            assertTrue(sentry.failed.get() >= 1, "the failure was counted, not thrown")
        } finally { m.close() }

        val inbox = LinkedBlockingQueue<Received>(); val fake = fakeSentry(inbox)
        val quiet = Testing.createModule<ErrApp> { import(SentryModule.forRoot { dsn = "http://k@127.0.0.1:${fake.address.port}/9"; sampleRate = 0.0 }) }
        val sq = quiet.startHttp(NettyHttpAdapter(0))
        try { sq.get("/err/boom"); assertNull(inbox.poll(700, TimeUnit.MILLISECONDS), "sampleRate 0 sends nothing") } finally { quiet.close() }

        val loud = Testing.createModule<ErrApp> { import(SentryModule.forRoot { dsn = "http://k@127.0.0.1:${fake.address.port}/9" }) }
        try {
            loud.get<SentryReporter>().capture(RuntimeException("by hand"), mapOf("order" to "o-1"))
            val got = inbox.poll(5, TimeUnit.SECONDS) ?: fail("capture did not send"); assertTrue("by hand" in got.body && "o-1" in got.body)
        } finally { loud.close(); fake.stop(0) }
        assertFailsWith<KestException> { SentryReporter(SentryOptions().apply { dsn = "http://nokey/9" }) }
        SentryReporter(SentryOptions()).report(RuntimeException("x"), null)          // no DSN: silently does nothing
    }
}
