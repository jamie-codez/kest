package tutorials.chat

import io.kest.core.Json
import io.kest.http.netty.NettyHttpAdapter
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.util.concurrent.BlockingQueue
import java.util.concurrent.CompletionStage
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Two people in the lobby: presence, a message relayed to the other person and not echoed back, and a refused connection. */
class ChatTest {
    private class Client(url: String) {
        val inbox: BlockingQueue<Map<String, Any?>> = LinkedBlockingQueue()
        val closed = LinkedBlockingQueue<Pair<Int, String>>()
        private val ws: WebSocket = HttpClient.newHttpClient().newWebSocketBuilder().buildAsync(URI(url), object : WebSocket.Listener {
            override fun onText(w: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
                @Suppress("UNCHECKED_CAST") inbox.add(Json.parseObject(data.toString()) as Map<String, Any?>)
                w.request(1)
                return null
            }
            override fun onClose(w: WebSocket, code: Int, reason: String): CompletionStage<*>? { closed.add(code to reason); return null }
        }).get(5, TimeUnit.SECONDS)

        fun send(event: String, data: Any?) { ws.sendText(Json.stringify(mapOf("event" to event, "data" to data)), true).get(5, TimeUnit.SECONDS) }
        fun next(): Map<String, Any?> = inbox.poll(5, TimeUnit.SECONDS) ?: error("no message arrived")
    }

    private fun awaitLobby(server: io.kest.websocket.WsServer, people: Int) {
        val until = System.currentTimeMillis() + 5_000
        while (server.to("lobby").size < people && System.currentTimeMillis() < until) Thread.sleep(10)
        assertEquals(people, server.to("lobby").size, "people in the lobby")
    }

    @Test fun `presence, relay to the others, and a refused connection`() {
        val app = chatApp()
        val server = app.serveChat(NettyHttpAdapter(0))
        val base = "ws://127.0.0.1:${server.port}/chat"
        try {
            val gateway = app.get(io.kest.websocket.WsServer::class)
            // the handshake returns before the server has run handleConnection, so wait until each person is in the lobby
            val ada = Client("$base?name=ada")
            awaitLobby(gateway, 1)
            val grace = Client("$base?name=grace")
            awaitLobby(gateway, 2)
            assertEquals("presence", ada.next()["event"], "ada is told that grace came in")

            ada.send("message", mapOf("room" to "lobby", "text" to "hello"))
            val got = grace.next()
            assertEquals("message", got["event"])
            assertEquals("hello", (got["data"] as Map<*, *>)["text"])
            assertEquals("ada", (got["data"] as Map<*, *>)["from"])
            assertTrue(ada.inbox.poll(300, TimeUnit.MILLISECONDS) == null, "the sender is not sent its own message back")

            ada.send("join", "game")
            ada.send("message", mapOf("room" to "game", "text" to "gg"))
            assertTrue(grace.inbox.poll(300, TimeUnit.MILLISECONDS) == null, "grace is not in the game room")

            val anonymous = Client("$base")
            val (code, reason) = anonymous.closed.poll(5, TimeUnit.SECONDS) ?: error("the refused client was not closed")
            assertEquals(4401, code)
            assertEquals("name required", reason)
        } finally {
            server.stop()
            app.close()
        }
    }
}
