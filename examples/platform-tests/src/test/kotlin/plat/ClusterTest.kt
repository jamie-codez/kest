package plat

import io.kest.core.Cluster
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Paths
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ClusterTest {
    private fun answers(port: Int): Boolean = try {
        HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI("http://127.0.0.1:$port/pid")).timeout(Duration.ofSeconds(2)).build(), HttpResponse.BodyHandlers.ofString()).statusCode() == 200
    } catch (e: Exception) { false }

    private fun waitUntil(timeoutMs: Long, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(100) }
        return cond()
    }

    @Test fun `the supervisor runs two workers on one port and replaces a worker that dies`() {
        val port = ServerSocket().use { it.bind(InetSocketAddress("localhost", 0)); it.localPort }
        val java = Paths.get(System.getProperty("java.home"), "bin", "java").toString()
        val sup = Cluster.start(2, listOf(java, "-cp", System.getProperty("java.class.path"), "plat.ClusterWorker"), mapOf("PORT" to port.toString()))
        val alive = { pid: Long -> ProcessHandle.of(pid).map { it.isAlive }.orElse(false) }
        try {
            assertTrue(waitUntil(60_000) { sup.pids().size == 2 && answers(port) }, "both workers should start and answer on port $port")
            val first = sup.pids()
            assertEquals(2, first.toSet().size, "two distinct worker processes")

            ProcessHandle.of(first[0]).orElseThrow().destroyForcibly()
            assertTrue(waitUntil(60_000) { sup.pids().size == 2 && sup.pids()[0] != first[0] && alive(sup.pids()[0]) }, "worker 0 should be restarted with a new process")
            assertTrue(waitUntil(30_000) { answers(port) }, "the port keeps answering after a restart")
        } finally {
            sup.stop()
        }
        assertTrue(waitUntil(15_000) { sup.pids().none(alive) }, "stopping the supervisor stops every worker")
    }
}
