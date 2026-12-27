package io.kest.http.netty

import io.kest.core.Threads

import io.kest.http.HttpAdapter
import io.kest.http.InlineRoute
import io.kest.http.HttpApplication
import io.kest.http.HttpMethod
import io.kest.http.HttpRequest
import io.kest.http.HttpResponse
import io.kest.http.RequestDrain
import io.kest.http.RunningServer
import io.kest.core.runSuspendCancellable
import kotlinx.coroutines.Job
import io.netty.bootstrap.ServerBootstrap
import io.netty.buffer.ByteBuf
import io.netty.channel.*
import io.netty.channel.nio.NioIoHandler
import io.netty.channel.socket.SocketChannel
import io.netty.channel.socket.nio.NioServerSocketChannel
import io.netty.handler.codec.http.*
import io.netty.handler.flush.FlushConsolidationHandler
import io.netty.handler.ssl.SslContext
import io.netty.handler.timeout.IdleStateEvent
import io.netty.handler.timeout.IdleStateHandler
import io.netty.buffer.PooledByteBufAllocator
import java.net.InetSocketAddress
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Where handler code runs. */
enum class Dispatch {
    /** One virtual thread per request. Handlers may block (JDBC, HTTP calls). Default; the safe choice. */
    VIRTUAL_THREADS,
    /** Run on the Netty event loop. Fastest for trivial handlers, but a blocking handler stalls every connection on that loop. */
    EVENT_LOOP,
}

/**
 * Netty engine. Design goals: no per-request allocation we can avoid, no blocking on I/O threads,
 * bounded memory per connection, and graceful shutdown.
 *
 * Transport is chosen at startup: epoll (Linux) > kqueue (macOS/BSD) > NIO, only if the native jar is on the classpath.
 * One request is in flight per connection (auto-read is paused until the response is written) so HTTP/1.1 pipelining
 * cannot reorder responses even when handlers run on different threads.
 *
 * Nothing here has been benchmarked yet; see docs/performance.md for how it will be measured.
 */
class NettyHttpAdapter @JvmOverloads constructor(
    private val port: Int = 8080,
    private val host: String = "0.0.0.0",
    private val ioThreads: Int = Runtime.getRuntime().availableProcessors(),
    private val maxBodyBytes: Int = 10 shl 20,
    private val idleTimeoutSeconds: Int = 60,
    private val sslContext: SslContext? = null,
    private val dispatch: Dispatch = Dispatch.VIRTUAL_THREADS,
    private val backlog: Int = 4096,
    private val shutdownQuietMillis: Long = 100,
    private val shutdownTimeoutMillis: Long = 5_000,
    private val maxWebSocketFrameBytes: Int = 1 shl 16,
    /**
     * A `@NonBlocking` handler that holds an I/O thread longer than this is demoted: a warning with the stack it was stuck in is logged,
     * and the route runs on virtual threads from then on. 0 turns the watchdog off (and the promise is then unchecked).
     */
    private val blockingThresholdMillis: Long = 10,
    /**
     * Speak HTTP/2 as well as HTTP/1.1. Over TLS the protocol is negotiated with ALPN (build the [sslContext] with [http2TlsContext] or
     * `ApplicationProtocolConfig`); without TLS, clients may start HTTP/2 directly ("prior knowledge") or upgrade from HTTP/1.1 with `Upgrade: h2c`.
     * Every HTTP/2 stream is handled exactly like an HTTP/1.1 request, so routes, guards and filters do not change. WebSocket stays on HTTP/1.1.
     */
    private val http2: Boolean = false,
) : HttpAdapter {

    private class Transport(val factory: IoHandlerFactory, val channel: Class<out io.netty.channel.ServerChannel>, val name: String)

    private fun pickTransport(): Transport {
        try {
            if (io.netty.channel.epoll.Epoll.isAvailable())
                return Transport(io.netty.channel.epoll.EpollIoHandler.newFactory(), io.netty.channel.epoll.EpollServerSocketChannel::class.java, "epoll")
        } catch (_: Throwable) { /* native jar absent or failed to load */ }
        try {
            if (io.netty.channel.kqueue.KQueue.isAvailable())
                return Transport(io.netty.channel.kqueue.KQueueIoHandler.newFactory(), io.netty.channel.kqueue.KQueueServerSocketChannel::class.java, "kqueue")
        } catch (_: Throwable) { }
        return Transport(NioIoHandler.newFactory(), NioServerSocketChannel::class.java, "nio")
    }

    /** The option that lets several processes listen on one port, which the native transports and NIO each spell differently. */
    private fun reusePort(transport: String): ChannelOption<Boolean> = when (transport) {
        "epoll" -> io.netty.channel.epoll.EpollChannelOption.SO_REUSEPORT
        "kqueue" -> io.netty.channel.kqueue.KQueueChannelOption.SO_REUSEPORT
        else -> io.netty.channel.socket.nio.NioChannelOption.of(java.net.StandardSocketOptions.SO_REUSEPORT)
    }

    override fun start(app: HttpApplication): RunningServer {
        val t = pickTransport()
        val boss = MultiThreadIoEventLoopGroup(1, t.factory)
        val workers = MultiThreadIoEventLoopGroup(ioThreads, t.factory)
        val virtual = if (dispatch == Dispatch.VIRTUAL_THREADS) Threads.executor() else null
        val watchdog = if (virtual != null && blockingThresholdMillis > 0) BlockingWatchdog(blockingThresholdMillis) else null
        val drain = RequestDrain()
        val tasks = RunningTasks()
        val handler = KestHandler(app, virtual, maxWebSocketFrameBytes, watchdog, drain, tasks)

        val server = ServerBootstrap()
            .group(boss, workers)
            .channel(t.channel)
            .option(ChannelOption.SO_BACKLOG, backlog)
            .option(ChannelOption.SO_REUSEADDR, true)
            .apply { if (io.kest.core.Cluster.isWorker) option(reusePort(t.name), true) }   // workers of one application share the port
            .childOption(ChannelOption.TCP_NODELAY, true)
            .childOption(ChannelOption.SO_KEEPALIVE, true)
            .childOption(ChannelOption.ALLOCATOR, PooledByteBufAllocator.DEFAULT)
            .childHandler(object : ChannelInitializer<SocketChannel>() {
                private fun http1(p: io.netty.channel.ChannelPipeline, codec: Boolean = true) {
                    if (codec) { p.addLast(HttpServerCodec()); p.addLast(Http10KeepAlive()) }
                    p.addLast(HttpObjectAggregator(maxBodyBytes))
                    if (idleTimeoutSeconds > 0) p.addLast(IdleStateHandler(0, 0, idleTimeoutSeconds))
                    p.addLast(FlushConsolidationHandler(256, true))
                    p.addLast(handler)
                }

                /** The handlers of one HTTP/2 stream: frames become the same HTTP objects HTTP/1.1 produces. */
                private fun streamInit() = object : ChannelInitializer<io.netty.channel.Channel>() {
                    override fun initChannel(ch: io.netty.channel.Channel) {
                        ch.pipeline().addLast(io.netty.handler.codec.http2.Http2StreamFrameToHttpObjectCodec(true), HttpObjectAggregator(maxBodyBytes), handler)
                    }
                }
                private fun frameCodec() = io.netty.handler.codec.http2.Http2FrameCodecBuilder.forServer().build()

                override fun initChannel(ch: SocketChannel) {
                    val p = ch.pipeline()
                    if (!http2) { sslContext?.let { p.addLast(it.newHandler(ch.alloc())) }; http1(p); return }
                    if (sslContext != null) {
                        // TLS: ALPN picks h2 or http/1.1
                        p.addLast(sslContext.newHandler(ch.alloc()))
                        p.addLast(object : io.netty.handler.ssl.ApplicationProtocolNegotiationHandler("http/1.1") {
                            override fun configurePipeline(ctx: io.netty.channel.ChannelHandlerContext, protocol: String) {
                                if (io.netty.handler.ssl.ApplicationProtocolNames.HTTP_2 == protocol) {
                                    ctx.pipeline().addLast(frameCodec(), io.netty.handler.codec.http2.Http2MultiplexHandler(streamInit()))
                                } else http1(ctx.pipeline())
                            }
                        })
                    } else {
                        // cleartext: HTTP/2 with prior knowledge, or an HTTP/1.1 request asking to upgrade to h2c
                        val h1 = HttpServerCodec()
                        val upgrade = io.netty.handler.codec.http.HttpServerUpgradeHandler(h1, io.netty.handler.codec.http.HttpServerUpgradeHandler.UpgradeCodecFactory { name ->
                            if (io.netty.util.AsciiString.contentEquals(io.netty.handler.codec.http2.Http2CodecUtil.HTTP_UPGRADE_PROTOCOL_NAME, name))
                                io.netty.handler.codec.http2.Http2ServerUpgradeCodec(frameCodec(), io.netty.handler.codec.http2.Http2MultiplexHandler(streamInit())) else null
                        }, maxBodyBytes)
                        p.addLast(io.netty.handler.codec.http2.CleartextHttp2ServerUpgradeHandler(h1, upgrade,
                            object : ChannelInitializer<io.netty.channel.Channel>() { override fun initChannel(c: io.netty.channel.Channel) { c.pipeline().addLast(frameCodec(), io.netty.handler.codec.http2.Http2MultiplexHandler(streamInit())) } }))
                        // anything that is not an upgrade request continues as plain HTTP/1.1
                        p.addLast(object : io.netty.channel.SimpleChannelInboundHandler<io.netty.handler.codec.http.HttpMessage>() {
                            override fun channelRead0(ctx: io.netty.channel.ChannelHandlerContext, msg: io.netty.handler.codec.http.HttpMessage) {
                                http1(ctx.pipeline(), codec = false); ctx.pipeline().remove(this)       // the cleartext handler already installed the HTTP/1.1 codec
                                ctx.fireChannelRead(io.netty.util.ReferenceCountUtil.retain(msg))
                            }
                        })
                    }
                }
            })

        val bound = try {
            server.bind(InetSocketAddress(host, port)).syncUninterruptibly().channel()
        } catch (e: Throwable) {
            // Nothing was served, so the groups are released now: their threads are not daemons, and would keep the JVM alive after the failure.
            boss.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).awaitUninterruptibly()
            workers.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).awaitUninterruptibly()
            virtual?.shutdownNow()
            watchdog?.close()
            throw e
        }
        io.kest.core.Logger("NettyHttpAdapter").log("Transport ${t.name} ioThreads=$ioThreads dispatch=$dispatch maxBody=${maxBodyBytes}B")
        return object : RunningServer {
            override val port: Int get() = (bound.localAddress() as InetSocketAddress).port
            override fun stop() {
                bound.close().syncUninterruptibly()                       // no new connections
                if (!drain.drain(shutdownTimeoutMillis)) tasks.interrupt() // the deadline passed: a stream waiting for its next event ends now
                workers.shutdownGracefully(shutdownQuietMillis, shutdownTimeoutMillis, TimeUnit.MILLISECONDS).syncUninterruptibly()
                boss.shutdownGracefully(0, shutdownTimeoutMillis, TimeUnit.MILLISECONDS).syncUninterruptibly()
                // Every task on the executor, WebSocket workers included, is waited for, but only within the budget.
                virtual?.let { it.shutdown(); it.awaitTermination(CANCEL_BUDGET_MILLIS, TimeUnit.MILLISECONDS) }
                watchdog?.close()
            }
        }
    }
}

/** How long [NettyHttpAdapter] stop waits for interrupted requests to end, after the drain deadline. Short, so the process deadline still has time for providers. */
private const val CANCEL_BUDGET_MILLIS = 500L

/**
 * The threads answering requests on the virtual executor. A stream can wait in application code between events, so stop must be able to
 * interrupt them, and must not wait for them without a bound.
 */
internal class RunningTasks {
    private val threads = java.util.concurrent.ConcurrentHashMap.newKeySet<Thread>()

    /** Runs [block] on the current thread, which is registered while it runs. */
    fun run(block: Runnable) {
        val thread = Thread.currentThread()
        threads += thread
        try { block.run() } finally { threads -= thread }
    }

    fun interrupt() { threads.forEach { it.interrupt() } }
}

/** Request view that copies header strings out of Netty so it stays valid after the buffer is released. */
internal class NettyRequest(
    method: HttpMethod, path: String, query: Map<String, List<String>>,
    private val names: Array<String>, private val values: Array<String>, body: ByteArray, remote: String?,
) : HttpRequest(method, path, query, emptyMap(), body, remote) {
    override fun header(name: String): String? {
        val n = name.lowercase()
        for (i in names.indices) if (names[i] == n) return values[i]
        return null
    }
    override val headers: Map<String, List<String>> by lazy {
        val m = LinkedHashMap<String, MutableList<String>>()
        for (i in names.indices) m.getOrPut(names[i]) { ArrayList(1) } += values[i]
        m
    }
}

/** What one client connection is doing: the request running now and the pipelined ones waiting behind it. */
private class Connection {
    val lock = Any()
    var busy = false
    var running: Job? = null                                  // the coroutine of the request running now; a disconnect cancels it
    val waiting = ArrayDeque<KestHandler.Pending>()
    /**
     * Set when a response that closes the connection starts: a 400, a refusal, or a request that asked for `Connection: close`. That response is the
     * last one on the connection. Requests queued behind it are dropped, and nothing that arrives afterwards is run, so no write is committed
     * for a client that will never read it.
     */
    var closing = false
}

private val CONNECTION: io.netty.util.AttributeKey<Connection> = io.netty.util.AttributeKey.valueOf("kest.connection")
private const val MAX_WAITING_REQUESTS = 16

@ChannelHandler.Sharable
internal class KestHandler(
    private val app: HttpApplication,
    private val virtual: java.util.concurrent.ExecutorService?,
    private val maxWsFrame: Int = 1 shl 16,
    private val watchdog: BlockingWatchdog? = null,
    /** Every request is counted here until its response is written, so the server can stop after the ones in flight, refusals included. */
    private val drain: RequestDrain,
    /** The threads answering requests on the virtual executor, so that stop can cancel them. */
    private val tasks: RunningTasks = RunningTasks(),
) : SimpleChannelInboundHandler<FullHttpRequest>() {

    override fun channelRead0(ctx: ChannelHandlerContext, req: FullHttpRequest) {
        if (isClosing(ctx)) return                     // a response that closes the connection came first: nothing after it is answered
        if (!req.decoderResult().isSuccess) { reply(ctx, 400, keepAlive = false); return }
        if (app.hasWebSockets && req.headers().contains(HttpHeaderNames.UPGRADE, HttpHeaderValues.WEBSOCKET, true)) {
            val path = QueryStringDecoder(req.uri()).path()
            val ws = app.webSocketHandler(path)
            if (ws != null) { upgrade(ctx, req, ws); return }
        }
        val keepAlive = HttpUtil.isKeepAlive(req)
        val method = HttpMethod.parse(req.method().name())
        if (method == null) { reply(ctx, 501, keepAlive); return }

        // Copy everything we need now: the aggregated request is released when this method returns. Decoding comes before the request is
        // counted: a malformed URL (a bad percent escape, say) is a 400 through the counted reply, and never leaves a count behind.
        val request = try {
            val decoder = QueryStringDecoder(req.uri())
            val h = req.headers()
            val names = Array(h.size()) { "" }; val values = Array(h.size()) { "" }
            var i = 0
            for (e in h) { names[i] = e.key.lowercase(); values[i] = e.value; i++ }
            val bodyBuf: ByteBuf = req.content()
            val body = if (bodyBuf.readableBytes() == 0) EMPTY else ByteArray(bodyBuf.readableBytes()).also { bodyBuf.readBytes(it) }
            NettyRequest(method, decoder.path(), decoder.parameters(), names, values, body, (ctx.channel().remoteAddress() as? InetSocketAddress)?.address?.hostAddress)
        } catch (e: Exception) {
            reply(ctx, 400, keepAlive = false)
            return
        }

        // Every request is counted by the drain until its response is written. While stopping it is refused (503, then the connection
        // closes), and still queued behind the ones before it on this connection, so the refusal cannot overtake an earlier response.
        val admitted = drain.enter()
        val inline = try {
            if (virtual == null || !admitted) null else app.inlineRoute(request)
        } catch (e: Throwable) {
            drain.exit()                                 // counted, but never queued: released here, or stop would wait for it
            throw e
        }
        enqueue(ctx, Pending(request, if (admitted) keepAlive else false, inline, counted = true, fixed = if (admitted) null else HttpResponse(503)))
    }

    /**
     * A protocol reply (400 for an undecodable request, 501 for an unknown method) to a request that never runs. It is counted by the drain like
     * any request, so stop waits for it, and it is queued behind the responses before it on the connection.
     */
    private fun reply(ctx: ChannelHandlerContext, status: Int, keepAlive: Boolean) {
        drain.enter()                                  // counted; the status is the protocol's, even while stopping
        enqueue(ctx, Pending(null, keepAlive, null, counted = true, fixed = HttpResponse(status)))
    }

    /**
     * One request in a connection's queue. [counted] requests are held in the drain until their response is written. A [fixed] response
     * (a refusal, a 400 or a 501) is written in the request's place, in order, and never runs the application.
     */
    class Pending(val request: HttpRequest?, val keepAlive: Boolean, val inline: InlineRoute?, val counted: Boolean, val fixed: HttpResponse? = null)

    /** Runs [p] now, or after the requests before it on this connection: one request runs at a time, so pipelined responses keep their order. */
    private fun enqueue(ctx: ChannelHandlerContext, p: Pending) {
        // Reads stay on while a request runs, so the adapter sees the client leave and cancels the request.
        val connection = connectionOf(ctx)
        val start = synchronized(connection.lock) {
            when {
                connection.closing -> { if (p.counted) drain.exit(); false }     // counted, but the connection is closing: never run
                !connection.busy -> { connection.busy = true; true }
                connection.waiting.size >= MAX_WAITING_REQUESTS -> { if (p.counted) drain.exit(); ctx.close(); false }
                else -> { connection.waiting.addLast(p); false }
            }
        }
        if (start) dispatch(ctx, p)
    }

    private fun isClosing(ctx: ChannelHandlerContext): Boolean {
        val connection = connectionOf(ctx)
        return synchronized(connection.lock) { connection.closing }
    }

    private fun dispatch(ctx: ChannelHandlerContext, p: Pending) {
        // A response that closes the connection is the last one: whatever is queued behind it will not run (see Connection.closing).
        if (!p.keepAlive) { val connection = connectionOf(ctx); synchronized(connection.lock) { connection.closing = true } }
        val work = Runnable {
            var written: ChannelFuture? = null
            try {
                if (ctx.channel().isActive) {
                    val fixed = p.fixed
                    val inline = p.inline
                    written = when {
                        fixed != null -> respond(ctx, fixed, p.keepAlive)
                        inline != null && watchdog != null -> {        // an @NonBlocking route runs on the I/O thread, under a watchdog
                            val slot = watchdog.enter(inline); try { run(ctx, p.request!!, p.keepAlive) } finally { slot.leave() }
                        }
                        else -> run(ctx, p.request!!, p.keepAlive)
                    }
                }
            } finally {
                if (p.counted) releaseWhenWritten(written)
                finished(ctx)
            }
        }
        if (virtual == null || p.inline != null) work.run() else virtual.execute { tasks.run(work) }
    }

    /**
     * Stop waits for the drain, and a request counts until its response has been written, not only until it was handed to Netty:
     * a body the client reads slowly is still being written after the handler returned. Without a write (the client left first), it is released now.
     */
    private fun releaseWhenWritten(written: ChannelFuture?) {
        if (written == null) drain.exit() else written.addListener { drain.exit() }
    }

    /** Starts the next request waiting on this connection, if any. */
    private fun finished(ctx: ChannelHandlerContext) {
        val connection = connectionOf(ctx)
        val (next, dropped) = synchronized(connection.lock) {
            if (connection.closing) {
                // The response that closed the connection is done: what is still queued behind it is dropped, not run.
                val rest = connection.waiting.toList()
                connection.waiting.clear()
                connection.busy = false
                null to rest
            } else {
                connection.waiting.removeFirstOrNull().also { if (it == null) connection.busy = false } to emptyList()
            }
        }
        dropped.forEach { if (it.counted) drain.exit() }      // counted, but never going to run
        if (next != null) dispatch(ctx, next)
    }

    override fun channelInactive(ctx: ChannelHandlerContext) {
        // The client is gone: drop what is waiting and cancel what is running.
        val connection = connectionOf(ctx)
        val (running, dropped) = synchronized(connection.lock) {
            val countedWaiting = connection.waiting.count { it.counted }
            connection.waiting.clear()
            connection.running to countedWaiting
        }
        repeat(dropped) { drain.exit() }                  // counted, but never going to run
        running?.cancel()
        super.channelInactive(ctx)
    }

    private fun connectionOf(ctx: ChannelHandlerContext): Connection =
        ctx.channel().attr(CONNECTION).get() ?: Connection().also { ctx.channel().attr(CONNECTION).set(it) }

    /** Answers one request. Returns the future of the final write, or null when nothing was written (the client left). */
    private fun run(ctx: ChannelHandlerContext, request: HttpRequest, keepAlive: Boolean): ChannelFuture? {
        // The request runs as a coroutine that is cancelled if the client goes away before it is answered.
        val job = Job()
        val connection = connectionOf(ctx)
        synchronized(connection.lock) { connection.running = job }
        val response = try {
            runSuspendCancellable(job) { app.handle(request) }
        } catch (e: Throwable) {
            if (job.isCancelled || !ctx.channel().isActive) return null
            io.kest.core.Logger("NettyHttpAdapter").error("adapter error: $e")
            HttpResponse(500)
        } finally {
            synchronized(connection.lock) { connection.running = null }
        }
        return respond(ctx, response, keepAlive)
    }


    /** Completes the WebSocket handshake and hands the connection to [handler]. Messages of one connection run in order on a virtual thread. */
    private fun upgrade(ctx: ChannelHandlerContext, req: FullHttpRequest, handler: io.kest.http.WebSocketHandler) {
        val host = req.headers().get(HttpHeaderNames.HOST) ?: "localhost"
        val factory = io.netty.handler.codec.http.websocketx.WebSocketServerHandshakerFactory("ws://$host${QueryStringDecoder(req.uri()).path()}", req.headers().get("sec-websocket-protocol"), true, maxWsFrame)   // accept whatever sub-protocol the client asks for (graphql-transport-ws...), as the handler decides
        val handshaker = factory.newHandshaker(req)
        if (handshaker == null) { io.netty.handler.codec.http.websocketx.WebSocketServerHandshakerFactory.sendUnsupportedVersionResponse(ctx.channel()); return }
        val decoder = QueryStringDecoder(req.uri())
        val h = req.headers(); val names = Array(h.size()) { "" }; val values = Array(h.size()) { "" }
        var i = 0; for (e in h) { names[i] = e.key.lowercase(); values[i] = e.value; i++ }
        val handshake = NettyRequest(HttpMethod.GET, decoder.path(), decoder.parameters(), names, values, EMPTY, (ctx.channel().remoteAddress() as? InetSocketAddress)?.address?.hostAddress)
        val frames = WsFrames(handler, handshaker, handshake, virtual)
        handshaker.handshake(ctx.channel(), req).addListener { f ->
            if (f.isSuccess) {
                ctx.pipeline().remove(IdleStateHandler::class.java)          // sockets sit idle by design
                ctx.pipeline().replace(this, "kest-ws", frames)
                frames.opened(ctx)
            }
        }
    }

    /** Writes a streamed body chunk by chunk. Needs a thread that may block, so it is only used with virtual-thread dispatch. */
    private fun respondStream(ctx: ChannelHandlerContext, r: HttpResponse, keepAlive: Boolean): ChannelFuture {
        val stream = r.stream!!
        val length = r.headers["x-kest-content-length"]?.toLongOrNull()
        val head = DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.valueOf(r.status))
        val hs = head.headers()
        r.headers.forEach { (k, v) -> if (k != "x-kest-content-length") hs.add(k, v) }
        r.setCookies.forEach { hs.add(HttpHeaderNames.SET_COOKIE, it) }
        if (length != null) hs.set(HttpHeaderNames.CONTENT_LENGTH, length) else HttpUtil.setTransferEncodingChunked(head, true)
        hs.set(HttpHeaderNames.DATE, Dates.now())
        if (!keepAlive) hs.set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE)
        ctx.writeAndFlush(head)
        var ok = true
        var aborted = false
        try {
            stream.writeTo(object : io.kest.http.StreamSink {
                override fun write(bytes: ByteArray) {
                    if (!ctx.channel().isActive) throw java.io.IOException("client disconnected")
                    val f = ctx.writeAndFlush(DefaultHttpContent(io.netty.buffer.Unpooled.wrappedBuffer(bytes)))
                    f.awaitUninterruptibly()
                    if (!f.isSuccess) throw java.io.IOException("client disconnected", f.cause())
                }
                override fun flush() { ctx.flush() }
            })
        } catch (e: java.io.IOException) { ok = false }
        catch (e: InterruptedException) { aborted = true }   // cancelled by stop()
        catch (e: Throwable) { ok = false; io.kest.core.Logger("NettyHttpAdapter").error("streaming handler failed: $e") }
        // An aborted stream closes the connection WITHOUT the terminating chunk, so the client sees a truncated body, never a complete one.
        if (aborted) return ctx.close()
        val last = ctx.writeAndFlush(LastHttpContent.EMPTY_LAST_CONTENT)
        if (!keepAlive || !ok) last.addListener(ChannelFutureListener.CLOSE)
        else last.addListener { ctx.channel().config().isAutoRead = true; ctx.read() }
        return last
    }

    private fun respond(ctx: ChannelHandlerContext, r: HttpResponse, keepAlive: Boolean): ChannelFuture {
        if (r.stream != null) {
            if (virtual != null && !ctx.executor().inEventLoop()) return respondStream(ctx, r, keepAlive)
            // On the event loop we must not block: buffer the whole stream instead.
            val buf = java.io.ByteArrayOutputStream()
            r.stream!!.writeTo(object : io.kest.http.StreamSink { override fun write(bytes: ByteArray) { buf.write(bytes) }; override fun flush() {} })
            return respond(ctx, HttpResponse(r.status, r.headers.filterKeys { it != "x-kest-content-length" }, buf.toByteArray(), r.setCookies), keepAlive)
        }
        val bodyAllowed = r.status != 204 && r.status != 304 && r.status >= 200
        val content = if (r.body.isNotEmpty() && bodyAllowed) ctx.alloc().directBuffer(r.body.size).writeBytes(r.body)
                      else io.netty.buffer.Unpooled.EMPTY_BUFFER
        val res = DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.valueOf(r.status), content, false)
        val hs = res.headers()
        r.headers.forEach { (k, v) -> hs.add(k, v) }
        r.setCookies.forEach { hs.add(HttpHeaderNames.SET_COOKIE, it) }
        if (bodyAllowed) hs.set(HttpHeaderNames.CONTENT_LENGTH, r.body.size)
        hs.set(HttpHeaderNames.DATE, Dates.now())
        if (!keepAlive) hs.set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE)
        val f = ctx.writeAndFlush(res)
        if (!keepAlive) f.addListener(ChannelFutureListener.CLOSE)
        else f.addListener { ctx.channel().config().isAutoRead = true; ctx.read() }
        return f
    }

    override fun userEventTriggered(ctx: ChannelHandlerContext, evt: Any) {
        if (evt is IdleStateEvent) ctx.close() else super.userEventTriggered(ctx, evt)
    }

    override fun exceptionCaught(ctx: ChannelHandlerContext, cause: Throwable) {
        // Resets and aborted connections are normal under load; don't spam the log.
        if (cause !is java.io.IOException) io.kest.core.Logger("NettyHttpAdapter").error("netty error: $cause")
        ctx.close()
    }

    private companion object { val EMPTY = ByteArray(0) }
}

/** One WebSocket connection: frames in, [io.kest.http.WebSocketHandler] calls out (in order, on a virtual thread). */
internal class WsFrames(
    private val handler: io.kest.http.WebSocketHandler,
    private val handshaker: io.netty.handler.codec.http.websocketx.WebSocketServerHandshaker,
    private val handshake: HttpRequest,
    private val virtual: java.util.concurrent.ExecutorService?,
) : SimpleChannelInboundHandler<io.netty.handler.codec.http.websocketx.WebSocketFrame>() {
    private val queue = java.util.concurrent.LinkedBlockingQueue<Any>()
    private val END = Any()
    @Volatile private var channel: Channel? = null

    private val session = object : io.kest.http.WebSocketSession {
        override val id: String = java.util.UUID.randomUUID().toString()
        override val handshake: HttpRequest get() = this@WsFrames.handshake
        override val isOpen: Boolean get() = channel?.isActive == true
        override fun send(text: String) { channel?.takeIf { it.isActive }?.writeAndFlush(io.netty.handler.codec.http.websocketx.TextWebSocketFrame(text)) }
        override fun close(code: Int, reason: String) { channel?.let { handshaker.close(it, io.netty.handler.codec.http.websocketx.CloseWebSocketFrame(code, reason)) } }
    }

    fun opened(ctx: ChannelHandlerContext) {
        channel = ctx.channel()
        val worker = Runnable {
            try {
                handler.onOpen(session)
                while (true) { val m = queue.take(); if (m === END) break; try { handler.onMessage(session, m as String) } catch (e: Throwable) { System.err.println("[kest] websocket handler failed: $e") } }
            } catch (e: Throwable) { io.kest.core.Logger("NettyHttpAdapter").error("websocket error: $e") }
            finally { try { handler.onClose(session) } catch (e: Throwable) { } }
        }
        if (virtual != null) virtual.execute(worker) else Threads.start(block = worker)
    }

    override fun channelRead0(ctx: ChannelHandlerContext, frame: io.netty.handler.codec.http.websocketx.WebSocketFrame) {
        when (frame) {
            is io.netty.handler.codec.http.websocketx.TextWebSocketFrame -> queue.add(frame.text())
            is io.netty.handler.codec.http.websocketx.PingWebSocketFrame -> ctx.writeAndFlush(io.netty.handler.codec.http.websocketx.PongWebSocketFrame(frame.content().retain()))
            is io.netty.handler.codec.http.websocketx.CloseWebSocketFrame -> { handshaker.close(ctx.channel(), frame.retain()) }
            else -> {}
        }
    }

    override fun channelInactive(ctx: ChannelHandlerContext) { queue.add(END); super.channelInactive(ctx) }
    override fun exceptionCaught(ctx: ChannelHandlerContext, cause: Throwable) { ctx.close() }
}

/** The Date header changes once a second; format it once, not per response. */
internal object Dates {
    private val fmt = DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).withZone(ZoneOffset.UTC)
    @Volatile private var sec = 0L
    @Volatile private var text = ""
    fun now(): String {
        val s = System.currentTimeMillis() / 1000
        if (s != sec) { text = fmt.format(java.time.Instant.ofEpochSecond(s)); sec = s }
        return text
    }
}

/** A TLS context for [NettyHttpAdapter] that offers HTTP/2 and HTTP/1.1 through ALPN. */
fun http2TlsContext(certChain: java.io.File, privateKey: java.io.File): SslContext = io.netty.handler.ssl.SslContextBuilder.forServer(certChain, privateKey)
    .sslProvider(io.netty.handler.ssl.SslProvider.JDK)
    .applicationProtocolConfig(io.netty.handler.ssl.ApplicationProtocolConfig(io.netty.handler.ssl.ApplicationProtocolConfig.Protocol.ALPN,
        io.netty.handler.ssl.ApplicationProtocolConfig.SelectorFailureBehavior.NO_ADVERTISE, io.netty.handler.ssl.ApplicationProtocolConfig.SelectedListenerFailureBehavior.ACCEPT,
        io.netty.handler.ssl.ApplicationProtocolNames.HTTP_2, io.netty.handler.ssl.ApplicationProtocolNames.HTTP_1_1))
    .build()
/**
 * An HTTP/1.0 client keeps its connection open only if the response says `Connection: keep-alive` (RFC 7230, appendix A.1.2).
 * Our responses are always HTTP/1.1, so this handler adds that header when the request being answered asked for it. Without it,
 * `ab -k` and other 1.0 clients wait for a close that never comes.
 */
internal class Http10KeepAlive : io.netty.channel.ChannelDuplexHandler() {
    private var wantsKeepAlive = false
    override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
        if (msg is io.netty.handler.codec.http.HttpRequest) wantsKeepAlive = msg.protocolVersion() == HttpVersion.HTTP_1_0 && HttpUtil.isKeepAlive(msg)
        ctx.fireChannelRead(msg)
    }
    override fun write(ctx: ChannelHandlerContext, msg: Any, promise: io.netty.channel.ChannelPromise) {
        if (msg is io.netty.handler.codec.http.HttpResponse && wantsKeepAlive && HttpUtil.isKeepAlive(msg)) {
            msg.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.KEEP_ALIVE)
        }
        ctx.write(msg, promise)
    }
}
