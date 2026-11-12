package plat

import io.kest.core.Json
import io.kest.cqrs.CqrsModule
import io.kest.http.netty.NettyHttpAdapter
import io.kest.queue.QueueModule
import io.kest.testing.*
import io.kest.websocket.WebSocketModule
import io.kest.websocket.useWebSockets
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.util.concurrent.CompletionStage
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.*

class SocketIoTest {
    /** A Socket.IO client written against the protocol spec (Engine.IO v4 over WebSocket), so the server can be tested with nothing installed. */
    private class Sio(port: Int, query: String = "") {
        val inbox = LinkedBlockingQueue<String>()
        private val ws: WebSocket = HttpClient.newHttpClient().newWebSocketBuilder().buildAsync(URI("ws://localhost:$port/socket.io/?EIO=4&transport=websocket$query"), object : WebSocket.Listener {
            private val buf = StringBuilder()
            override fun onText(w: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? { buf.append(data); if (last) { inbox.add(buf.toString()); buf.setLength(0) }; w.request(1); return null }
            override fun onOpen(w: WebSocket) { w.request(1) }
        }).get(5, TimeUnit.SECONDS)
        fun send(packet: String) { ws.sendText(packet, true).get(5, TimeUnit.SECONDS) }
        /** Next packet that is not an Engine.IO ping (which is answered here). */
        fun next(ms: Long = 5000): String {
            val end = System.currentTimeMillis() + ms
            while (true) {
                val p = inbox.poll(maxOf(1, end - System.currentTimeMillis()), TimeUnit.MILLISECONDS) ?: error("no packet within $ms ms")
                if (p == "2") { send("3"); continue }
                return p
            }
        }
        fun close() { runCatching { ws.sendClose(1000, "bye") } }
    }

    private fun server(): Pair<TestingModule, TestServer> {
        val m = Testing.createModule<PlatformModule> { import(WebSocketModule.forRoot(), QueueModule.forRoot(), CqrsModule.forRoot()) }
        return m to m.startHttp(NettyHttpAdapter(0)) { useWebSockets() }
    }

    @Test fun `Socket-IO v4 over WebSocket - open packet, namespaces, events, acknowledgements, rooms and disconnects`() {
        val (m, s) = server()
        try {
            val ann = Sio(s.port, "&name=ann"); val bob = Sio(s.port, "&name=bob")
            // Engine.IO open packet
            val open = Json.parseObject(ann.next().also { assertTrue(it.startsWith("0{"), it) }.substring(1))
            assertNotNull(open["sid"]); assertEquals(25000L, (open["pingInterval"] as Number).toLong()); assertEquals(emptyList<Any>(), open["upgrades"])
            bob.next()

            // connecting to the /chat namespace (the @WebSocketGateway("/chat"))
            ann.send("40/chat,"); bob.send("40/chat,")
            val connect = ann.next(); assertTrue(connect.startsWith("40/chat,{\"sid\":\""), connect); bob.next()

            // an event with an acknowledgement id: the handler's return value comes back as an ACK packet
            ann.send("42/chat,7[\"echo\",\"hi there\"]")
            assertEquals("43/chat,7[\"HI THERE\"]", ann.next(), "ack with the same id")

            // rooms and broadcast through WsServer, in the Socket.IO event format
            ann.send("42/chat,[\"join\",\"room1\"]"); bob.send("42/chat,[\"join\",\"room1\"]")
            val joinedA = ann.next(); assertTrue(joinedA.startsWith("42/chat,[\"joined\","), joinedA)
            bob.next()                                                      // bob's own join (and ann's earlier one) are events too; drain what arrived
            Thread.sleep(200); ann.inbox.clear(); bob.inbox.clear()
            ann.send("42/chat,[\"say\",{\"room\":\"room1\",\"text\":\"yo\"}]")
            val said = bob.next(); assertTrue(said.startsWith("42/chat,[\"message\",") && "\"text\":\"yo\"" in said && "\"from\":\"ann\"" in said, said)
            Thread.sleep(300); assertTrue(ann.inbox.none { it.startsWith("42") }, "the sender is excluded: ${ann.inbox}")

            // an unknown namespace, an unknown event, a gateway that refuses
            ann.send("40/nope,"); assertEquals("44/nope,{\"message\":\"Invalid namespace\"}", ann.next())
            ann.send("42/chat,9[\"no.such.event\"]"); assertTrue(ann.next().startsWith("43/chat,9[{\"error\""), "an unknown event is answered, not ignored")
            val noName = Sio(s.port); noName.next(); noName.send("40/chat,"); assertEquals("41/chat,", noName.next(), "the gateway closed the client: a DISCONNECT packet")

            // a client disconnect
            bob.send("41/chat,"); Thread.sleep(200)
            ann.close(); bob.close(); noName.close()
        } finally { m.close() }
    }

    @Test fun `the Engine-IO ping is sent by the server and a client ping is answered`() {
        val (m, s) = server()
        try {
            val c = Sio(s.port); c.next()
            c.send("2probe"); assertEquals("3probe", c.next(), "a ping gets the pong with the same payload")
            c.close()
        } finally { m.close() }
    }

    /** The real client from npm. Not downloaded by the tests: run `npm install socket.io-client@4` in `examples/platform-tests/build/sio-client` to enable it. */
    @Test fun `the official Socket-IO client talks to the same gateways`() {
        val dir = File("build/sio-client")
        assumeTrue(File(dir, "node_modules/socket.io-client").isDirectory, "socket.io-client is not installed in $dir (npm install socket.io-client@4 there to run this)")
        File("src/test/resources/sio/client.js").copyTo(File(dir, "client.js"), overwrite = true)
        val (m, s) = server()
        try {
            val p = ProcessBuilder("node", "client.js", s.port.toString()).directory(dir).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText(); assertTrue(p.waitFor(60, TimeUnit.SECONDS), "the client did not finish")
            val r = Json.parseObject(out.lines().last { it.startsWith("{") })
            assertNull(r["error"], out)
            assertEquals(true, r["connected"]); assertEquals(true, r["sidDiffer"]); assertEquals("HI THERE", r["echo"])
            @Suppress("UNCHECKED_CAST") val events = r["events"] as List<Map<String, Any?>>
            assertEquals("ann", ((events.single { it["who"] == "bob" }["m"]) as Map<*, *>)["from"]); assertTrue(events.none { it["who"] == "ann" })
            assertEquals("Invalid namespace", r["badNamespace"]); assertEquals("io server disconnect", r["refused"])
        } finally { m.close() }
    }
}
