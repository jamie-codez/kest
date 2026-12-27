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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Runs every example of the `@Sse` decorator, on the JDK and the Netty engine: the wire format of each kind of return
// value, the headers, what a plain @Get does differently, live streams, keep-alives, and cleanup after a disconnect.

class SseAnnotationTest {
    private val client = HttpClient.newBuilder().build()

    private fun engines(block: (name: String, adapter: HttpAdapter) -> Unit) {
        block("jdk", JdkHttpAdapter(0))
        block("netty", NettyHttpAdapter(0))
    }

    /** A running app on [adapter]; the block gets its base URL and the market feed. */
    private fun <R> withApp(adapter: HttpAdapter, block: (base: String, market: MarketFeed) -> R): R {
        val container = Kest.create<SseExamplesModule>()
        val server = container.http(adapter)
        try {
            return block("http://127.0.0.1:${server.port}", container.get(MarketFeed::class))
        } finally {
            server.stop(); container.close()
        }
    }

    /** A request that reads the whole response: fine for streams that complete. */
    private fun get(base: String, path: String, headers: Map<String, String> = emptyMap()): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI("$base$path")).header("accept", "text/event-stream")
        headers.forEach { (name, value) -> request.header(name, value) }
        return client.sendAsync(request.build(), HttpResponse.BodyHandlers.ofString()).get(10, TimeUnit.SECONDS)
    }

    /** A request whose body is read as it arrives: for streams that stay open. */
    private fun connect(base: String, path: String): HttpResponse<InputStream> {
        val request = HttpRequest.newBuilder(URI("$base$path")).header("accept", "text/event-stream").build()
        return client.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream()).get(10, TimeUnit.SECONDS)
    }

    private fun publish(base: String, symbol: String, price: Double) {
        val request = HttpRequest.newBuilder(URI("$base/sse/publish"))
            .header("content-type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("""{"symbol":"$symbol","price":$price}"""))
            .build()
        assertEquals(201, client.send(request, HttpResponse.BodyHandlers.ofString()).statusCode(), "POST answers 201 Created")
    }

    /** The next [count] blocks of a stream: each one an event or a comment, ended by a blank line. Fails after 10 seconds. */
    private fun nextBlocks(response: HttpResponse<InputStream>, count: Int): List<String> {
        val reader: BufferedReader = response.body().bufferedReader()
        return CompletableFuture.supplyAsync {
            val blocks = mutableListOf<String>()
            val current = StringBuilder()
            while (blocks.size < count) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) {
                    if (current.isNotEmpty()) { blocks += current.toString(); current.clear() }
                } else {
                    current.append(line).append('\n')
                }
            }
            blocks
        }.get(10, TimeUnit.SECONDS)
    }

    private fun awaitTrue(timeout: Duration = Duration.ofSeconds(5), condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + timeout.toNanos()
        while (System.nanoTime() < deadline) {
            if (condition()) return true
            Thread.sleep(20)
        }
        return condition()
    }

    @Test
    fun `a flow is sent as events, and the response ends when the flow completes`() = engines { name, adapter ->
        withApp(adapter) { base, _ ->
            val response = get(base, "/sse/ticks")
            assertEquals(200, response.statusCode(), name)
            assertEquals("text/event-stream; charset=utf-8", response.headers().firstValue("content-type").get(), name)
            assertEquals("no-cache", response.headers().firstValue("cache-control").get(), name)
            assertEquals(
                "event: tick\ndata: tick 1\n\nevent: tick\ndata: tick 2\n\nevent: tick\ndata: tick 3\n\n",
                response.body(), name,
            )
        }
    }

    @Test
    fun `each element of a typed flow is JSON in the data of its event`() = engines { name, adapter ->
        withApp(adapter) { base, _ ->
            assertEquals(
                "data: {\"symbol\":\"KEST\",\"price\":1.5}\n\ndata: {\"symbol\":\"JVM\",\"price\":2.25}\n\n",
                get(base, "/sse/prices").body(), name,
            )
        }
    }

    @Test
    fun `a string element is the data as it is`() = engines { name, adapter ->
        withApp(adapter) { base, _ ->
            assertEquals("data: hello\n\ndata: world\n\n", get(base, "/sse/greetings").body(), name)
        }
    }

    @Test
    fun `an event can carry a name, an id and a retry delay`() = engines { name, adapter ->
        withApp(adapter) { base, _ ->
            assertEquals(
                "id: 1\nevent: order\nretry: 5000\ndata: first\n\nid: 2\nevent: order\ndata: second\n\n",
                get(base, "/sse/named").body(), name,
            )
        }
    }

    @Test
    fun `a multi-line payload is one event with a data line for each line`() = engines { name, adapter ->
        withApp(adapter) { base, _ ->
            assertEquals("data: line one\ndata: line two\n\n", get(base, "/sse/multiline").body(), name)
        }
    }

    @Test
    fun `a handler that returns one value sends one event`() = engines { name, adapter ->
        withApp(adapter) { base, _ ->
            assertEquals("data: only one\n\n", get(base, "/sse/once").body(), name)
        }
    }

    @Test
    fun `a typed flow sends the JSON of each element as its own event`() = engines { name, adapter ->
        withApp(adapter) { base, _ ->
            assertEquals("data: {\"symbol\":\"KEST\",\"price\":3.0}\n\n", get(base, "/sse/quotes").body(), name)
        }
    }

    @Test
    fun `a reconnecting client resumes after its Last-Event-ID`() = engines { name, adapter ->
        withApp(adapter) { base, _ ->
            assertEquals(
                "id: 4\ndata: event 4\n\nid: 5\ndata: event 5\n\n",
                get(base, "/sse/resume", mapOf("last-event-id" to "3")).body(), name,
            )
            assertEquals(
                (1..5).joinToString("") { "id: $it\ndata: event $it\n\n" },
                get(base, "/sse/resume").body(), name,
            )
        }
    }

    @Test
    fun `a plain get on a flow is NDJSON, not server-sent events`() = engines { name, adapter ->
        withApp(adapter) { base, _ ->
            val response = get(base, "/sse/ndjson")
            assertEquals("application/x-ndjson", response.headers().firstValue("content-type").get(), name)
            assertEquals("{\"symbol\":\"KEST\",\"price\":1.5}\n", response.body(), name)
        }
    }

    @Test
    fun `a live stream receives only the events for its symbol, and is cancelled when the client goes`() = engines { name, adapter ->
        withApp(adapter) { base, market ->
            val response = connect(base, "/sse/symbols/KEST/events")
            assertTrue(awaitTrue { market.ticks.subscriptionCount.value > 0 }, "$name: the stream subscribed")

            publish(base, "JVM", 9.0)                    // another symbol: this stream must not receive it
            publish(base, "KEST", 2.0)
            assertEquals("id: 2.0\nevent: price\ndata: KEST 2.0\n", nextBlocks(response, 1).single(), name)

            response.body().close()                       // the client goes away
            // The stream notices at its next write. The first write after a disconnect can still reach the socket,
            // so publish until one fails and the flow is cancelled.
            var price = 3.0
            assertTrue(awaitTrue {
                publish(base, "KEST", price++)
                market.cancelled.get() == 1
            }, "$name: the cancelled stream was not cleaned up")
        }
    }

    @Test
    fun `a keep-alive event keeps an idle stream busy`() = engines { name, adapter ->
        withApp(adapter) { base, market ->
            market.pingEvery = 50
            val response = connect(base, "/sse/feed")
            assertEquals("event: ping\ndata: \n", nextBlocks(response, 1).single(), name)
            response.body().close()
        }
    }

    // The request scope closes when the body is written, not when the handler returns: the flow reads a request-scoped service as it runs.
    @Test
    fun `a request-scoped service is still open while the sse stream reads it`() = engines { name, adapter ->
        withApp(adapter) { base, _ ->
            assertEquals("data: open\n\n", get(base, "/sse-scoped/state").body(), name)
        }
    }

    // @NonBlocking runs ordinary routes on the I/O thread. An @Sse stream must not: it stays open, so it runs on a worker thread.
    @Test
    fun `an sse route under a NonBlocking controller does not run on the event loop`() {
        withApp(NettyHttpAdapter(0)) { base, _ ->
            val body = get(base, "/sse-blocking/thread").body()
            assertFalse(body.contains("EventLoop"), "the stream ran on the I/O thread: $body")
        }
    }
}
