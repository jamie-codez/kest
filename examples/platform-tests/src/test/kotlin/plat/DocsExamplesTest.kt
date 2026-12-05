package plat

import graphql.ExecutionResult
import graphql.execution.instrumentation.InstrumentationContext
import graphql.execution.instrumentation.InstrumentationState
import graphql.execution.instrumentation.SimpleInstrumentationContext
import graphql.execution.instrumentation.SimplePerformantInstrumentation
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters
import graphql.execution.instrumentation.tracing.TracingInstrumentation
import io.kest.apidocs.ApiBearerAuth
import io.kest.apidocs.ApiHidden
import io.kest.apidocs.useDocs
import io.kest.core.Controller
import io.kest.core.Injectable
import io.kest.core.Json
import io.kest.core.Logger
import io.kest.core.Module
import io.kest.graphql.useGraphQL
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.*
import io.kest.websocket.SubscribeMessage
import io.kest.websocket.WebSocketGateway
import io.kest.websocket.WebSocketModule
import io.kest.websocket.useWebSockets
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.util.concurrent.CompletionStage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

// ---- GraphQL: the plugin example from the docs (graphql/plugins) ----

class DocQueryTimer : SimplePerformantInstrumentation() {
    private val log = Logger("GraphQL")
    override fun beginExecution(p: InstrumentationExecutionParameters, s: InstrumentationState?): InstrumentationContext<ExecutionResult> {
        val started = System.nanoTime()
        return SimpleInstrumentationContext.whenCompleted { _, error ->
            val ms = (System.nanoTime() - started) / 1_000_000
            finished.incrementAndGet()
            log.log("query took $ms ms${if (error != null) " and failed: ${error.message}" else ""}: ${p.query.take(60)}")
        }
    }
    companion object { val finished = AtomicInteger() }
}

class DocsGraphQLTest {
    @Test fun `the plugin example runs with the query, adds tracing and the response extensions`() {
        val m = Testing.createModule<CatalogApp>()
        val s = m.startHttp(NettyHttpAdapter(0)) { useGraphQL {
            plugin(DocQueryTimer())
            plugin(TracingInstrumentation())
            responseExtensions = { _ -> mapOf("server" to "orders-1") }
        } }
        try {
            val before = DocQueryTimer.finished.get()
            val r = s.post("/graphql", Json.stringify(mapOf("query" to "{ greeting }"))).text
            assertTrue("\"greeting\":\"hello\"" in r, r)
            assertTrue("\"server\":\"orders-1\"" in r, r)
            assertTrue("tracing" in r, "graphql-java's TracingInstrumentation adds its timings to the extensions: $r")
            assertEquals(before + 1, DocQueryTimer.finished.get(), "the timer saw the query finish")
        } finally { m.close() }
    }
}

// ---- OpenAPI: the decorators example from the docs (openapi/decorators) ----

@Controller("/products") class DocProducts {
    @Get fun list(): List<String> = listOf("a")
    @ApiBearerAuth @Post fun create(): String = "created"
    @Role("ADMIN") @Delete("/{id}") fun remove(@PathParam("id") id: Long): String = "removed $id"
    @Authenticated @Get("/me") fun me(): String = "me"
    @ApiHidden @Get("/debug/{id}") fun debug(@PathParam("id") id: Long): String = "debug $id"
}

@Controller("/internal") @ApiHidden class DocInternal {
    @Get("/flush") fun flush(): String = "flushed"
}

@Module(imports = [JacksonJsonModule::class], controllers = [DocProducts::class, DocInternal::class])
class DocDecoratorsApp

class DocsDecoratorsTest {
    @Test fun `the decorators shape the OpenAPI document and hidden endpoints are left out`() {
        val m = Testing.createModule<DocDecoratorsApp>()
        val s = m.startHttp(NettyHttpAdapter(0)) { useDocs { } }
        try {
            val paths = com.fasterxml.jackson.databind.ObjectMapper().readTree(s.get("/docs/openapi.json").text)["paths"]
            assertNull(paths["/products"]["get"]["security"], "an open endpoint has no security requirement")
            assertNotNull(paths["/products"]["post"]["security"], "@ApiBearerAuth secures it")
            assertNotNull(paths["/products/{id}"]["delete"]["security"], "@Role secures it")
            assertNotNull(paths["/products/me"]["get"]["security"], "@Authenticated secures it")
            assertNull(paths["/products/debug/{id}"], "@ApiHidden on a handler leaves it out")
            assertNull(paths["/internal/flush"], "@ApiHidden on a class leaves out every handler in it")
        } finally { m.close() }
    }
}

// ---- WebSocket: the interceptor example from the docs (websockets/interceptors) ----

@Injectable class DocTokenGuard : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        val token = ctx.request.query["token"]?.firstOrNull() ?: throw UnauthorizedException("token required")
        ctx.principal = SimplePrincipal(token, if (token == "admin-token") setOf("ADMIN") else setOf("USER"))
        return true
    }
}

@Injectable class DocMessageTiming : Interceptor {
    private val log = Logger("WsTiming")
    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? {
        val started = System.nanoTime()
        try { return next.handle() }
        finally { log.debug("${ctx.handler} took ${(System.nanoTime() - started) / 1_000_000} ms") }
    }
}

@Injectable class DocMessageRateLimit : Interceptor {
    private class Window(val start: Long, var count: Int)
    private val windows = ConcurrentHashMap<String, Window>()

    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? {
        val who = ctx.principal?.id ?: "anonymous"
        val now = System.currentTimeMillis()
        val window = windows.compute(who) { _, old ->
            if (old == null || now - old.start >= 1_000) Window(now, 1) else old.also { it.count++ }
        }!!
        if (window.count > 5) throw TooManyRequestsException("slow down: 5 messages a second")
        return next.handle()
    }
}

@WebSocketGateway("/doc-chat")
@UseGuards(DocTokenGuard::class)
@UseInterceptors(DocMessageTiming::class, DocMessageRateLimit::class)
class DocChatGateway {
    @SubscribeMessage("shout") fun shout(text: String): String = text.uppercase()
}

@Module(
    imports = [JacksonJsonModule::class],
    providers = [DocTokenGuard::class, DocMessageTiming::class, DocMessageRateLimit::class],
    controllers = [DocChatGateway::class],
)
class DocWsApp

/** A plain WebSocket client: each text frame is one `{event, data}` message. */
private class DocFrames(uri: URI) {
    private val inbox = LinkedBlockingQueue<String>()
    private val buf = StringBuilder()
    private val socket: WebSocket = HttpClient.newHttpClient().newWebSocketBuilder().buildAsync(uri, object : WebSocket.Listener {
        override fun onOpen(w: WebSocket) { w.request(1) }
        override fun onText(w: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
            buf.append(data); if (last) { inbox.add(buf.toString()); buf.setLength(0) }
            w.request(1); return null
        }
    }).get(5, TimeUnit.SECONDS)
    fun send(json: String) { socket.sendText(json, true).get(5, TimeUnit.SECONDS) }
    fun next(): String = inbox.poll(5, TimeUnit.SECONDS) ?: error("no frame arrived")
    fun close() { runCatching { socket.sendClose(1000, "bye") } }
}

class DocsWebSocketTest {
    @Test fun `the interceptor example acknowledges messages and refuses the sixth in a second`() {
        val m = Testing.createModule<DocWsApp> { import(WebSocketModule.forRoot()) }
        val s = m.startHttp(NettyHttpAdapter(0)) { useWebSockets() }
        val client = DocFrames(URI("ws://127.0.0.1:${s.port}/doc-chat?token=admin-token"))
        try {
            client.send("""{"event":"shout","data":"hello"}""")
            assertEquals("""{"event":"shout","data":"HELLO"}""", client.next(), "the return value is the acknowledgement")

            repeat(5) { client.send("""{"event":"shout","data":"x"}""") }    // the 1st of these is the 2nd message: all five are counted
            val replies = (1..5).map { client.next() }
            assertEquals(4, replies.count { it == """{"event":"shout","data":"X"}""" }, replies.toString())
            assertEquals(1, replies.count { it.contains("\"exception\"") && it.contains("\"status\":429") }, replies.toString())
            assertTrue(replies.any { it.contains("slow down: 5 messages a second") }, replies.toString())
        } finally { client.close(); m.close() }
    }
}
