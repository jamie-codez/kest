package store.sse

import io.kest.core.*
import io.kest.http.*
import io.kest.http.jdk.JdkHttpAdapter
import io.kest.http.netty.NettyHttpAdapter
import org.junit.jupiter.api.Test
import java.io.BufferedReader
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// The server side of the Server-Sent Events page, run on both engines: the wire format, catch-up after Last-Event-ID,
// keep-alives, and the cleanup when a client disconnects.

@Controller("/probe")
class SseThreadProbe {
    @Get("/thread") fun thread(): ResponseStream = SseStream { out -> out.send(if (Threads.isVirtual(Thread.currentThread())) "virtual" else "platform") }
}

@Module(controllers = [SseThreadProbe::class])
class ProbeModule

class SseDocsTest {
    private val client = HttpClient.newBuilder().build()

    private fun engines(block: (name: String, adapter: HttpAdapter) -> Unit) {
        block("jdk", JdkHttpAdapter(0))
        block("netty", NettyHttpAdapter(0))
    }

    /** A running app on [adapter]; the block gets its base URL and its hub. */
    private fun <R> withApp(adapter: HttpAdapter, block: (base: String, container: Container) -> R): R {
        val container = Kest.create<NotificationsModule>()
        val server = container.http(adapter)
        try {
            return block("http://127.0.0.1:${server.port}", container)
        } finally {
            server.stop(); container.close()
        }
    }

    private fun hub(container: Container) = container.get(NotificationHub::class)

    private fun connect(base: String, user: String, lastEventId: String? = null): HttpResponse<InputStream> {
        val request = HttpRequest.newBuilder(URI("$base/notifications/stream?user=$user")).header("accept", "text/event-stream")
        lastEventId?.let { request.header("last-event-id", it) }
        return client.sendAsync(request.build(), HttpResponse.BodyHandlers.ofInputStream()).get(10, TimeUnit.SECONDS)
    }

    private fun publish(base: String, user: String, text: String) {
        val request = HttpRequest.newBuilder(URI("$base/notifications/publish"))
            .header("content-type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("""{"user":"$user","text":"$text"}"""))
            .build()
        assertEquals(201, client.send(request, HttpResponse.BodyHandlers.ofString()).statusCode(), "POST answers 201 Created")
    }

    /** The next [count] blocks of the stream: each one an event or a comment, ended by a blank line. Fails after 10 seconds. */
    private fun nextBlocks(response: HttpResponse<InputStream>, count: Int): List<String> {
        val reader: BufferedReader = response.body().bufferedReader()
        return CompletableFuture.supplyAsync {
            val blocks = mutableListOf<String>()
            val current = StringBuilder()
            while (blocks.size < count) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) {
                    if (current.isNotEmpty()) { blocks += current.toString(); current.clear() }
                } else current.append(line).append('\n')
            }
            blocks
        }.get(10, TimeUnit.SECONDS)
    }

    private fun awaitTrue(timeout: Duration = Duration.ofSeconds(5), condition: () -> Boolean): Boolean {
        val end = System.nanoTime() + timeout.toNanos()
        while (System.nanoTime() < end) { if (condition()) return true; Thread.sleep(20) }
        return condition()
    }

    @Test fun `an event is sent as id, event and data lines, ended by a blank line`() = engines { name, adapter ->
        withApp(adapter) { base, container ->
            val stream = connect(base, "ann")
            assertTrue(awaitTrue { hub(container).openStreams() == 1 }, name)
            publish(base, "ann", "hello")
            assertEquals(listOf("id: 1\nevent: notification\ndata: hello\n"), nextBlocks(stream, 1), name)
        }
    }

    @Test fun `a reconnecting stream receives what it missed after Last-Event-ID`() = engines { name, adapter ->
        withApp(adapter) { base, _ ->
            publish(base, "ann", "one")      // nobody is connected yet
            publish(base, "ann", "two")
            publish(base, "bob", "not for ann")
            publish(base, "ann", "three")
            val stream = connect(base, "ann", lastEventId = "1")
            assertEquals(
                listOf("id: 2\nevent: notification\ndata: two\n", "id: 4\nevent: notification\ndata: three\n"),
                nextBlocks(stream, 2), name,
            )
        }
    }

    @Test fun `an idle stream gets keep-alive comments`() = engines { name, adapter ->
        withApp(adapter) { base, container ->
            hub(container).keepAlive = Duration.ofMillis(200)
            val stream = connect(base, "ann")
            assertEquals(listOf(": keep-alive\n", ": keep-alive\n"), nextBlocks(stream, 2), name)
        }
    }

    @Test fun `a client that disconnects is noticed at the next write and its stream is cleaned up`() = engines { name, adapter ->
        withApp(adapter) { base, container ->
            hub(container).keepAlive = Duration.ofMillis(200)
            val stream = connect(base, "ann")
            assertTrue(awaitTrue { hub(container).openStreams() == 1 }, name)
            stream.body().close()                                   // what EventSource.close() does: the connection goes away
            assertTrue(awaitTrue { hub(container).openStreams() == 0 }, "$name: the stream was not cleaned up after disconnect")
        }
    }

    @Test fun `publishing to one user reaches only that user's open streams`() = engines { name, adapter ->
        withApp(adapter) { base, container ->
            val ann = connect(base, "ann")
            val bob = connect(base, "bob")
            assertTrue(awaitTrue { hub(container).openStreams() == 2 }, name)
            publish(base, "bob", "for bob")
            assertEquals(listOf("id: 1\nevent: notification\ndata: for bob\n"), nextBlocks(bob, 1), name)
            ann.body().close(); bob.body().close()
        }
    }

    @Test fun `each stream runs on its own thread, a virtual one on Java 21 and later, so idle streams are cheap`() = engines { name, adapter ->
        val container = Kest.create<ProbeModule>()
        val server = container.http(adapter)
        try {
            val response = client.send(HttpRequest.newBuilder(URI("http://127.0.0.1:${server.port}/probe/thread")).build(), HttpResponse.BodyHandlers.ofString())
            assertEquals(if (Threads.virtualThreadsAvailable) "data: virtual\n\n" else "data: platform\n\n", response.body(), name)
        } finally { server.stop(); container.close() }
    }
}
