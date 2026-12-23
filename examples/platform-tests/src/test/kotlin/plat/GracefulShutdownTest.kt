package plat

import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/** Runs [ShutdownWorker] as a child JVM, stops it the way an operator would, and reads the log it leaves behind. */
class GracefulShutdownTest {
    private val java = Paths.get(System.getProperty("java.home"), "bin", "java").toString()

    private fun freePort(): Int = ServerSocket().use { it.bind(InetSocketAddress("localhost", 0)); it.localPort }

    /** The Java 21 launcher from the build (the tests themselves run on Java 11 by default); the test JVM when the property is missing. */
    private val java21 = System.getProperty("kest.test.java21") ?: java

    private fun start(port: Int, output: Path, env: Map<String, String>, vararg args: String, jvm: List<String> = emptyList(), java: String = this.java): Process {
        val builder = ProcessBuilder(listOf(java, *jvm.toTypedArray(), "-cp", System.getProperty("java.class.path"), "plat.ShutdownWorker", *args))
        builder.environment().apply { remove("NO_COLOR"); remove("FORCE_COLOR"); remove("TERM"); remove("HANG"); remove("BLOCK_LOG"); remove("KEST_SHUTDOWN_TIMEOUT"); putAll(env); put("PORT", port.toString()) }
        builder.redirectErrorStream(true).redirectOutput(output.toFile())
        return builder.start()
    }

    private fun answers(port: Int): Boolean = try {
        HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI("http://127.0.0.1:$port/ping")).timeout(Duration.ofSeconds(2)).build(), HttpResponse.BodyHandlers.ofString()).body() == "pong"
    } catch (e: Exception) { false }

    private fun waitUntil(timeoutMs: Long, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(100) }
        return cond()
    }

    @Test fun `a terminate signal is logged with its reason and exit code, the server stops before the providers, and the log is coloured`() {
        val port = freePort()
        val out = Files.createTempFile("kest-shutdown", ".log")
        val child = start(port, out, mapOf("TERM" to "xterm-256color"))
        try {
            assertTrue(waitUntil(60_000) { answers(port) }, "the application should start and answer on port $port")
            child.destroy()                                                  // SIGTERM
            assertTrue(child.waitFor(30, TimeUnit.SECONDS), "the application should stop after SIGTERM")
        } finally {
            if (child.isAlive) child.destroyForcibly()
        }
        val log = Files.readString(out)
        assertEquals(143, child.exitValue(), log)
        assertTrue(log.contains("Shutting down: terminated by SIGTERM (exit code 143)"), log)
        assertTrue(log.contains("PROBE closing (signal: SIGTERM)"), log)
        assertTrue(log.indexOf("Stopping HTTP server on port $port") < log.indexOf("PROBE closing"), "the server stops before the providers shut down\n$log")
        assertTrue(log.contains("Stopped in "), log)
        assertTrue(log.contains("\u001B[32m"), "a terminal type in TERM turns colours on\n$log")
    }

    @Test fun `an exception that ends the main thread is logged as the reason, with exit code 1`() {
        val out = Files.createTempFile("kest-failure", ".log")
        val child = start(freePort(), out, emptyMap(), "fail")
        assertTrue(child.waitFor(60, TimeUnit.SECONDS), "the failed application should exit")
        val log = Files.readString(out)
        assertEquals(1, child.exitValue(), log)
        assertTrue(log.contains("Uncaught exception in thread 'main': java.lang.IllegalStateException: boom"), log)
        assertTrue(log.contains("Shutting down: failed: uncaught exception in thread 'main': java.lang.IllegalStateException: boom (exit code 1)"), log)
        assertTrue(log.contains("PROBE closing (signal: none)"), log)
    }

    @Test fun `a close that hangs is abandoned at the timeout, with the signal's exit code, and NO_COLOR removes the colours`() {
        val port = freePort()
        val out = Files.createTempFile("kest-hang", ".log")
        val child = start(port, out, mapOf("HANG" to "1", "KEST_SHUTDOWN_TIMEOUT" to "1", "NO_COLOR" to "1"))
        try {
            assertTrue(waitUntil(60_000) { answers(port) }, "the application should start and answer on port $port")
            child.destroy()
            assertTrue(child.waitFor(30, TimeUnit.SECONDS), "a hung shutdown must not keep the process alive past the timeout")
        } finally {
            if (child.isAlive) child.destroyForcibly()
        }
        val log = Files.readString(out)
        assertEquals(143, child.exitValue(), log)
        assertTrue(log.contains("Shutdown did not finish within 1.0 s; exiting now"), log)
        assertFalse(log.contains("Stopped in "), log)
        assertFalse(log.contains("\u001B["), "NO_COLOR turns colours off\n$log")
    }

    /** The port is taken, so the server cannot bind on the main thread. The process must end with exit code 1, not keep its event loops alive. */
    @Test fun `a port already in use fails the start with exit code 1, and the process does not hang`() {
        val out = Files.createTempFile("kest-bind", ".log")
        ServerSocket().apply { reuseAddress = false; bind(InetSocketAddress(0)) }.use { taken ->
            val child = start(taken.localPort, out, emptyMap())
            val exited = child.waitFor(60, TimeUnit.SECONDS)
            if (!exited) child.destroyForcibly()
            val log = Files.readString(out)
            assertTrue(exited, "a failed start must not keep the process alive\n$log")
            assertEquals(1, child.exitValue(), log)
            assertTrue(log.contains("Uncaught exception in thread 'main': java.net.BindException"), log)
            assertTrue(log.contains("Shutting down: failed: uncaught exception in thread 'main': java.net.BindException"), log)
            assertTrue(log.contains("PROBE closing (signal: none)"), log)
        }
    }

    /**
     * The server is bound, then the main thread throws. Its event loops are non-daemon threads, so without the shutdown the JVM would never
     * exit: the process must end with exit code 1 and run the shutdown listener, which closes the server.
     */
    @Test fun `an exception on the main thread while the server runs ends the process with exit code 1`() {
        val port = freePort()
        val out = Files.createTempFile("kest-running-failure", ".log")
        val child = start(port, out, emptyMap(), "fail-running")
        val exited = child.waitFor(60, TimeUnit.SECONDS)
        if (!exited) child.destroyForcibly()
        val log = Files.readString(out)
        assertTrue(exited, "a failure on the main thread must not leave the server's event loops keeping the process alive\n$log")
        assertEquals(1, child.exitValue(), log)
        assertTrue(log.contains("Shutting down: failed: uncaught exception in thread 'main': java.lang.IllegalStateException: boom after start (exit code 1)"), log)
        assertTrue(log.contains("Stopping HTTP server on port $port"), log)
        assertTrue(log.contains("PROBE closing (signal: none)"), log)
    }

    /**
     * A log sink that blocks while holding a monitor, during the shutdown, and a close that hangs: the deadline must still end the process,
     * with the signal's exit code.
     */
    @Test fun `a log sink that blocks while holding a monitor cannot hold the process past its deadline`() {
        val port = freePort()
        val out = Files.createTempFile("kest-blocked-log", ".log")
        val child = start(port, out, mapOf("HANG" to "1", "BLOCK_LOG" to "1", "KEST_SHUTDOWN_TIMEOUT" to "1"))
        try {
            assertTrue(waitUntil(60_000) { answers(port) }, "the application should start and answer on port $port")
            child.destroy()                                                  // SIGTERM
            assertTrue(child.waitFor(30, TimeUnit.SECONDS), "a blocked log sink must not keep the process alive past the deadline")
        } finally {
            if (child.isAlive) child.destroyForcibly()
        }
        assertEquals(143, child.exitValue(), Files.readString(out))
    }

    /**
     * The same, on Java 21 with ONE virtual-thread carrier. A sink that blocks while holding a monitor pins that carrier, so a deadline that ran
     * on the virtual-thread scheduler could never resume. The child must say it has virtual threads, or the case is not what it claims to be.
     */
    @Test fun `on a single virtual-thread carrier, a blocked log sink still ends the process by its deadline`() {
        val port = freePort()
        val out = Files.createTempFile("kest-one-carrier", ".log")
        val child = start(port, out, mapOf("HANG" to "1", "BLOCK_LOG" to "1", "KEST_SHUTDOWN_TIMEOUT" to "1"),
            jvm = listOf("-Djdk.virtualThreadScheduler.parallelism=1"), java = java21)
        try {
            assertTrue(waitUntil(60_000) { answers(port) }, "the application should start and answer on port $port")
            child.destroy()                                                  // SIGTERM
            assertTrue(child.waitFor(30, TimeUnit.SECONDS), "a blocked log sink on one carrier must not keep the process alive past the deadline")
        } finally {
            if (child.isAlive) child.destroyForcibly()
        }
        val log = Files.readString(out)
        assertTrue(log.contains("VIRTUAL threads: true"), "the child must run on Java 21 with virtual threads\n$log")
        assertEquals(143, child.exitValue(), log)
    }
}
