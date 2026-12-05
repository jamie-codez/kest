package io.kest.testing

import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.test.*
import org.junit.jupiter.api.Test

class LoopbackProbeTest {
    @Test fun `a port answered by HTTP is ours, a port answered by something else is not`() {
        val http = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        http.createContext("/") { ex -> ex.sendResponseHeaders(404, -1); ex.close() }
        http.start()
        try {
            assertTrue(isOwnLoopbackPort(http.address.port))
        } finally { http.stop(0) }
    }

    @Test fun `a port held by a process that does not speak HTTP fails the probe`() {
        // stands in for the emulator's listener, which answers any connection with binary frames
        val other = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val worker = thread(isDaemon = true) {
            while (!other.isClosed) runCatching { other.accept().use { it.getOutputStream().write(byteArrayOf(0, 0, 0x18, 4, 0, 0, 0, 0, 0, 0, 4, 0, 0x40, 0)) } }
        }
        try {
            assertFalse(isOwnLoopbackPort(other.localPort))
        } finally { other.close(); worker.join(2000) }
    }

    @Test fun `a TLS server, which answers plaintext with a TLS alert or closes, is ours`() {
        val tls = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val worker = thread(isDaemon = true) { while (!tls.isClosed) runCatching { tls.accept().use { it.getOutputStream().write(byteArrayOf(0x15, 3, 3, 0, 2, 2, 10)) } } }
        try { assertTrue(isOwnLoopbackPort(tls.localPort)) } finally { tls.close(); worker.join(2000) }
    }

    @Test fun `a port nothing listens on fails the probe`() {
        val free = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        assertFalse(isOwnLoopbackPort(free))
    }
}
