package bench

import com.sun.net.httpserver.HttpServer
import io.kest.core.Controller
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.*
import io.kest.http.jdk.JdkHttpAdapter
import io.kest.http.netty.Dispatch
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.netty.bootstrap.ServerBootstrap
import io.netty.buffer.Unpooled
import io.netty.channel.*
import io.netty.channel.nio.NioIoHandler
import io.netty.channel.socket.SocketChannel
import io.netty.channel.socket.nio.NioServerSocketChannel
import io.netty.handler.codec.http.*
import java.net.InetSocketAddress
import java.util.concurrent.Executors

data class Msg(val message: String = "")
data class Item(val id: Int = 0, val name: String = "item", val tags: List<String> = listOf("a", "b"))

@Controller("/")
class BenchController {
    @Get("/plaintext") fun plaintext() = "Hello, World!"
    @Get("/json") fun json() = Msg("Hello, World!")
    @Get("/param/{id}") fun param(@Param id: Int) = Item(id)
    @Post("/echo") @HttpCode(200) fun echo(@Body item: Item): Item = item
    /** A handler that really blocks (think JDBC): 2 ms. */
    @Get("/sleep") fun sleep(): String { Thread.sleep(2); return "slept" }
}

/** The same endpoints, promised non-blocking: the Netty engine runs them on the I/O thread. */
@Controller("/nb") @NonBlocking
class NonBlockingController {
    @Get("/plaintext") fun plaintext() = "Hello, World!"
    @Get("/json") fun json() = Msg("Hello, World!")
    @Get("/param/{id}") fun param(@Param id: Int) = Item(id)
    @Post("/echo") @HttpCode(200) fun echo(@Body item: Item): Item = item
}

@Module(imports = [JacksonJsonModule::class], controllers = [BenchController::class, NonBlockingController::class])
class BenchModule

private val PLAIN = "Hello, World!".toByteArray()
private val JSON = """{"message":"Hello, World!"}""".toByteArray()
private fun item(id: String) = """{"id":$id,"name":"item","tags":["a","b"]}""".toByteArray()

/** The same endpoints written directly against Netty: the ceiling for this machine. Runs on the event loop, no framework. */
private fun rawNetty(port: Int) {
    val group = MultiThreadIoEventLoopGroup(Runtime.getRuntime().availableProcessors(), NioIoHandler.newFactory())
    ServerBootstrap().group(group).channel(NioServerSocketChannel::class.java)
        .childOption(ChannelOption.TCP_NODELAY, true)
        .childHandler(object : ChannelInitializer<SocketChannel>() {
            override fun initChannel(ch: SocketChannel) {
                ch.pipeline().addLast(HttpServerCodec(), HttpObjectAggregator(1 shl 20), object : SimpleChannelInboundHandler<FullHttpRequest>() {
                    override fun channelRead0(ctx: ChannelHandlerContext, req: FullHttpRequest) {
                        val path = req.uri().substringBefore('?')
                        val (type, body) = when {
                            path == "/plaintext" -> "text/plain; charset=utf-8" to PLAIN
                            path == "/json" -> "application/json" to JSON
                            path.startsWith("/param/") -> "application/json" to item(path.removePrefix("/param/"))
                            else -> "text/plain" to ByteArray(0)
                        }
                        val res = DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK, Unpooled.wrappedBuffer(body))
                        res.headers().set(HttpHeaderNames.CONTENT_TYPE, type).set(HttpHeaderNames.CONTENT_LENGTH, body.size)
                        ctx.writeAndFlush(res)
                    }
                })
            }
        }).bind(InetSocketAddress(port)).sync()
}

/** The same endpoints on the JDK's built-in server, written directly. */
private fun rawJdk(port: Int) {
    val s = HttpServer.create(InetSocketAddress(port), 0)
    s.executor = Executors.newVirtualThreadPerTaskExecutor()
    s.createContext("/") { ex ->
        val path = ex.requestURI.path
        val (type, body) = when {
            path == "/plaintext" -> "text/plain; charset=utf-8" to PLAIN
            path == "/json" -> "application/json" to JSON
            path.startsWith("/param/") -> "application/json" to item(path.removePrefix("/param/"))
            else -> "text/plain" to ByteArray(0)
        }
        ex.responseHeaders.add("content-type", type); ex.sendResponseHeaders(200, body.size.toLong()); ex.responseBody.use { it.write(body) }
    }
    s.start()
}

fun main(args: Array<String>) {
    val engine = args.getOrElse(0) { "kest-netty" }; val port = args.getOrElse(1) { "18090" }.toInt()
    when (engine) {
        "raw-netty" -> rawNetty(port)
        "raw-jdk" -> rawJdk(port)
        "kest-netty", "kest-netty-loop", "kest-jdk" -> {
            val app = Kest.create<BenchModule>()
            val adapter: HttpAdapter = when (engine) {
                "kest-jdk" -> JdkHttpAdapter(port)
                "kest-netty-loop" -> NettyHttpAdapter(port = port, dispatch = Dispatch.EVENT_LOOP)
                else -> NettyHttpAdapter(port = port)
            }
            app.http(adapter)
        }
        else -> error("unknown engine $engine")
    }
    println("READY $engine $port")
    Thread.currentThread().join()
}
