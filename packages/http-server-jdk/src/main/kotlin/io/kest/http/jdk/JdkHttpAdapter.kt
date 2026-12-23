package io.kest.http.jdk

import io.kest.core.Threads

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.kest.http.HttpAdapter
import io.kest.http.HttpApplication
import io.kest.http.HttpMethod
import io.kest.http.HttpRequest
import io.kest.http.HttpResponse
import io.kest.http.RequestDrain
import io.kest.http.RunningServer
import io.kest.core.runSuspend
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Zero-dependency engine on the JDK's built-in server. One virtual thread per request (JDK 21+), so
 * blocking handlers are fine. Good for tests and small services; use the Netty adapter for heavy load.
 * Pass port = 0 to let the OS pick one (see [RunningServer.port]).
 */
class JdkHttpAdapter @JvmOverloads constructor(
    private val port: Int = 8080,
    private val host: String = "0.0.0.0",
    /** How long [RunningServer.stop] waits for requests in flight to finish their responses before it closes the connections. */
    private val shutdownTimeoutMillis: Long = 5_000,
) : HttpAdapter {

    override fun start(app: HttpApplication): RunningServer {
        check(!app.hasWebSockets) { "The JDK engine does not support WebSockets. Use NettyHttpAdapter." }
        val server = HttpServer.create(InetSocketAddress(host, port), 0)
        val executor = Threads.executor()
        val drain = RequestDrain()
        // The thread answering each request. A stream can wait in application code between events, so these are what stop must cancel.
        val tasks = ConcurrentHashMap.newKeySet<Thread>()
        server.executor = executor
        server.createContext("/") { exchange ->
            exchange.closing {
                tasks += Thread.currentThread()
                try {
                    // Stopping: a request that arrives now is refused, and one already admitted is answered before the connections close.
                    val admitted = drain.enter()
                    try { write(it, if (admitted) answer(app, it) else HttpResponse(503)) } finally { drain.exit() }
                } finally { tasks -= Thread.currentThread() }
            }
        }
        server.start()
        return object : RunningServer {
            override val port: Int get() = server.address.port
            override fun stop() {
                val expired = !drain.drain(shutdownTimeoutMillis)
                // The connections close BEFORE the interrupt: an interrupted stream then cannot send its terminating chunk.
                server.stop(0)
                if (expired) tasks.forEach { it.interrupt() }   // the deadline passed: a stream waiting for its next event ends now
                executor.shutdownNow()                  // no new tasks; a task that ignores the interrupt is left behind, not waited for
                val end = System.nanoTime() + CANCEL_BUDGET_MILLIS * 1_000_000
                while (tasks.isNotEmpty() && System.nanoTime() < end) Thread.sleep(10)
            }
        }
    }

    private fun answer(app: HttpApplication, exchange: HttpExchange): HttpResponse = try {
        val request = toRequest(exchange)
        if (request == null) HttpResponse(501) else runSuspend { app.handle(request) }
    } catch (e: Throwable) {
        io.kest.core.Logger("JdkHttpAdapter").error("Adapter error: $e")
        HttpResponse(500)
    }

    private fun toRequest(ex: HttpExchange): HttpRequest? {
        val method = HttpMethod.parse(ex.requestMethod) ?: return null
        val query = LinkedHashMap<String, MutableList<String>>()
        ex.requestURI.rawQuery?.split('&')?.filter { it.isNotEmpty() }?.forEach { pair ->
            val k = decode(pair.substringBefore('='))
            val v = decode(pair.substringAfter('=', ""))
            query.getOrPut(k) { ArrayList() } += v
        }
        return HttpRequest(
            method = method,
            path = ex.requestURI.path,
            query = query,
            headers = ex.requestHeaders.entries.associate { it.key.lowercase() to it.value.toList() },
            body = ex.requestBody.readAllBytes(),
            remoteAddress = ex.remoteAddress?.address?.hostAddress,
        )
    }

    private fun write(ex: HttpExchange, r: HttpResponse) {
        r.headers.forEach { (k, v) -> if (k != "x-kest-content-length") ex.responseHeaders.add(k, v) }
        r.setCookies.forEach { ex.responseHeaders.add("Set-Cookie", it) }
        val stream = r.stream
        if (stream != null) {
            val length = r.headers["x-kest-content-length"]?.toLongOrNull()
            ex.sendResponseHeaders(r.status, length ?: 0)          // 0 = chunked
            val out = ex.responseBody
            // Send the headers now: a client waiting for them must not wait for the first event (a stream can be quiet for a long time).
            out.flush()
            var aborted = false
            try {
                stream.writeTo(object : io.kest.http.StreamSink {
                    override fun write(bytes: ByteArray) { out.write(bytes) }
                    override fun flush() { out.flush() }
                })
            } catch (e: java.io.IOException) { /* client went away */ }
            catch (e: InterruptedException) { aborted = true }   // cancelled by stop(): the response is not closed, so no terminating chunk is written
            finally { if (!aborted) runCatching { out.close() } }
            return
        }
        if (r.body.isEmpty()) {
            ex.sendResponseHeaders(r.status, -1)
        } else {
            ex.sendResponseHeaders(r.status, r.body.size.toLong())
            ex.responseBody.use { it.write(r.body) }
        }
    }

    private fun decode(s: String) = URLDecoder.decode(s, StandardCharsets.UTF_8)
}

/** How long [RunningServer.stop] waits for interrupted requests to end, after the drain deadline. Short, so the process deadline still has time for providers. */
private const val CANCEL_BUDGET_MILLIS = 500L

/** Runs [block] with this exchange, and closes it afterwards. HttpExchange is not AutoCloseable before Java 18, so `use` does not apply. */
private inline fun <T> HttpExchange.closing(block: (HttpExchange) -> T): T = try { block(this) } finally { close() }
