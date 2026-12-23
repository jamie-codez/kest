package io.kest.http.jdk

import io.kest.core.Controller
import io.kest.core.Injectable
import io.kest.core.Module
import io.kest.core.OnApplicationShutdown
import io.kest.http.Get
import io.kest.http.ResponseStream
import io.kest.http.ServerSentEvent
import io.kest.http.SseStream
import io.kest.http.http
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

@Controller("/ping") class PingController {
    @Get fun ping(): String = "pong"
}

@Module(controllers = [PingController::class]) class PingModule

/** Tells the test that a request has reached [SlowController], which then takes 300 ms to answer. */
private object JdkSlow { val started = CountDownLatch(1) }

@Controller("/slow") class SlowController {
    @Get fun slow(): String { JdkSlow.started.countDown(); Thread.sleep(300); return "finished" }
}

@Module(controllers = [SlowController::class]) class SlowModule

/** Keeps a stream open between events: the handler waits, and ignores interrupts, until the test releases it. */
private object JdkFeed { var release = CountDownLatch(1) }

@Controller("/feed") class FeedController {
    @Get fun feed(): ResponseStream = SseStream { out ->
        out.send(ServerSentEvent("first"))
        var waiting = true
        while (waiting) {
            try { JdkFeed.release.await(); waiting = false } catch (e: InterruptedException) { /* stop cancels it; the wait goes on */ }
        }
    }
}

/** Ends when the test releases it, and lets an interrupt through, as a stream waiting on a queue does (the tutorial's `queue.poll`). */
private object JdkTail { var release = CountDownLatch(1) }

@Controller("/tail") class TailController {
    @Get fun tail(): ResponseStream = SseStream { out -> out.send(ServerSentEvent("first")); JdkTail.release.await() }
}

@Injectable class FeedProbe : OnApplicationShutdown {
    val done = CountDownLatch(1)
    override fun onApplicationShutdown(signal: String?) { done.countDown() }
}

@Module(controllers = [FeedController::class, TailController::class], providers = [FeedProbe::class]) class FeedModule

class JdkHttpAdapterTest {
    @Test fun `a route answers over the JDK HTTP server`() {
        Testing.createModule<PingModule>().use { m ->
            m.startHttp(JdkHttpAdapter(0)).get("/ping").expectStatus(200).expectBodyContains("pong")
        }
    }

    @Test fun `an unknown path is a 404`() {
        Testing.createModule<PingModule>().use { m ->
            m.startHttp(JdkHttpAdapter(0)).get("/nope").expectStatus(404)
        }
    }

    /** Stopping lets the request in flight finish: the handler ends about 300 ms after stop() is called, and the client still gets its 200. */
    @Test fun `stop lets a request in flight receive its full response`() {
        Testing.createModule<SlowModule>().use { m ->
            val server = m.container.http(JdkHttpAdapter(0))
            val request = CompletableFuture.supplyAsync {
                HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI("http://127.0.0.1:${server.port}/slow")).build(), HttpResponse.BodyHandlers.ofString())
            }
            assertTrue(JdkSlow.started.await(5, TimeUnit.SECONDS), "the request should reach the handler")
            server.stop()
            val response = request.get(10, TimeUnit.SECONDS)
            assertEquals(200, response.statusCode())
            assertEquals("finished", response.body())
        }
    }

    /**
     * A stream waiting between events cannot hold stop past the drain deadline plus the short cancel budget, even when it ignores the cancel.
     * Close still runs the hooks after the HTTP stop.
     */
    @Test fun `a stream waiting between events does not hold stop past its budget, and close still runs the later hooks`() {
        JdkFeed.release = CountDownLatch(1)
        val module = Testing.createModule<FeedModule>()
        val probe = module.get<FeedProbe>()
        val server = module.container.http(JdkHttpAdapter(0, shutdownTimeoutMillis = 300))
        try {
            Socket("127.0.0.1", server.port).use { socket ->
                socket.soTimeout = 10_000
                socket.getOutputStream().apply { write("GET /feed HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray()); flush() }
                val seen = StringBuilder()
                val input = socket.getInputStream()
                while (!seen.contains("data: first")) {
                    val b = input.read()
                    assertTrue(b >= 0, "the stream ended before its first event: $seen")
                    seen.append(b.toChar())
                }
                val closing = thread(isDaemon = true, name = "test-close") { module.container.close(null) }
                val started = System.nanoTime()
                closing.join(10_000)
                val elapsedMillis = (System.nanoTime() - started) / 1_000_000
                assertFalse(closing.isAlive, "close must return although the stream never ends")
                assertTrue(elapsedMillis < 2_000, "stop should take the drain deadline and the cancel budget, took $elapsedMillis ms")
                assertTrue(probe.done.await(0, TimeUnit.SECONDS), "the application shutdown hook must still run")
            }
        } finally {
            JdkFeed.release.countDown()
        }
    }

    private fun readUntil(input: java.io.InputStream, done: (String) -> Boolean): String {
        val seen = StringBuilder()
        while (!done(seen.toString())) {
            val b = input.read()
            if (b < 0) break
            seen.append(b.toChar())
        }
        return seen.toString()
    }

    /**
     * An aborted stream is told apart from a clean end by the closing chunk: a complete chunked body ends with "0\r\n\r\n", and a body cut
     * short by stop() has no such ending before the connection closes.
     */
    @Test fun `a stream cut short by stop is a truncated body to the client, not a complete one`() {
        JdkTail.release = CountDownLatch(1)
        val module = Testing.createModule<FeedModule>()
        val server = module.container.http(JdkHttpAdapter(0, shutdownTimeoutMillis = 300))
        try {
            Socket("127.0.0.1", server.port).use { socket ->
                socket.soTimeout = 10_000
                socket.getOutputStream().apply { write("GET /tail HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray()); flush() }
                val input = socket.getInputStream()
                val head = readUntil(input) { it.contains("data: first") }
                assertTrue(head.contains("data: first"), "the stream should start: $head")
                val closing = thread(isDaemon = true, name = "test-close") { module.container.close(null) }
                val rest = String(input.readBytes())              // to EOF: the server closes the connection once stop has cut the stream
                closing.join(10_000)
                val body = head + rest
                assertFalse(body.endsWith("0\r\n\r\n"), "an aborted stream must not end with its closing chunk:\n$body")
            }
        } finally {
            JdkTail.release.countDown()
        }
    }

    /** The control for the test above: a stream that ends normally does end with its closing chunk. */
    @Test fun `a stream that completes ends with its closing chunk`() {
        JdkTail.release = CountDownLatch(1)
        Testing.createModule<FeedModule>().use { m ->
            val server = m.container.http(JdkHttpAdapter(0))
            Socket("127.0.0.1", server.port).use { socket ->
                socket.soTimeout = 10_000
                socket.getOutputStream().apply { write("GET /tail HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray()); flush() }
                val input = socket.getInputStream()
                readUntil(input) { it.contains("data: first") }
                JdkTail.release.countDown()                       // the handler returns: the response completes
                val tail = readUntil(input) { it.endsWith("0\r\n\r\n") }
                assertTrue(tail.endsWith("0\r\n\r\n"), "a completed stream ends with its closing chunk: $tail")
            }
        }
    }
}
