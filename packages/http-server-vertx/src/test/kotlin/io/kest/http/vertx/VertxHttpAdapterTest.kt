package io.kest.http.vertx

import io.kest.core.Controller
import io.kest.core.Module
import io.kest.http.Body
import io.kest.http.Get
import io.kest.http.Header
import io.kest.http.Post
import io.kest.http.QueryParam
import io.kest.http.RawResponse
import io.kest.http.Response
import io.kest.http.ResponseStream
import io.kest.http.ServerSentEvent
import io.kest.http.SseStream
import io.kest.http.StreamSink
import io.kest.http.http
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.Testing
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

data class EchoDto(val text: String)

@Controller("/ping") class PingController {
    @Get fun ping(): String = "pong"
    @Get("/params") fun params(@QueryParam name: String, @Header("x-team") team: String): String = "$name/$team"
    @Post("/echo") fun echo(@Body body: EchoDto): EchoDto = body
    @Get("/stream") fun stream(@Response res: RawResponse) {
        res.type("text/plain").stream(object : ResponseStream {
            override val contentType = "text/plain"
            override fun writeTo(sink: StreamSink) { sink.write("one ".toByteArray()); sink.write("two".toByteArray()) }
        })
    }
}

@Module(imports = [JacksonJsonModule::class], controllers = [PingController::class]) class PingModule

/** Tells the test that a request has reached [VertxSlowController], which then takes 400 ms to answer. */
private object VertxSlow { val started = CountDownLatch(1) }

@Controller("/slow") class VertxSlowController {
    @Get fun slow(): String { VertxSlow.started.countDown(); Thread.sleep(400); return "finished" }
}

/** A stream that waits between events until the test releases it. The wait is interruptible, as a queue wait is: stop's cancel ends it. */
private object VertxFeed { val release = CountDownLatch(1); val ended = CountDownLatch(1) }

@Controller("/feed") class VertxFeedController {
    @Get fun feed(): ResponseStream = SseStream { out ->
        out.send(ServerSentEvent("first"))
        try { VertxFeed.release.await() } finally { VertxFeed.ended.countDown() }
    }
}

@Module(imports = [JacksonJsonModule::class], controllers = [VertxSlowController::class, VertxFeedController::class]) class VertxStreamModule

class VertxHttpAdapterTest {
    @Test fun `a route answers over Vert x`() {
        Testing.createModule<PingModule>().use { m ->
            m.startHttp(VertxHttpAdapter(0)).get("/ping").expectStatus(200).expectBodyContains("pong")
        }
    }

    @Test fun `an unknown path is a 404`() {
        Testing.createModule<PingModule>().use { m ->
            m.startHttp(VertxHttpAdapter(0)).get("/nope").expectStatus(404)
        }
    }

    @Test fun `the body, the query string and the headers arrive decoded`() {
        Testing.createModule<PingModule>().use { m ->
            val s = m.startHttp(VertxHttpAdapter(0))
            s.post("/ping/echo", """{"text":"hello"}""").expectStatus(201).expectBodyContains("\"text\":\"hello\"")
            s.get("/ping/params?name=a%20b", mapOf("x-team" to "core")).expectStatus(200).expectBodyContains("a b/core")
        }
    }

    @Test fun `a streamed response is sent in full`() {
        Testing.createModule<PingModule>().use { m ->
            m.startHttp(VertxHttpAdapter(0)).get("/ping/stream").expectStatus(200).expectBodyContains("one two")
        }
    }

    /** Stop lets the request in flight finish: the handler ends about 400 ms after stop() is called, and the client still gets its 200. */
    @Test fun `stop lets an ordinary request in flight receive its full response`() {
        Testing.createModule<VertxStreamModule>().use { m ->
            val server = m.container.http(VertxHttpAdapter(0))
            val request = CompletableFuture.supplyAsync {
                HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()
                    .send(HttpRequest.newBuilder(URI("http://127.0.0.1:${server.port}/slow")).build(), HttpResponse.BodyHandlers.ofString())
            }
            assertTrue(VertxSlow.started.await(5, TimeUnit.SECONDS), "the request should reach the handler")
            server.stop()
            val response = request.get(10, TimeUnit.SECONDS)
            assertEquals(200, response.statusCode())
            assertEquals("finished", response.body())
        }
    }

    /**
     * A stream waiting between events cannot hold stop past the drain timeout plus the cancel budget. Stop ends it, and it ends as a truncated
     * body, not a complete one.
     */
    @Test fun `an idle event stream does not hold stop past the budget`() {
        Testing.createModule<VertxStreamModule>().use { m ->
            val server = m.container.http(VertxHttpAdapter(0).apply { shutdownTimeoutMillis = 300 })
            try {
                Socket("127.0.0.1", server.port).use { socket ->
                    socket.soTimeout = 10_000
                    socket.getOutputStream().apply { write("GET /feed HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray()); flush() }
                    val input = socket.getInputStream()
                    val seen = StringBuilder()
                    while (!seen.contains("data: first")) {
                        val b = input.read()
                        assertTrue(b >= 0, "the stream ended before its first event: $seen")
                        seen.append(b.toChar())
                    }
                    val stopping = thread(isDaemon = true, name = "test-stop") { server.stop() }
                    stopping.join(10_000)
                    assertFalse(stopping.isAlive, "stop must return although the stream never ends")
                    assertTrue(VertxFeed.ended.await(2, TimeUnit.SECONDS), "stop must end the stream")
                    val rest = String(input.readAllBytes(), Charsets.UTF_8)
                    assertFalse(rest.endsWith("0\r\n\r\n"), "a stream cut short by stop has no closing chunk, so the client sees a truncated body\n$rest")
                }
            } finally {
                VertxFeed.release.countDown()
            }
        }
    }

    /**
     * Compiled callers bind to these JVM signatures: the constructors that `@JvmOverloads` generates, and the default-arguments constructor Kotlin
     * calls when it omits arguments. A release must not change them, or a caller built against the older one fails with NoSuchMethodError.
     */
    @Test fun `the constructors keep the signatures that compiled callers were built against`() {
        val marker = "kotlin.jvm.internal.DefaultConstructorMarker"
        val signatures = VertxHttpAdapter::class.java.declaredConstructors.map { c -> c.parameterTypes.map { it.name } }.toSet()
        listOf(
            emptyList(),
            listOf("int"),
            listOf("int", "java.lang.String"),
            listOf("int", "java.lang.String", "io.vertx.core.Vertx"),
            listOf("int", "java.lang.String", "io.vertx.core.Vertx", "int", marker),
        ).forEach { expected ->
            assertTrue(expected in signatures, "constructor $expected is missing; the signatures are ${signatures.map { it.joinToString() }}")
        }
    }

    @Test fun `the engine can share a Vert x instance it was given`() {
        val vertx = io.vertx.core.Vertx.vertx()
        try {
            Testing.createModule<PingModule>().use { m ->
                m.startHttp(VertxHttpAdapter(0, vertx = vertx)).get("/ping").expectStatus(200)
            }
            // stopping the engine leaves the shared instance running: it still runs a task
            assertEquals(42, vertx.executeBlocking(java.util.concurrent.Callable { 42 }).toCompletionStage().toCompletableFuture().get())
        } finally { vertx.close() }
    }
}
