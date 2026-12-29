package io.kest.http.netty

import io.kest.core.Module
import io.kest.core.Controller
import io.kest.core.Injectable
import io.kest.core.OnApplicationShutdown
import io.kest.http.Get
import io.kest.http.Post
import io.kest.http.ResponseStream
import io.kest.http.ServerSentEvent
import io.kest.http.SseStream
import io.kest.http.http
import io.kest.testing.Testing
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@Controller("/ping") class NettyPingController {
    @Get fun ping(): String = "pong"
}

@Module(controllers = [NettyPingController::class]) class NettyPingModule

/** Tells the test that a request has reached [NettySlowController], which then takes 300 ms to answer. */
private object NettySlow { val started = CountDownLatch(1) }

@Controller("/slow") class NettySlowController {
    @Get fun slow(): String { NettySlow.started.countDown(); Thread.sleep(300); return "finished" }
}

@Module(controllers = [NettySlowController::class]) class NettySlowModule

/** A body far larger than the socket buffers, so its write is still pending when the handler has returned. */
private const val BIG_BODY_BYTES = 32 * 1024 * 1024
private object NettyBig { val finished = CountDownLatch(1) }

@Controller("/big") class NettyBigController {
    @Get fun big(): String { val body = "x".repeat(BIG_BODY_BYTES); NettyBig.finished.countDown(); return body }
}

@Module(controllers = [NettyBigController::class]) class NettyBigModule

/** Keeps a stream open between events: the handler waits, and ignores interrupts, until the test releases it. */
private object NettyFeed { var release = CountDownLatch(1) }

@Controller("/feed") class NettyFeedController {
    @Get fun feed(): ResponseStream = SseStream { out ->
        out.send(ServerSentEvent("first"))
        var waiting = true
        while (waiting) {
            try { NettyFeed.release.await(); waiting = false } catch (e: InterruptedException) { /* stop cancels it; the wait goes on */ }
        }
    }
}

/**
 * Ends when the test releases it, and lets an interrupt through, as a stream waiting on a queue does (the tutorial's `queue.poll`):
 * stop's cancel reaches the stream, and the stream's exception ends it.
 */
private object NettyTail { var release = CountDownLatch(1) }

@Controller("/tail") class NettyTailController {
    @Get fun tail(): ResponseStream = SseStream { out -> out.send(ServerSentEvent("first")); NettyTail.release.await() }
}

@Injectable class NettyFeedProbe : OnApplicationShutdown {
    val done = CountDownLatch(1)
    override fun onApplicationShutdown(signal: String?) { done.countDown() }
}

@Module(controllers = [NettyFeedController::class, NettyTailController::class], providers = [NettyFeedProbe::class]) class NettyFeedModule

/** Holds the request until the test releases it, so another request can be pipelined behind it on the same connection. */
private object NettyHold { var started = CountDownLatch(1); var release = CountDownLatch(1) }

@Controller("/hold") class NettyHoldController {
    @Get fun hold(): String { NettyHold.started.countDown(); NettyHold.release.await(10, TimeUnit.SECONDS); return "held" }
}

@Module(controllers = [NettyHoldController::class]) class NettyHoldModule

/** Counts the POSTs that reach the handler. A request pipelined behind a response that closes the connection must never reach it. */
private object NettyEffects { val posted = java.util.concurrent.atomic.AtomicInteger() }

@Controller("/effects") class NettyEffectController {
    @Post fun record(): String { NettyEffects.posted.incrementAndGet(); return "posted" }
}

@Module(controllers = [NettyPingController::class, NettyEffectController::class]) class NettyEffectModule

class NettyHttpAdapterTest {
    @Test fun `a route answers over Netty`() {
        Testing.createModule<NettyPingModule>().use { m ->
            m.startHttp(NettyHttpAdapter(0)).get("/ping").expectStatus(200).expectBodyContains("pong")
        }
    }

    /** Stopping lets the request in flight finish: the handler ends about 300 ms after stop() is called, and the client still gets its 200. */
    @Test fun `stop lets a request in flight receive its full response`() {
        Testing.createModule<NettySlowModule>().use { m ->
            val server = m.container.http(NettyHttpAdapter(0))
            val request = CompletableFuture.supplyAsync {
                HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI("http://127.0.0.1:${server.port}/slow")).build(), HttpResponse.BodyHandlers.ofString())
            }
            assertTrue(NettySlow.started.await(5, TimeUnit.SECONDS), "the request should reach the handler")
            server.stop()
            val response = request.get(10, TimeUnit.SECONDS)
            assertEquals(200, response.statusCode())
            assertEquals("finished", response.body())
        }
    }

    /** `ab -k` and other HTTP/1.0 clients keep a connection only if the response says so: "Connection: keep-alive". */
    @Test fun `an HTTP-1-0 keep-alive request gets keep-alive back and the connection stays open`() {
        Testing.createModule<NettyPingModule>().use { m ->
            val server = m.startHttp(NettyHttpAdapter(0))
            Socket("127.0.0.1", server.port).use { socket ->
                socket.soTimeout = 3_000
                val out = socket.getOutputStream()
                val input = socket.getInputStream()
                repeat(2) {   // the same connection serves a second request
                    out.write("GET /ping HTTP/1.0\r\nHost: localhost\r\nConnection: Keep-Alive\r\n\r\n".toByteArray())
                    out.flush()
                    val head = readHead(input)
                    assertTrue(head.contains("200"), head)
                    assertTrue(head.lowercase().contains("connection: keep-alive"), head)
                    readBody(input, head)
                }
            }
        }
    }

    /** The client reads slowly: stop must not release the request when the handler returns, but when the last byte is written. */
    @Test fun `stop waits for a response the client is still reading when the handler has returned`() {
        Testing.createModule<NettyBigModule>().use { m ->
            val server = m.container.http(NettyHttpAdapter(0))
            Socket("127.0.0.1", server.port).use { socket ->
                socket.soTimeout = 30_000
                socket.getOutputStream().apply { write("GET /big HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray()); flush() }
                assertTrue(NettyBig.finished.await(10, TimeUnit.SECONDS), "the handler should return")
                val input = socket.getInputStream()
                Thread.sleep(300)                                  // the client reads nothing yet: the body is still being written
                val stopping = thread(isDaemon = true, name = "test-stop") { server.stop() }
                Thread.sleep(700)
                assertTrue(stopping.isAlive, "stop must wait until the body is written")
                val head = readHead(input)
                assertTrue(head.startsWith("HTTP/1.1 200"), head)
                val length = Regex("(?i)content-length: *(\\d+)").find(head)!!.groupValues[1].toInt()
                assertEquals(BIG_BODY_BYTES, length)
                assertEquals(BIG_BODY_BYTES, input.readNBytes(length).size, "the client receives the full body")
                stopping.join(10_000)
                assertFalse(stopping.isAlive, "stop returns once the response is written")
            }
        }
    }

    /**
     * A request pipelined behind one in flight, arriving while stopping, is refused only AFTER the earlier response: the client reads A's 200,
     * then B's 503, never B's 503 in A's place.
     */
    @Test fun `a request pipelined behind one in flight is refused after that response, not ahead of it`() {
        NettyHold.started = CountDownLatch(1); NettyHold.release = CountDownLatch(1)
        Testing.createModule<NettyHoldModule>().use { m ->
            val server = m.container.http(NettyHttpAdapter(0))
            Socket("127.0.0.1", server.port).use { socket ->
                socket.soTimeout = 10_000
                val out = socket.getOutputStream()
                val get = "GET /hold HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray()
                out.write(get); out.flush()
                assertTrue(NettyHold.started.await(5, TimeUnit.SECONDS), "request A should reach the handler")
                val stopping = thread(isDaemon = true, name = "test-stop") { server.stop() }
                Thread.sleep(300)                                  // the drain has started; A is still running
                out.write(get); out.flush()                        // request B, on the same connection
                NettyHold.release.countDown()
                val input = socket.getInputStream()
                val first = readHead(input)
                assertTrue(first.startsWith("HTTP/1.1 200"), "A's response must come first: $first")
                assertEquals("held", String(readBody(input, first)))
                val second = readHead(input)
                assertTrue(second.startsWith("HTTP/1.1 503"), "B is refused after A: $second")
                stopping.join(10_000)
                assertFalse(stopping.isAlive)
            }
        }
    }

    /**
     * A stream waiting between events cannot hold stop past the drain deadline plus the cancel budget, even when it ignores the cancel.
     * Close still runs the hooks after the HTTP stop.
     */
    @Test fun `a stream waiting between events does not hold stop past its budget, and close still runs the later hooks`() {
        NettyFeed.release = CountDownLatch(1)
        val module = Testing.createModule<NettyFeedModule>()
        val probe = module.get<NettyFeedProbe>()
        val server = module.container.http(NettyHttpAdapter(0, shutdownTimeoutMillis = 300))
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
            NettyFeed.release.countDown()
        }
    }

    /** Reads from [input] until [done] is true of what has been read, and returns it. */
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
        NettyTail.release = CountDownLatch(1)
        val module = Testing.createModule<NettyFeedModule>()
        // The connections stay open for a second after the cut: a terminator sent in that window would reach the client.
        val server = module.container.http(NettyHttpAdapter(0, shutdownTimeoutMillis = 300, shutdownQuietMillis = 1_000))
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
            NettyTail.release.countDown()
        }
    }

    /** The control for the test above: a stream that ends normally does end with its closing chunk. */
    @Test fun `a stream that completes ends with its closing chunk`() {
        NettyTail.release = CountDownLatch(1)
        Testing.createModule<NettyFeedModule>().use { m ->
            val server = m.container.http(NettyHttpAdapter(0))
            Socket("127.0.0.1", server.port).use { socket ->
                socket.soTimeout = 10_000
                socket.getOutputStream().apply { write("GET /tail HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray()); flush() }
                val input = socket.getInputStream()
                readUntil(input) { it.contains("data: first") }
                NettyTail.release.countDown()                     // the handler returns: the response completes
                val tail = readUntil(input) { it.endsWith("0\r\n\r\n") }
                assertTrue(tail.endsWith("0\r\n\r\n"), "a completed stream ends with its closing chunk: $tail")
            }
        }
    }

    /**
     * A protocol reply queued behind an in-flight response is counted by stop too: GET, then a pipelined unknown method, with stop called while
     * the GET runs. The client gets the GET's 200 and then the 501.
     */
    @Test fun `a pipelined unsupported method is answered 501 after the in-flight response, even when stop is called`() {
        NettyHold.started = CountDownLatch(1); NettyHold.release = CountDownLatch(1)
        Testing.createModule<NettyHoldModule>().use { m ->
            val server = m.container.http(NettyHttpAdapter(0))
            Socket("127.0.0.1", server.port).use { socket ->
                socket.soTimeout = 10_000
                val out = socket.getOutputStream()
                out.write("GET /hold HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray()); out.flush()
                assertTrue(NettyHold.started.await(5, TimeUnit.SECONDS), "the GET should reach the handler")
                val stopping = thread(isDaemon = true, name = "test-stop") { server.stop() }
                Thread.sleep(300)                                  // stop has started; the GET is still running
                out.write("BREW / HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray()); out.flush()
                NettyHold.release.countDown()
                val input = socket.getInputStream()
                val first = readHead(input)
                assertTrue(first.startsWith("HTTP/1.1 200"), "the GET's response comes first: $first")
                assertEquals("held", String(readBody(input, first)))
                val second = readHead(input)
                assertTrue(second.startsWith("HTTP/1.1 501"), "the pipelined unknown method is answered 501: $second")
                stopping.join(10_000)
                assertFalse(stopping.isAlive)
            }
        }
    }

    /**
     * A malformed URL (a bad percent escape) is answered 400 through the counted reply. Before, the request was counted and never released, so
     * stop waited the whole drain deadline. With a 4 s deadline here, stop must return well inside it.
     */
    @Test fun `a malformed URL is answered 400 and does not hold stop until the drain deadline`() {
        Testing.createModule<NettyPingModule>().use { m ->
            val server = m.container.http(NettyHttpAdapter(0, shutdownTimeoutMillis = 4_000))
            Socket("127.0.0.1", server.port).use { socket ->
                socket.soTimeout = 5_000
                socket.getOutputStream().apply { write("GET /ping?name=%zz HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray()); flush() }
                val answer = readUntil(socket.getInputStream()) { false }   // the 400 closes the connection, so this reads to its end
                assertTrue(answer.startsWith("HTTP/1.1 400"), answer)
            }                                                              // the client disconnects here
            val started = System.nanoTime()
            server.stop()
            val elapsedMillis = (System.nanoTime() - started) / 1_000_000
            assertTrue(elapsedMillis < 2_000, "stop should not wait for the drain deadline, took $elapsedMillis ms")
        }
    }

    /**
     * A malformed URL is answered 400 and closes the connection. A POST pipelined behind it has side effects, and must not run: its response could
     * never reach the client, and stop would otherwise commit the write for nothing.
     */
    @Test fun `a request pipelined behind a malformed URL never runs, and gets no response`() {
        NettyEffects.posted.set(0)
        Testing.createModule<NettyEffectModule>().use { m ->
            val server = m.container.http(NettyHttpAdapter(0))
            Socket("127.0.0.1", server.port).use { socket ->
                socket.soTimeout = 5_000
                socket.getOutputStream().apply {
                    write(("GET /ping?name=%zz HTTP/1.1\r\nHost: localhost\r\n\r\n" + "POST /effects HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n\r\n").toByteArray())
                    flush()
                }
                val answer = readUntil(socket.getInputStream()) { false }
                assertTrue(answer.startsWith("HTTP/1.1 400"), answer)
                assertEquals(1, Regex("HTTP/1\\.1 ").findAll(answer).count(), "only the 400 is answered\n$answer")
            }
            server.stop()                                                  // waits for every counted request, the POST's included
            assertEquals(0, NettyEffects.posted.get(), "the POST behind the closing response must never run")
        }
    }

    /** The same rule for any response that closes the connection: a request that asks for `Connection: close` ends the queue behind it. */
    @Test fun `a request pipelined behind one that asks to close the connection never runs`() {
        NettyEffects.posted.set(0)
        Testing.createModule<NettyEffectModule>().use { m ->
            val server = m.container.http(NettyHttpAdapter(0))
            Socket("127.0.0.1", server.port).use { socket ->
                socket.soTimeout = 5_000
                socket.getOutputStream().apply {
                    write(("GET /ping HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n" + "POST /effects HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n\r\n").toByteArray())
                    flush()
                }
                val answer = readUntil(socket.getInputStream()) { false }
                assertTrue(answer.startsWith("HTTP/1.1 200"), answer)
                assertEquals(1, Regex("HTTP/1\\.1 ").findAll(answer).count(), "only the first response is answered\n$answer")
            }
            server.stop()
            assertEquals(0, NettyEffects.posted.get(), "the POST behind a connection-closing response must never run")
        }
    }

    private fun readHead(input: java.io.InputStream): String {
        val sb = StringBuilder()
        while (!sb.endsWith("\r\n\r\n")) {
            val b = input.read(); if (b < 0) break; sb.append(b.toChar())
        }
        return sb.toString()
    }

    private fun readBody(input: java.io.InputStream, head: String): ByteArray {
        val length = Regex("(?i)content-length: *(\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
        return input.readNBytes(length)
    }
}
