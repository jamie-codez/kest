package io.kest.microservices

import io.kest.core.Threads

import java.io.BufferedInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeoutException

/** TCP framing, as NestJS does: `<byte length>#<json>`. */
internal object Frames {
    fun write(out: OutputStream, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        synchronized(out) { out.write("${bytes.size}#".toByteArray()); out.write(bytes); out.flush() }
    }

    /** Reads one frame, or null at end of stream. */
    fun read(input: BufferedInputStream): String? {
        var len = 0; var digits = 0
        while (true) {
            val b = input.read()
            if (b < 0) return null
            if (b == '#'.code) break
            if (b !in '0'.code..'9'.code || ++digits > 9) throw IOException("bad frame header")
            len = len * 10 + (b - '0'.code)
        }
        val buf = input.readNBytes(len)
        if (buf.size < len) return null
        return String(buf, Charsets.UTF_8)
    }
}

/** NestJS `Transport.TCP` server side. Each connection is served on its own virtual thread; the accept loop is supervised. */
class TcpServer @JvmOverloads constructor(
    private val port: Int,
    private val host: String = "0.0.0.0",
    private val retryAttempts: Int = 0,
    private val retryDelay: Duration = Duration.ofSeconds(1),
) : MicroserviceTransport {
    override val name = "tcp"
    private var server: ServerSocket? = null
    private val sockets = CopyOnWriteArrayList<Socket>()
    private val log = io.kest.core.Logger("TcpServer")
    @Volatile private var supervisor: io.kest.core.Supervisor? = null
    /** The port actually bound (useful with port 0). */
    val boundPort: Int get() = server?.localPort ?: port

    override fun listen(patterns: Set<String>, handler: (String, MessageMeta) -> Sequence<String>?) {
        val ss = withRetries("binding port $port", retryAttempts, retryDelay) { ServerSocket(port, 128, InetAddress.getByName(host)) }
        server = ss
        supervisor = io.kest.core.supervisedThread("tcp-accept-$port", maxRestarts = 20, withinSeconds = 60) {
            while (!ss.isClosed) {
                val s = try { ss.accept() } catch (e: IOException) {
                    if (ss.isClosed) break
                    // a transient failure (too many open files, an aborted handshake) must not end the server
                    log.warn("accept failed: ${e.message}; still listening"); Thread.sleep(50); continue
                }
                sockets += s
                Threads.start("kest-tcp-conn") { serve(s, handler) }
            }
        }
    }

    private fun serve(s: Socket, handler: (String, MessageMeta) -> Sequence<String>?) {
        try {
            val input = BufferedInputStream(s.getInputStream()); val out = s.getOutputStream()
            while (true) {
                val msg = Frames.read(input) ?: break
                Threads.start {
                    try {
                        val meta = MessageMeta(name)
                        handler(msg, meta)?.forEach { answer -> synchronized(out) { Frames.write(out, answer) } }   // one frame at a time: streamed chunks of several messages share the socket
                    } catch (e: IOException) { /* client gone */ } catch (e: Throwable) { log.error("message failed: $e") }
                }
            }
        } catch (e: IOException) { /* connection reset */ } catch (e: Throwable) { log.error("connection failed: $e") } finally { sockets -= s; runCatching { s.close() } }
    }

    // the sockets are closed even when stopping the supervisor throws (an interrupted caller), so the port is released either way
    override fun close() {
        try { supervisor?.stop() } finally { runCatching { server?.close() }; sockets.forEach { runCatching { it.close() } } }
    }
}

/**
 * NestJS `Transport.TCP` client side: one persistent connection, requests matched to answers by id. The connection is opened on first use
 * and opened again after it drops, so a restarted server is reached again on the next call.
 */
class TcpClient @JvmOverloads constructor(
    private val host: String,
    private val port: Int,
    private val retryAttempts: Int = 0,
    private val retryDelay: Duration = Duration.ofSeconds(1),
) : ClientTransport {
    override val name = "tcp"
    @Volatile private var socket: Socket? = null
    private val pending = PendingRequests()
    private val log = io.kest.core.Logger("TcpClient")

    @Synchronized override fun connect() {
        if (socket?.isClosed == false) return
        socket = withRetries("connecting to $host:$port", retryAttempts, retryDelay) {
            Socket(if (host == "0.0.0.0") "localhost" else host, port).also { it.tcpNoDelay = true }
        }.also { s -> startReader(s) }
    }

    private fun startReader(s: Socket) {
        Threads.start("kest-tcp-client") {
            try {
                val input = BufferedInputStream(s.getInputStream())
                while (true) { val msg = Frames.read(input) ?: break; Envelope.parse(msg).let { pending.complete(it.id, msg) } }
            } catch (e: IOException) { /* closed */ } finally {
                synchronized(this) { if (socket === s) socket = null }
                pending.failAll(IOException("connection closed"))
                runCatching { s.close() }
            }
        }
    }

    private fun writer(): Socket {
        socket?.takeIf { !it.isClosed }?.let { return it }
        connect()
        return socket ?: throw IOException("not connected to $host:$port")
    }

    override fun request(pattern: String, id: String, dataJson: String, timeout: Duration, headers: Map<String, String>): String {
        val f = pending.expect(id)
        try { Frames.write(writer().getOutputStream(), Envelope.request(pattern, id, dataJson, null, headers)) } catch (e: IOException) {
            pending.complete(id, Envelope.error(id, "connection failed: ${e.message}", 503))
            log.warn("request '$pattern' could not be sent: ${e.message}")
        }
        return try { pending.await(id, f, timeout) } catch (e: TimeoutException) { throw e } catch (e: java.util.concurrent.ExecutionException) { throw RpcException(e.cause?.message ?: "connection closed", 503) }
    }

    override fun requestStream(pattern: String, id: String, dataJson: String, timeout: Duration, headers: Map<String, String>): Sequence<String> {
        val replies = pending.expectStream(id, timeout)
        try { Frames.write(writer().getOutputStream(), Envelope.request(pattern, id, dataJson, null, headers)) } catch (e: IOException) {
            pending.complete(id, Envelope.error(id, "connection failed: ${e.message}", 503))
            log.warn("request '$pattern' could not be sent: ${e.message}")
        }
        return replies
    }

    override fun publish(pattern: String, dataJson: String, headers: Map<String, String>) = Frames.write(writer().getOutputStream(), Envelope.request(pattern, null, dataJson, null, headers))
    override fun close() { runCatching { socket?.close() } }
}
