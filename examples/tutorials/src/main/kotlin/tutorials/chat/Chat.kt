package tutorials.chat

import io.kest.core.Container
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.RunningServer
import io.kest.http.http
import io.kest.json.jackson.JacksonJsonModule
import io.kest.validation.NotBlank
import io.kest.validation.MaxLength
import io.kest.websocket.OnGatewayConnection
import io.kest.websocket.OnGatewayDisconnect
import io.kest.websocket.SubscribeMessage
import io.kest.websocket.WebSocketGateway
import io.kest.websocket.WsClient
import io.kest.websocket.WebSocketModule
import io.kest.websocket.WsServer
import io.kest.websocket.useWebSockets

// NestJS "Realtime chat with WebSockets": a gateway that knows who connected, joins rooms, and relays messages.
// The client sends {"event":"message","data":{...}}; every other client in the room gets {"event":"message","data":{...}}.

data class ChatMessage(@NotBlank @MaxLength(500) val room: String = "", val text: String = "")

@WebSocketGateway("/chat")
class ChatGateway(private val server: WsServer) : OnGatewayConnection, OnGatewayDisconnect {
    override fun handleConnection(client: WsClient) {
        val name = client.request.query["name"]?.firstOrNull()
        if (name.isNullOrBlank()) { client.close(4401, "name required"); return }
        client.attributes["name"] = name
        client.join(LOBBY)
        server.to(LOBBY).emit("presence", mapOf("name" to name, "online" to true), except = client)
    }

    override fun handleDisconnect(client: WsClient) {
        val name = client.attributes["name"] ?: return
        server.to(LOBBY).emit("presence", mapOf("name" to name, "online" to false))
    }

    @SubscribeMessage("join")
    fun join(client: WsClient, room: String) {
        client.join(room)
    }

    /** Sends to everyone in the room except the sender, who already has the text. */
    @SubscribeMessage("message")
    fun message(client: WsClient, msg: ChatMessage) {
        server.to(msg.room).emit("message", mapOf("from" to client.attributes["name"], "room" to msg.room, "text" to msg.text), except = client)
    }

    companion object { const val LOBBY = "lobby" }
}

@Module(imports = [JacksonJsonModule::class], controllers = [ChatGateway::class])
class ChatModule

fun chatApp(): Container = Kest.create<ChatModule> { import(WebSocketModule.register()) }

fun Container.serveChat(adapter: io.kest.http.HttpAdapter): RunningServer = http(adapter) {
    useWebSockets()
}
