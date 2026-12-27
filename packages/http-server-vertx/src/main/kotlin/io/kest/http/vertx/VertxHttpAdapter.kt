package io.kest.http.vertx

import io.kest.core.Threads

import io.kest.core.Logger
import io.kest.core.runSuspend
import io.kest.http.HttpAdapter
import io.kest.http.HttpApplication
import io.kest.http.HttpMethod
import io.kest.http.HttpRequest
import io.kest.http.HttpResponse
import io.kest.http.RunningServer
import io.kest.http.StreamSink
import io.vertx.core.Context
import io.vertx.core.Future
import io.vertx.core.Promise
import io.vertx.core.Vertx
import io.vertx.core.buffer.Buffer
import io.vertx.core.http.HttpServerOptions
import io.vertx.core.http.HttpServerRequest
import io.vertx.core.http.HttpServerResponse
import java.net.URI
import java.time.Duration
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Engine on Eclipse Vert.x: the event loop reads each request without blocking, and a virtual thread runs the handler, so blocking code is fine.
 * Pass your own [vertx] to share its event loops and worker pools with the rest of your application; without one the adapter creates a Vert.x
 * instance and closes it on stop. Pass port = 0 to let the OS pick one (see [RunningServer.port]).
 *
 * WebSockets are not supported yet: use [io.kest.http.netty.NettyHttpAdapter] for them.
 *
 * ```
 * DynamicModule.create(ServerModule::class) { provide(HttpAdapter::class) { VertxHttpAdapter(8080) } }
 * ```
 */
class VertxHttpAdapter @JvmOverloads constructor(
    private val port: Int = 8080,
    private val host: String = "0.0.0.0",
    private val vertx: Vertx? = null,
) : HttpAdapter {

    /**
     * How long [RunningServer.stop] lets requests in flight finish before it closes their connections. Read when the server starts, so set it
     * before [start]. A property rather than a constructor parameter: the constructor keeps the signatures that compiled callers were built against.
     */
    var shutdownTimeoutMillis: Long = 5_000

    override fun start(app: HttpApplication): RunningServer {
        check(!app.hasWebSockets) { "The Vert.x engine does not support WebSockets yet. Use NettyHttpAdapter." }
        val ownsVertx = vertx == null
        val vx = vertx ?: Vertx.vertx()
        val executor = Threads.executor()
        val server = vx.createHttpServer(HttpServerOptions().setHost(host).setPort(port))
        server.requestHandler { req -> serve(vx, app, executor, req) }
        val started = try {
            server.listen().toCompletionStage().toCompletableFuture().get()
        } catch (e: Exception) {
            Threads.close(executor); if (ownsVertx) vx.close()
            throw e
        }
        val stopped = AtomicBoolean(false)
        val drainMillis = shutdownTimeoutMillis
        return object : RunningServer {
            override val port: Int get() = started.actualPort()
            override fun stop() {
                if (!stopped.compareAndSet(false, true)) return
                // Graceful and bounded: the server stops accepting, the requests in flight finish, and the connections close once they have, or
                // when the timeout fires. Then whatever still runs is interrupted (a stream waiting for its next event ends now), and waited for
                // only briefly, so the process deadline still has time for the providers.
                started.shutdown(Duration.ofMillis(drainMillis)).toCompletionStage().toCompletableFuture().get()
                executor.shutdownNow()
                executor.awaitTermination(CANCEL_BUDGET_MILLIS, TimeUnit.MILLISECONDS)
                if (ownsVertx) vx.close().toCompletionStage().toCompletableFuture().get()
            }
        }
    }

    /** Reads the body on the event loop, then hands the request to a virtual thread. */
    private fun serve(vx: Vertx, app: HttpApplication, executor: ExecutorService, req: HttpServerRequest) {
        val loop = vx.getOrCreateContext()
        req.body()
            .onSuccess { buffer -> executor.execute { answering { dispatch(app, loop, req, buffer.bytes) } } }
            .onFailure { e -> executor.execute { answering { write(loop, req, HttpResponse(400)); Logger("VertxHttpAdapter").debug("Body not read: $e") } } }
    }

    /** Runs one request on its virtual thread. Stop may interrupt it, and an interrupted request ends quietly. */
    private inline fun answering(block: () -> Unit) {
        try { block() } catch (e: InterruptedException) { /* cancelled by stop() */ } catch (e: Exception) { Logger("VertxHttpAdapter").debug("Request stopped: $e") }
    }

    private fun dispatch(app: HttpApplication, loop: Context, req: HttpServerRequest, body: ByteArray) {
        val response = try {
            val request = toRequest(req, body)
            if (request == null) HttpResponse(501) else runSuspend { app.handle(request) }
        } catch (e: Throwable) {
            Logger("VertxHttpAdapter").error("Adapter error: $e")
            HttpResponse(500)
        }
        write(loop, req, response)
    }

    private fun toRequest(req: HttpServerRequest, body: ByteArray): HttpRequest? {
        val method = HttpMethod.parse(req.method().name()) ?: return null
        val query = LinkedHashMap<String, MutableList<String>>()
        req.params().forEach { e -> query.getOrPut(e.key) { ArrayList() } += e.value }
        val headers = LinkedHashMap<String, MutableList<String>>()
        req.headers().forEach { e -> headers.getOrPut(e.key.lowercase()) { ArrayList() } += e.value }
        // the decoded path, as the JDK engine gives it; the raw one is the fallback when the URI does not parse
        val path = runCatching { URI(req.uri()).path }.getOrNull() ?: req.path()
        return HttpRequest(method = method, path = path, query = query, headers = headers, body = body, remoteAddress = req.remoteAddress()?.hostAddress())
    }

    private fun write(loop: Context, req: HttpServerRequest, r: HttpResponse) {
        val res = req.response()
        val stream = r.stream
        if (stream == null) {
            onLoop<Void>(loop) {
                head(res, r)
                if (r.body.isEmpty()) res.end() else res.end(Buffer.buffer(r.body))
            }
            return
        }
        onLoop<Void>(loop) { head(res, r); res.setChunked(true); null }
        var aborted = false
        try {
            stream.writeTo(object : StreamSink {
                override fun write(bytes: ByteArray) { onLoop<Void>(loop) { res.write(Buffer.buffer(bytes)) } }
                override fun flush() {}
            })
        } catch (e: InterruptedException) {
            aborted = true                                  // cancelled by stop(): the connection closes without the terminating chunk
        } catch (e: Exception) {
            Logger("VertxHttpAdapter").debug("Stream stopped: $e")      // the client went away
        } finally {
            // Queued on the event loop after the writes above, so it runs after them. It does not wait: the interrupt may already be set.
            loop.runOnContext { if (aborted) req.connection().close() else res.end() }
        }
    }

    /** The status, headers and cookies, written on the event loop. */
    private fun head(res: HttpServerResponse, r: HttpResponse) {
        res.setStatusCode(r.status)
        r.headers.forEach { (k, v) -> if (k != CONTENT_LENGTH_HINT) res.headers().add(k, v) }
        r.setCookies.forEach { res.headers().add("Set-Cookie", it) }
    }

    /**
     * Runs [block] on the request's event loop and waits for the future it returns (or for nothing, when it returns null). Vert.x response objects
     * belong to their event loop, and the virtual thread that calls this must not run the loop itself.
     */
    private fun <T> onLoop(loop: Context, block: () -> Future<T>?): T? {
        val done = Promise.promise<T?>()
        loop.runOnContext {
            try {
                val f = block()
                if (f == null) done.complete(null)
                else f.onComplete { r -> if (r.succeeded()) done.complete(r.result()) else done.fail(r.cause()) }
            } catch (e: Throwable) {
                done.fail(e)
            }
        }
        return try {
            done.future().toCompletionStage().toCompletableFuture().get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }

    private companion object {
        /** Set by the engine-independent code for a body length it already knows; not a real header. */
        const val CONTENT_LENGTH_HINT = "x-kest-content-length"

        /** How long stop waits for interrupted requests to end, after the drain deadline. Short, so the process deadline still has time for providers. */
        const val CANCEL_BUDGET_MILLIS = 500L
    }
}
