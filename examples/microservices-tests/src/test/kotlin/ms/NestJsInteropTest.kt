package ms

import io.kest.core.*
import io.kest.microservices.*
import io.kest.testing.Testing
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.test.assertEquals

// Kest and a real NestJS (11.x) speak the TCP wire format to each other. The peers live in nest-interop/ (run `npm install` there once);
// without Node or those packages the test is skipped.

private val interop = File("nest-interop")

private fun nodeReady(): Boolean = interop.resolve("node_modules/@nestjs/microservices").isDirectory &&
    runCatching { ProcessBuilder("node", "--version").start().waitFor() == 0 }.getOrDefault(false)

private fun freePort(): Int = java.net.ServerSocket(0).use { it.localPort }

private fun waitForPort(port: Int, seconds: Long = 20) {
    val end = System.currentTimeMillis() + seconds * 1000
    while (System.currentTimeMillis() < end) {
        try { Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 200); return } } catch (_: Exception) { Thread.sleep(100) }
    }
    error("nothing listens on $port")
}

class NestJsInteropTest {
    @Test fun `a Kest client calls a NestJS TCP server`() {
        assumeTrue(nodeReady(), "needs Node and `npm install` in examples/microservices-tests/nest-interop")
        val port = freePort()
        val log = File.createTempFile("nest-server", ".log")
        val server = ProcessBuilder("node", "server.mjs", port.toString()).directory(interop).redirectErrorStream(true).redirectOutput(log).start()
        try {
            waitForPort(port)
            Testing.createModule<NestCallerModule> { import(ClientsModule.register { client("NEST", TcpOptions(port)) }) }.use { caller ->
                assertEquals(6, caller.get<Clients>()["NEST"].send<Int>("sum", listOf(1, 2, 3)), "a NestJS answer, read by Kest")
            }
        } finally { server.destroy(); server.waitFor(); log.delete() }
    }

    @Test fun `a NestJS client calls a Kest TCP server`() {
        assumeTrue(nodeReady(), "needs Node and `npm install` in examples/microservices-tests/nest-interop")
        val port = freePort()
        val service = createMicroservice<NestServiceModule>(TcpOptions(port)).listen()
        try {
            val out = File.createTempFile("nest-client", ".out")
            val client = ProcessBuilder("node", "client.mjs", port.toString()).directory(interop).redirectErrorStream(true).redirectOutput(out).start()
            assertEquals(0, client.waitFor().also { }, "the NestJS client finished")
            assertEquals("""{"sum":6}""", out.readText().lines().last { it.isNotBlank() }.trim(), "a Kest answer, read by NestJS")
            out.delete()
        } finally { service.close() }
    }
}
