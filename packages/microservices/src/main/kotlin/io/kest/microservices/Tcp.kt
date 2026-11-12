package io.kest.microservices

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

/** NestJS `Transport.TCP` server side. */
class TcpServer @JvmOverloads constructor(private val port: Int, private val host: String = "0.0.0.0") : MicroserviceTransport {
    override val name = "tcp"
    private var server: ServerSocket? = null
    private val sockets = CopyOnWriteArrayList<Socket>()
    /** The port actually bound (useful with port 0). */
    val boundPort: Int get() = server?.localPort ?: port

    override fun listen(patterns: Set<String>, handler: (String) -> String?) {
        val ss = ServerSocket(port, 128, InetAddress.getByName(host)); server = ss
        Thread.ofVirtual().name("kest-tcp-accept").start {
            while (!ss.isClosed) {
                val s = try { ss.accept() } catch (e: IOException) { break }
                sockets += s
                Thread.ofVirtual().start {
                    try {
                        val input = BufferedInputStream(s.getInputStream()); val out = s.getOutputStream()
                        while (true) {
                            val msg = Frames.read(input) ?: break
                            Thread.ofVirtual().start { try { handler(msg)?.let { Frames.write(out, it) } } catch (e: IOException) { /* client gone */ } }
                        }
                    } catch (e: IOException) { /* connection reset */ } finally { sockets -= s; runCatching { s.close() } }
                }
            }
        }
    }

    override fun close() { runCatching { server?.close() }; sockets.forEach { runCatching { it.close() } } }
}

/** NestJS `Transport.TCP` client side: one persistent connection, requests matched to answers by id. */
class TcpClient(private val host: String, private val port: Int) : ClientTransport {
    override val name = "tcp"
    private var socket: Socket? = null
    private val pending = PendingRequests()

    @Synchronized override fun connect() {
        if (socket?.isClosed == false) return
        val s = Socket(host, port).also { it.tcpNoDelay = true }; socket = s
        Thread.ofVirtual().name("kest-tcp-client").start {
            try {
                val input = BufferedInputStream(s.getInputStream())
                while (true) { val msg = Frames.read(input) ?: break; Envelope.parse(msg).let { pending.complete(it.id, msg) } }
            } catch (e: IOException) { /* closed */ } finally { pending.failAll(IOException("connection closed")) }
        }
    }

    override fun request(pattern: String, id: String, dataJson: String, timeout: Duration, headers: Map<String, String>): String {
        val f = pending.expect(id)
        try { Frames.write(socket!!.getOutputStream(), Envelope.request(pattern, id, dataJson, null, headers)) } catch (e: IOException) { throw RpcException("connection failed: ${e.message}", 503) }
        return try { pending.await(id, f, timeout) } catch (e: TimeoutException) { throw e } catch (e: java.util.concurrent.ExecutionException) { throw RpcException(e.cause?.message ?: "connection closed", 503) }
    }

    override fun publish(pattern: String, dataJson: String, headers: Map<String, String>) = Frames.write(socket!!.getOutputStream(), Envelope.request(pattern, null, dataJson, null, headers))
    override fun close() { runCatching { socket?.close() } }
}
