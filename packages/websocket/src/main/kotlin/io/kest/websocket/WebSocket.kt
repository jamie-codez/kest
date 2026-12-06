package io.kest.websocket

import io.kest.core.*
import io.kest.http.*
import java.util.concurrent.ConcurrentHashMap

/** Marks a class as a gateway served at [value], declared like a controller: `@WebSocketGateway("/chat") class ChatGateway(...)`, no `@Injectable`, listed in the module's `controllers`. */
@Injectable
@Discoverable
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class WebSocketGateway(val value: String = "/ws")

/**
 * Handles messages of the form `{"event":"name","data":...}`: `@SubscribeMessage("chat") fun chat(client: WsClient, text: String): String`.
 * A parameter of type [WsClient] is the sender; the first other parameter is the payload. A non-null return value is sent back as
 * `{"event":"chat","data":<value>}`.
 */
@Discoverable
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class SubscribeMessage(val value: String)

/** Implement on a gateway to learn about connections (check `client.request` headers or query here to authenticate, and `client.close()` to refuse). */
interface OnGatewayConnection { fun handleConnection(client: WsClient) }
interface OnGatewayDisconnect { fun handleDisconnect(client: WsClient) }

/** A session that has its own wire format for events (Socket.IO). Sessions without it get the JSON envelope `{"event": ..., "data": ...}`. */
interface EventFramer { fun frame(event: String, dataJson: String): String }

class WsClient internal constructor(private val session: WebSocketSession, private val server: WsServer) {
    val id: String get() = session.id
    /** The HTTP upgrade request: query string, headers, cookies. */
    val request: HttpRequest get() = session.handshake
    val attributes: MutableMap<String, Any?> = ConcurrentHashMap<String, Any?>().let { java.util.Collections.synchronizedMap(HashMap()) }
    val rooms: Set<String> get() = server.roomsOf(this)
    val isOpen: Boolean get() = session.isOpen

    /** Sends `{"event": event, "data": data}` to this client. */
    fun send(event: String, data: Any? = null) = session.send(frame(event, data))
    internal fun frame(event: String, data: Any?): String = frameRaw(event, server.encode(data))
    internal fun frameRaw(event: String, dataJson: String): String = (session as? EventFramer)?.frame(event, dataJson) ?: server.frameRaw(event, dataJson)
    fun join(room: String) = server.join(this, room)
    fun leave(room: String) = server.leave(this, room)
    @JvmOverloads fun close(code: Int = 1000, reason: String = "") = session.close(code, reason)
    internal fun raw(text: String) = session.send(text)
}

/**
 * Carries broadcasts between application instances, so `server.broadcast(...)` and `server.to("room").emit(...)` reach clients connected to ANY instance
 * (NestJS: a Socket.IO adapter). Implement it over a message bus (see the `websocket-redis` package); [WsServer.useAdapter] attaches it.
 * Messages are opaque strings; every instance receives the ones published by all instances (its own too, which it must ignore: the server does).
 */
interface WsAdapter {
    fun publish(message: String)
    fun subscribe(onMessage: (String) -> Unit)
    fun close() {}
}

/** Reaches every connected client: broadcast, or the members of a room. Inject it into gateways and services. */
@Provided
class WsServer(private val codec: () -> Codec) {
    private val clients = ConcurrentHashMap<String, WsClient>()
    private val rooms = ConcurrentHashMap<String, MutableSet<String>>()
    private val origin = java.util.UUID.randomUUID().toString()
    @Volatile private var adapter: WsAdapter? = null

    /** Shares broadcasts with other instances through [adapter]. Messages to one client (`client.send`) stay local; clients, rooms and `clients()` are per instance. */
    fun useAdapter(adapter: WsAdapter) { this.adapter = adapter; adapter.subscribe(::receive) }

    fun clients(): Collection<WsClient> = clients.values
    fun client(id: String): WsClient? = clients[id]

    /** To everyone (on every instance when an adapter is attached). */
    fun broadcast(event: String, data: Any? = null) {
        val json = encode(data); deliverAll(event, json)
        adapter?.publish(Json.stringify(mapOf("o" to origin, "t" to "all", "e" to event, "d" to json)))
    }

    /** To one room: `server.to("lobby").emit("joined", name)`. */
    fun to(room: String) = Room(room)
    inner class Room(private val name: String) {
        fun emit(event: String, data: Any? = null, except: WsClient? = null) {
            val json = encode(data); deliverRoom(name, event, json, except?.id)
            adapter?.publish(Json.stringify(mapOf("o" to origin, "t" to "room", "r" to name, "e" to event, "d" to json, "x" to except?.id)))
        }
        val size: Int get() = rooms[name]?.size ?: 0
    }

    private fun deliverAll(event: String, json: String) { clients.values.forEach { it.raw(it.frameRaw(event, json)) } }
    private fun deliverRoom(room: String, event: String, json: String, exceptId: String?) {
        rooms[room]?.toList()?.forEach { id -> clients[id]?.takeIf { it.id != exceptId }?.let { c -> c.raw(c.frameRaw(event, json)) } }
    }
    private fun receive(message: String) {
        val m = try { Json.parseObject(message) } catch (e: Exception) { return }
        if (m["o"] == origin) return                                   // our own message coming back
        val event = m["e"]?.toString() ?: return; val json = m["d"]?.toString() ?: "null"
        when (m["t"]) { "all" -> deliverAll(event, json); "room" -> deliverRoom(m["r"].toString(), event, json, m["x"]?.toString()) }
    }

    internal fun register(c: WsClient) { clients[c.id] = c }
    internal fun unregister(c: WsClient) { clients.remove(c.id); rooms.values.forEach { it.remove(c.id) } }
    internal fun join(c: WsClient, room: String) { rooms.getOrPut(room) { ConcurrentHashMap.newKeySet() } += c.id }
    internal fun leave(c: WsClient, room: String) { rooms[room]?.remove(c.id) }
    internal fun roomsOf(c: WsClient): Set<String> = rooms.filterValues { c.id in it }.keys
    internal fun encode(data: Any?): String = if (data == null) "null" else String(codec.invoke().encode(data, null))
    internal fun frameRaw(event: String, dataJson: String): String = "{\"event\":" + Json.stringify(event) + ",\"data\":" + dataJson + "}"
    internal fun frame(event: String, data: Any?): String =
        "{\"event\":" + Json.stringify(event) + ",\"data\":" + (if (data == null) "null" else String(codec.invoke().encode(data, null))) + "}"
}

/**
 * Wires every `@WebSocketGateway` provider to its path. Call inside `container.http(adapter) { useWebSockets() }`.
 * Guards, interceptors, filters and pipes (global ones from [configure], and `@UseGuards`, `@Role`... on the gateway or handler) run around every
 * `@SubscribeMessage` handler; they see the handshake request, so a token in the handshake headers or query string can authenticate messages.
 */
fun HttpConfig.useWebSockets(socketIo: SocketIoOptions? = SocketIoOptions(), configure: PipelineConfig.() -> Unit = {}) {
    val container = container
    val pipeline = HandlerPipeline(container, PipelineConfig().apply(configure))
    val server = container.get(WsServer::class)
    val codec = container.get(Codec::class)
    val byGateway = container.methodsWith<SubscribeMessage>().groupBy { it.owner }
    val namespaces = LinkedHashMap<String, Gateway>()
    for ((gateway, annotation, _) in container.classesWith(WebSocketGateway::class)) {
        val handlers = byGateway[gateway::class].orEmpty().associateBy { it.annotation.value }
        val g = Gateway(gateway, handlers, server, codec, pipeline)
        mountWebSocket(annotation.value, g)
        namespaces["/" + annotation.value.trim('/')] = g
    }
    // Socket.IO clients connect to /socket.io and name the gateway as a namespace: the same gateways answer both protocols
    if (socketIo != null && namespaces.isNotEmpty()) mountWebSocket(socketIo.path, SocketIoHandler(namespaces, socketIo, server))
}

internal class Gateway(
    private val instance: Any,
    private val handlers: Map<String, BoundMethod<SubscribeMessage>>,
    private val server: WsServer,
    private val codec: Codec,
    private val pipeline: HandlerPipeline,
) : WebSocketHandler {
    private val log = Logger("WebSocket")
    private val clients = ConcurrentHashMap<String, WsClient>()

    /** Starts a connection on this gateway: registers the client and runs `handleConnection`. */
    fun connect(session: WebSocketSession): WsClient {
        val c = WsClient(session, server).also { clients[session.id] = it; server.register(it) }
        try { (instance as? OnGatewayConnection)?.handleConnection(c) } catch (e: Throwable) { log.error("handleConnection failed: ${e.message}", e); io.kest.core.ErrorHooks.report(e, "websocket", mapOf("event" to "connection")); c.close(1011, "error") }
        return c
    }

    fun disconnect(session: WebSocketSession) {
        val c = clients.remove(session.id) ?: return
        server.unregister(c)
        try { (instance as? OnGatewayDisconnect)?.handleDisconnect(c) } catch (e: Throwable) { log.error("handleDisconnect failed: ${e.message}", e) }
    }

    fun client(session: WebSocketSession): WsClient? = clients[session.id]
    fun handles(event: String) = event in handlers

    /** Runs the handler of [event] through guards, pipes and interceptors. Returns what it returned; throws what it threw. */
    fun dispatch(client: WsClient, handshake: HttpRequest, event: String, dataJson: String): Any? {
        val h = handlers[event] ?: throw UnknownEventException(event)
        val args = arrayOfNulls<Any?>(h.method.params.size)
        return runSuspend {
            pipeline.run(h, handshake, codec, type = "ws", data = dataJson, transportContext = client) { ctx ->
                var payloadUsed = false
                h.method.params.forEachIndexed { i, p ->
                    args[i] = when {
                        p.type.classifier == WsClient::class -> client
                        !payloadUsed -> {
                            payloadUsed = true
                            val decoded = if (dataJson == "null" && p.type.isMarkedNullable) null else codec.decode(dataJson.toByteArray(), p.type)
                            ctx.piped(decoded, ParamKind.BODY, p.name, p.type) ?: decoded
                        }
                        else -> null
                    }
                }
                h.invoke(*args)
            }
        }
    }

    override fun onOpen(session: WebSocketSession) { connect(session) }
    override fun onClose(session: WebSocketSession) { disconnect(session) }

    override fun onMessage(session: WebSocketSession, text: String) {
        val client = clients[session.id] ?: return
        val msg = try { Json.parseObject(text) } catch (e: Exception) { client.send("error", mapOf("message" to "Messages must be JSON like {\"event\":\"name\",\"data\":...}")); return }
        val event = msg["event"] as? String ?: run { client.send("error", mapOf("message" to "Missing \"event\"")); return }
        try {
            val result = dispatch(client, session.handshake, event, Json.stringify(msg["data"]))
            if (result != null && result != Unit) client.send(event, result)
        } catch (e: UnknownEventException) { client.send("error", mapOf("message" to "Unknown event '$event'"))
        } catch (e: HttpException) { client.send("exception", mapOf("status" to e.status, "message" to (e.message ?: "error")))
        } catch (e: Throwable) { log.error("Handler for '$event' failed: ${e.message}", e); io.kest.core.ErrorHooks.report(e, "websocket", mapOf("event" to event)); client.send("exception", mapOf("status" to 500, "message" to "Internal server error")) }
    }
}

internal class UnknownEventException(val event: String) : RuntimeException("Unknown event '$event'")

@Module(global = true)
class WebSocketModule {
    companion object {
        @JvmStatic fun register(): DynamicModule = forRoot()
        @JvmStatic fun forRoot(): DynamicModule = DynamicModule(WebSocketModule::class, listOf(ProviderDef(type = WsServer::class, factory = { r -> WsServer { r.get(Codec::class) } })))
    }
}
