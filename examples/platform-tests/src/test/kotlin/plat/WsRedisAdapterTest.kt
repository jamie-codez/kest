package plat

import io.kest.core.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.*
import io.kest.websocket.*
import io.kest.websocket.redis.RedisWsAdapter
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.util.concurrent.CompletionStage
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.*

@WebSocketGateway("/rooms")
class RoomsGateway(private val server: WsServer) {
    @SubscribeMessage("join") fun join(client: WsClient, room: String) { client.join(room) }
    @SubscribeMessage("shout") fun shout(client: WsClient, text: String) { server.to("lobby").emit("shouted", text, except = client) }
    @SubscribeMessage("all") fun all(text: String) { server.broadcast("announce", text) }
}
@Module(imports = [JacksonJsonModule::class], controllers = [RoomsGateway::class]) class RoomsApp

class WsRedisAdapterTest {
    private val http = HttpClient.newHttpClient()
    private class Client(val ws: WebSocket, val inbox: LinkedBlockingQueue<String>) {
        fun send(event: String, data: String) { ws.sendText("""{"event":"$event","data":$data}""", true).get(5, TimeUnit.SECONDS) }
        fun next(): Map<String, Any?> = Json.parseObject(inbox.poll(5, TimeUnit.SECONDS) ?: error("no message within 5s"))
        fun none() = inbox.poll(700, TimeUnit.MILLISECONDS) == null
    }
    private fun connect(port: Int): Client {
        val inbox = LinkedBlockingQueue<String>(); val buf = StringBuilder()
        val ws = http.newWebSocketBuilder().buildAsync(URI("ws://127.0.0.1:$port/rooms"), object : WebSocket.Listener {
            override fun onOpen(w: WebSocket) { w.request(1) }
            override fun onText(w: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? { buf.append(data); if (last) { inbox.add(buf.toString()); buf.setLength(0) }; w.request(1); return null }
        }).get(5, TimeUnit.SECONDS)
        return Client(ws, inbox)
    }
    private fun redisUp() = try { java.net.Socket("localhost", 56379).close(); true } catch (e: Exception) { false }

    @Test fun `a message sent on one instance reaches clients of another through Redis`() {
        assumeTrue(redisUp(), "Redis is not running: tools/test-infra.sh up redis")
        val channel = "kest:ws:test:" + java.util.UUID.randomUUID()
        val m1 = Testing.createModule<RoomsApp> { import(WebSocketModule.forRoot()) }; val m2 = Testing.createModule<RoomsApp> { import(WebSocketModule.forRoot()) }
        val s1 = m1.startHttp(NettyHttpAdapter(0)) { useWebSockets() }; val s2 = m2.startHttp(NettyHttpAdapter(0)) { useWebSockets() }
        val a1 = RedisWsAdapter("localhost", 56379, channel); val a2 = RedisWsAdapter("localhost", 56379, channel)
        m1.get<WsServer>().useAdapter(a1); m2.get<WsServer>().useAdapter(a2)
        try {
            Thread.sleep(500)                                              // the subscribers are connected
            val onA = connect(s1.port); val onB = connect(s2.port); val onB2 = connect(s2.port)
            onA.send("join", "\"lobby\""); onB.send("join", "\"lobby\""); Thread.sleep(300)      // onB2 stays out of the room

            onA.send("shout", "\"hello\"")
            assertEquals(mapOf("event" to "shouted", "data" to "hello"), onB.next(), "the member on the OTHER instance got it")
            assertTrue(onA.none(), "the sender is excluded (except = client), even though it is on the instance that published")
            assertTrue(onB2.none(), "a client that is not in the room gets nothing")

            onB2.send("all", "\"everyone\"")
            for (c in listOf(onA, onB, onB2)) assertEquals(mapOf("event" to "announce", "data" to "everyone"), c.next(), "a broadcast reaches every instance, each client exactly once")
            assertTrue(onA.none() && onB.none() && onB2.none(), "no duplicates: an instance ignores its own message when it comes back")
        } finally { a1.close(); a2.close(); m1.close(); m2.close() }
    }
}
