package io.kest.websocket

import io.kest.core.Threads

import io.kest.core.Json
import io.kest.core.Logger
import io.kest.http.HttpException
import io.kest.http.HttpRequest
import io.kest.http.WebSocketHandler
import io.kest.http.WebSocketSession
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Socket.IO over the same gateways. A Socket.IO client connects to [path] and names the gateway as its namespace:
 * ```
 * io("http://localhost:8080/chat", { transports: ["websocket"] })        // the gateway @WebSocketGateway("/chat")
 * socket.emit("say", { room: "a", text: "hi" }, (reply) => ...)          // @SubscribeMessage("say"); the return value is the acknowledgement
 * socket.on("message", ...)                                              // server.to(room).emit("message", ...) and client.send("message", ...)
 * ```
 * Implemented: Engine.IO v4 and Socket.IO v4 over the **WebSocket transport** (the client must use `transports: ["websocket"]`, or its HTTP long-polling start will not connect),
 * namespaces, events with acknowledgements, the `auth` payload (in `client.attributes["auth"]`), rooms and broadcast through [WsServer], ping and pong with timeouts,
 * and disconnects. Not implemented: HTTP long polling, binary attachments, and acknowledgements the server asks of a client.
 */
class SocketIoOptions {
    var path = "/socket.io"
    var pingIntervalMs = 25_000L
    var pingTimeoutMs = 20_000L
}

internal class SocketIoHandler(private val namespaces: Map<String, Gateway>, private val o: SocketIoOptions, private val server: WsServer) : WebSocketHandler {
    private val log = Logger("SocketIo")
    private val connections = ConcurrentHashMap<String, Connection>()
    private val timer = Executors.newScheduledThreadPool(1) { r -> Thread(r, "kest-socketio-ping").also { it.isDaemon = true } }

    /** One Engine.IO connection, which may carry several namespaces. */
    private inner class Connection(val eio: WebSocketSession) {
        val sessions = ConcurrentHashMap<String, NsSession>()
        @Volatile var lastPong = System.currentTimeMillis()
        var pinger: ScheduledFuture<*>? = null
    }

    /** The WebSocketSession a gateway sees for one namespace of a connection; it writes Socket.IO packets. */
    private inner class NsSession(val conn: Connection, val ns: String, override val id: String) : WebSocketSession, EventFramer {
        override val handshake: HttpRequest get() = conn.eio.handshake
        override val isOpen: Boolean get() = conn.eio.isOpen
        private val nsPrefix get() = if (ns == "/") "" else "$ns,"
        override fun send(text: String) { conn.eio.send(text) }
        override fun frame(event: String, dataJson: String) = "42$nsPrefix[${Json.stringify(event)},$dataJson]"
        fun ack(id: String, dataJson: String) = conn.eio.send("43$nsPrefix$id[$dataJson]")
        fun connected() = conn.eio.send("40$nsPrefix{\"sid\":${Json.stringify(id)}}")
        override fun close(code: Int, reason: String) { conn.eio.send("41$nsPrefix"); drop() }
        fun drop() { if (conn.sessions.remove(ns, this)) namespaces[ns]?.disconnect(this) }
    }

    override fun onOpen(session: WebSocketSession) {
        val c = Connection(session); connections[session.id] = c
        val sid = session.id
        session.send("0" + Json.stringify(mapOf("sid" to sid, "upgrades" to emptyList<String>(), "pingInterval" to o.pingIntervalMs, "pingTimeout" to o.pingTimeoutMs, "maxPayload" to 1_000_000)))
        c.pinger = timer.scheduleWithFixedDelay({
            if (System.currentTimeMillis() - c.lastPong > o.pingIntervalMs + o.pingTimeoutMs) { log.debug("Closing $sid: no pong"); session.close(1001, "ping timeout") }
            else runCatching { session.send("2") }
        }, o.pingIntervalMs, o.pingIntervalMs, TimeUnit.MILLISECONDS)
    }

    override fun onClose(session: WebSocketSession) {
        val c = connections.remove(session.id) ?: return
        c.pinger?.cancel(false)
        c.sessions.values.toList().forEach { it.drop() }
    }

    override fun onMessage(session: WebSocketSession, text: String) {
        val c = connections[session.id] ?: return
        if (text.isEmpty()) return
        when (text[0]) {
            '3' -> c.lastPong = System.currentTimeMillis()
            '2' -> session.send("3" + text.drop(1))                       // a client ping (v3 style): answer with the same payload
            '1' -> session.close(1000, "")
            '4' -> packet(c, text.substring(1))
            else -> {}                                                      // upgrade, noop
        }
    }

    // ---- Socket.IO packets: <type>[<ns>,][<ack id>]<json> ----
    private fun packet(c: Connection, p: String) {
        if (p.isEmpty()) return
        val type = p[0]
        var i = 1
        if (type == '5' || type == '6') { c.eio.send("44{\"message\":\"Binary attachments are not supported\"}"); return }
        var ns = "/"
        if (i < p.length && p[i] == '/') { val comma = p.indexOf(',', i).let { if (it < 0) p.length else it }; ns = p.substring(i, comma); i = minOf(comma + 1, p.length) }
        val digits = p.substring(i).takeWhile { it.isDigit() }
        // only an EVENT or ACK carries an id; for CONNECT the digits cannot be there (payloads start with '{')
        val ackId = if (type == '2' || type == '3') digits else ""
        i += ackId.length
        val body = p.substring(i)
        when (type) {
            '0' -> connect(c, ns, body)
            '1' -> c.sessions[ns]?.drop()
            '2' -> event(c, ns, ackId, body)
            else -> {}
        }
    }

    private fun connect(c: Connection, ns: String, auth: String) {
        val gateway = namespaces[ns]
        val prefix = if (ns == "/") "" else "$ns,"
        if (gateway == null) { c.eio.send("44$prefix{\"message\":\"Invalid namespace\"}"); return }
        if (c.sessions.containsKey(ns)) return
        val s = NsSession(c, ns, UUID.randomUUID().toString().replace("-", "").take(20)); c.sessions[ns] = s
        val client = gateway.connect(s)
        if (auth.isNotEmpty()) runCatching { client.attributes["auth"] = Json.parse(auth) }
        if (c.sessions[ns] === s) s.connected()
    }

    private fun event(c: Connection, ns: String, ackId: String, body: String) {
        val s = c.sessions[ns] ?: return
        val gateway = namespaces[ns] ?: return
        val client = gateway.client(s) ?: return
        val arr = try { Json.parse(body) as? List<*> } catch (e: Exception) { null } ?: return
        val name = arr.firstOrNull() as? String ?: return
        // the first argument is the payload; a trailing function on the client side is the acknowledgement, which arrives as the ack id
        val data = Json.stringify(arr.getOrNull(1))
        Threads.start {
            try {
                val result = gateway.dispatch(client, s.handshake, name, data)
                if (ackId.isNotEmpty()) s.ack(ackId, if (result == null || result == Unit) "" else server.encode(result))
            } catch (e: UnknownEventException) { if (ackId.isNotEmpty()) s.ack(ackId, Json.stringify(mapOf("error" to "Unknown event '$name'")))
            } catch (e: HttpException) { client.send("exception", mapOf("status" to e.status, "message" to (e.message ?: "error"))); if (ackId.isNotEmpty()) s.ack(ackId, "")
            } catch (e: Throwable) { log.error("Handler for '$name' failed: ${e.message}", e); client.send("exception", mapOf("status" to 500, "message" to "Internal server error")); if (ackId.isNotEmpty()) s.ack(ackId, "") }
        }
    }
}
