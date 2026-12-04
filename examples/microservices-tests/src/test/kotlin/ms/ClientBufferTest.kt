package ms

import io.kest.http.Codec
import io.kest.microservices.ClientProxy
import io.kest.microservices.ClientTransport
import io.kest.microservices.MessagePropagator
import io.kest.microservices.RpcException
import java.io.IOException
import java.time.Duration
import kotlin.reflect.KType
import kotlin.test.*

// The client side without a broker: events kept while the broker is down, sent in order once it is back, and the headers the propagators add.

class ClientBufferTest {
    private class FakeTransport : ClientTransport {
        override val name = "fake"
        var up = true
        val published = mutableListOf<Pair<String, Map<String, String>>>()
        val requestHeaders = mutableListOf<Map<String, String>>()
        override fun connect() {}
        override fun request(pattern: String, id: String, dataJson: String, timeout: Duration, headers: Map<String, String>): String {
            requestHeaders += headers
            return """{"id":"$id","response":"ok","isDisposed":true}"""
        }
        override fun publish(pattern: String, dataJson: String, headers: Map<String, String>) {
            if (!up) throw IOException("broker is down")
            published += dataJson to headers
        }
        override fun close() {}
    }

    private object PlainCodec : Codec {
        override fun decode(bytes: ByteArray, type: KType): Any? = String(bytes)
        override fun encode(value: Any, type: KType?): ByteArray = "\"$value\"".toByteArray()
    }

    private object Marker : MessagePropagator {
        override fun inject(headers: MutableMap<String, String>) { headers["x-marker"] = "yes" }
        override fun <T> wrap(headers: Map<String, String>, block: () -> T): T = block()
    }

    @Test fun `an event emitted while the broker is down is sent by the next flush, in order`() {
        val transport = FakeTransport()
        val client = ClientProxy(transport, { PlainCodec }, Duration.ofSeconds(1), emptyList(), 10)
        transport.up = false
        client.emit("order.created", "a")
        client.emit("order.created", "b")
        assertTrue(transport.published.isEmpty(), "nothing is sent while the broker is down")

        transport.up = true
        assertEquals(2, client.flush(), "both kept events are sent")
        assertEquals(listOf("\"a\"", "\"b\""), transport.published.map { it.first }, "in the order they were emitted")
    }

    @Test fun `the next emit sends the kept events before its own`() {
        val transport = FakeTransport()
        val client = ClientProxy(transport, { PlainCodec }, Duration.ofSeconds(1), emptyList(), 10)
        transport.up = false
        client.emit("e", "first")
        transport.up = true
        client.emit("e", "second")
        assertEquals(listOf("\"first\"", "\"second\""), transport.published.map { it.first })
    }

    @Test fun `a full buffer refuses the event with a 503`() {
        val transport = FakeTransport()
        val client = ClientProxy(transport, { PlainCodec }, Duration.ofSeconds(1), emptyList(), 1)
        transport.up = false
        client.emit("e", "kept")
        val refused = assertFailsWith<RpcException> { client.emit("e", "too many") }
        assertEquals(503, refused.status)
    }

    @Test fun `without a buffer an event sent while the broker is down is an error, not silently lost`() {
        val transport = FakeTransport()
        val client = ClientProxy(transport, { PlainCodec })
        transport.up = false
        assertFailsWith<IOException> { client.emit("e", "x") }
    }

    @Test fun `propagators add their headers to events and to requests`() {
        val transport = FakeTransport()
        val client = ClientProxy(transport, { PlainCodec }, Duration.ofSeconds(1), listOf(Marker))
        client.emit("e", "x")
        assertEquals("yes", transport.published.single().second["x-marker"], "an event carries the propagated header")
        client.send<String>("q", "y")
        assertEquals("yes", transport.requestHeaders.single()["x-marker"], "a request carries it too")
    }
}
