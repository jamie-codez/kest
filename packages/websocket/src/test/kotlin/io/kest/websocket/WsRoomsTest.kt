package io.kest.websocket

import io.kest.http.Codec
import io.kest.http.HttpMethod
import io.kest.http.HttpRequest
import io.kest.http.WebSocketSession
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.reflect.KType
import kotlin.test.*

class WsRoomsTest {
    /** A connection that records every frame sent to it. */
    private class FakeSession(override val id: String) : WebSocketSession {
        val frames = CopyOnWriteArrayList<String>()
        override val handshake = HttpRequest(HttpMethod.GET, "/ws")
        override val isOpen = true
        override fun send(text: String) { frames += text }
        override fun close(code: Int, reason: String) {}
    }

    /** Encodes data as a JSON string; the rooms do not care what the data is. */
    private object PlainCodec : Codec {
        override fun decode(bytes: ByteArray, type: KType): Any? = String(bytes)
        override fun encode(value: Any, type: KType?): ByteArray = "\"$value\"".toByteArray()
    }

    private val server = WsServer { PlainCodec }

    private fun connect(id: String): Pair<FakeSession, WsClient> {
        val session = FakeSession(id)
        val client = WsClient(session, server)
        server.register(client)
        return session to client
    }

    @Test fun `an event sent to a room reaches its members and nobody else`() {
        val (aSession, a) = connect("a")
        val (bSession, b) = connect("b")
        val (cSession, _) = connect("c")
        a.join("lobby")
        b.join("lobby")

        server.to("lobby").emit("news", "hi")

        assertEquals(1, aSession.frames.size)
        assertEquals(1, bSession.frames.size)
        assertTrue(aSession.frames.single().contains("news"))
        assertTrue(cSession.frames.isEmpty(), "a client outside the room gets nothing")
    }

    @Test fun `the sender can be left out of a room broadcast`() {
        val (aSession, a) = connect("a")
        val (bSession, b) = connect("b")
        a.join("lobby")
        b.join("lobby")

        server.to("lobby").emit("typing", "x", except = a)

        assertTrue(aSession.frames.isEmpty())
        assertEquals(1, bSession.frames.size)
    }

    @Test fun `leaving a room and disconnecting both remove the client from it`() {
        val (_, a) = connect("a")
        val (_, b) = connect("b")
        a.join("lobby")
        b.join("lobby")
        assertEquals(2, server.to("lobby").size)

        b.leave("lobby")
        assertEquals(1, server.to("lobby").size)

        server.unregister(a)
        assertEquals(0, server.to("lobby").size)
    }
}
