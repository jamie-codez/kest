package plat

import io.kest.ai.AiModule
import io.kest.ai.AiService
import io.kest.ai.FakeChatModel
import io.kest.ai.AiTool
import io.kest.core.Controller
import io.kest.core.Injectable
import io.kest.core.ErrorHooks
import io.kest.core.ProviderNotFoundException
import io.kest.core.Json
import io.kest.core.Logger
import io.kest.metrics.MetricsRegistry
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.kest.opentelemetry.Tracing
import io.kest.core.Module
import io.kest.graphql.Mutation
import io.kest.graphql.Query
import io.kest.graphql.Resolver
import io.kest.graphql.useGraphQL
import io.kest.http.Get
import io.kest.http.HttpRequest
import io.kest.http.PathParam
import io.kest.http.Post
import io.kest.http.Request
import io.kest.http.RequestContext
import io.kest.http.UnauthorizedException
import io.kest.http.jdk.JdkHttpAdapter
import io.kest.http.useRequestContext
import io.kest.json.jackson.JacksonJsonModule
import io.kest.mcp.McpModule
import io.kest.mcp.McpPrompt
import io.kest.mcp.McpResource
import io.kest.mcp.McpServer
import io.kest.mcp.McpTestClient
import io.kest.mcp.McpTool
import io.kest.http.netty.NettyHttpAdapter
import io.kest.serverless.ServerlessHttp
import io.kest.testing.Testing
import org.junit.jupiter.api.Test
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

// ---------------------------------------------------------------- FAQ: prefix, raw body, compression

@Controller("/users")
class DocUsersController {
    @Get fun list(): List<String> = listOf("ann", "bo")
    @Get("/{id}") fun one(@PathParam("id") id: String): String = "user $id"
}

@Controller("/health")
class DocHealthController {
    @Get fun up(): String = "up"
}

private const val WEBHOOK_SECRET = "whsec_test"

private fun sign(body: ByteArray): String =
    Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(WEBHOOK_SECRET.toByteArray(), "HmacSHA256")); doFinal(body) }
        .joinToString("") { "%02x".format(it) }

@Controller("/hooks")
class DocHooksController {
    @Post("/payments")
    fun hook(@Request req: HttpRequest): String {
        val given = req.header("x-signature") ?: throw UnauthorizedException("missing x-signature")
        if (!MessageDigest.isEqual(sign(req.body).toByteArray(), given.toByteArray())) throw UnauthorizedException("bad signature")
        val event = Json.parseObject(String(req.body))                    // parsed only after the check
        return "ok ${event["type"]}"
    }
}

@Controller("/big")
class DocBigController {
    @Get fun big(): String = "x".repeat(5000)
}

@Module(imports = [JacksonJsonModule::class], controllers = [DocUsersController::class, DocHealthController::class, DocHooksController::class, DocBigController::class])
class DocHttpApp

// ---------------------------------------------------------------- recipes: router module, request context, serverless

@Controller("/items") class DocAdminItems { @Get fun list(): String = "admin items" }
@Controller("/items") class DocPublicItems { @Get fun list(): String = "public items" }
@Module(controllers = [DocAdminItems::class]) class DocAdminModule
@Module(controllers = [DocPublicItems::class]) class DocPublicModule
@Module(imports = [DocAdminModule::class, DocPublicModule::class]) class DocRouterApp

@Injectable
class DocAudit {
    fun log(msg: String): String = "[${RequestContext["requestId"]}] $msg"      // no request parameter needed
}

@Controller("/orders")
class DocOrdersController(private val audit: DocAudit) {
    @Get fun list(): String = audit.log("listing orders")
}

@Module(providers = [DocAudit::class], controllers = [DocOrdersController::class]) class DocContextApp

// ---------------------------------------------------------------- AI and MCP testing

@Injectable
class DocOrderTools {
    @AiTool("find_order", "Looks an order up by its id") fun find(id: String): String = "order $id ships tomorrow"
}
@Module(providers = [DocOrderTools::class]) class DocAiApp

@Injectable
class DocInventory {
    @McpTool(name = "find_product", description = "Looks a product up by SKU", readOnly = true)
    fun findProduct(sku: String): String = if (sku == "A1") "7" else error("unknown SKU $sku")
    @McpTool(name = "explode", description = "Always fails") fun explode(): String = error("boom")
    @McpResource(uri = "inventory://low-stock", description = "Products that need restocking") fun lowStock(): String = "B2\nC3"
    @McpPrompt("restock_plan", "Drafts a restock plan") fun plan(category: String): String = "Plan a restock for $category."
}
@Module(providers = [DocInventory::class]) class DocMcpApp

// ---------------------------------------------------------------- GraphQL: field middleware and sharing models

data class DocNewProduct(val name: String, val price: Long)

@Resolver
class DocProductResolver {
    @Query fun greeting(): String = "hi"
    @Mutation fun addProduct(input: DocNewProduct): String = "added ${input.name} at ${input.price}"
}
@Module(imports = [JacksonJsonModule::class], providers = [DocProductResolver::class]) class DocGraphApp

@Resolver
class DocPriceResolver {
    @Query fun price(): String { hits.incrementAndGet(); return "9.99" }
    companion object { val hits = AtomicInteger() }
}
@Module(imports = [JacksonJsonModule::class], providers = [DocPriceResolver::class]) class DocCacheApp

// ---------------------------------------------------------------- observability: the SDK example

data class DocOrder(val id: String, val method: String)
data class DocReceipt(val id: String)
class DocCardDeclined : RuntimeException("declined")
interface DocPaymentGateway { fun charge(order: DocOrder): DocReceipt }

class DocCheckoutService(
    private val gateway: DocPaymentGateway,
    private val metrics: MetricsRegistry,
    private val tracing: Tracing,
) {
    private val log = Logger("Checkout")
    private val paid = metrics.counter("checkout_paid_total", "Orders paid", "method")
    private val failed = metrics.counter("checkout_failed_total", "Payments that failed", "reason")
    private val latency = metrics.histogram("checkout_payment_seconds", "Time to charge a card")

    fun pay(order: DocOrder): DocReceipt = tracing.span("checkout.pay") {                       // a TRACE span
        log.log("charging order ${order.id} (trace ${tracing.currentTraceId()})")               // a LOG line, with the trace id
        try {
            val receipt = latency.time { gateway.charge(order) }                                 // a METRIC: how long it took
            paid.inc(order.method)                                                               // a METRIC: one more paid order
            receipt
        } catch (e: DocCardDeclined) {
            failed.inc("declined")                                                               // expected: count it, do not report it
            throw e
        } catch (e: Exception) {
            failed.inc("error")
            ErrorHooks.report(e, "checkout", mapOf("method" to order.method))                    // unexpected: an ERROR report
            throw e
        }
    }
}

// ---------------------------------------------------------------- fundamentals: module reference

@Injectable class DocGreeter { fun hello() = "hi" }
@Module(providers = [DocGreeter::class]) class DocLookupApp

class DocNeedsGreeter(val greeter: DocGreeter) { fun greet() = greeter.hello() + "!" }     // registered by no module
class DocNeedsText(val text: String)                                                       // a String cannot come from the container

// ---------------------------------------------------------------- introduction: a first controller

@Injectable
class DocGreetingService {
    fun greet(name: String): String = "Hello, $name"
}

@Controller("/greetings")
class DocGreetingController(private val greetings: DocGreetingService) {
    @Get("/{name}") fun greet(@PathParam("name") name: String): String = greetings.greet(name)
}

@Module(providers = [DocGreetingService::class], controllers = [DocGreetingController::class])
class DocGreetingApp

class DocsBatchTest {

    @Test fun `prefix, exclusions, raw body signature check and compression`() {
        Testing.createModule<DocHttpApp>().use { m ->
            val s = m.startHttp(JdkHttpAdapter(0)) {
                setGlobalPrefix("/api", exclude = listOf("/health"))
                useCompression(minBytes = 1024)
            }
            s.get("/api/users").expectStatus(200).expectBodyContains("ann")
            s.get("/api/users/7").expectStatus(200).expectBodyContains("user 7")
            s.get("/health").expectStatus(200).expectBodyContains("up")
            assertEquals(404, s.get("/users").status)
            assertEquals("gzip", s.get("/api/big", mapOf("Accept-Encoding" to "gzip")).header("content-encoding"))

            val body = """{"type":"charge.succeeded",  "id": 7}"""       // the exact bytes that were signed
            s.post("/api/hooks/payments", body, mapOf("x-signature" to sign(body.toByteArray()))).expectStatus(201).expectBodyContains("ok charge.succeeded")
            assertEquals(401, s.post("/api/hooks/payments", body, mapOf("x-signature" to "forged")).status)
        }
    }

    @Test fun `router module serves the same controller path under two prefixes`() {
        Testing.createModule<DocRouterApp>().use { m ->
            val s = m.startHttp(JdkHttpAdapter(0)) {
                routeModule(DocAdminModule::class, "/admin")
                routeModule(DocPublicModule::class, "/public")
            }
            s.get("/admin/items").expectBodyContains("admin items")
            s.get("/public/items").expectBodyContains("public items")
        }
    }

    @Test fun `request context follows the request into services`() {
        Testing.createModule<DocContextApp>().use { m ->
            val s = m.startHttp(JdkHttpAdapter(0)) {
                useRequestContext { request -> mapOf("requestId" to (request.header("x-request-id") ?: "none")) }
            }
            s.get("/orders", mapOf("x-request-id" to "abc")).expectBodyContains("[abc] listing orders")
            s.get("/orders", mapOf("x-request-id" to "def")).expectBodyContains("[def] listing orders")
            assertEquals(null, RequestContext["requestId"])                      // outside a request the context is empty
            assertEquals("nightly", RequestContext.run(mapOf("job" to "nightly")) { RequestContext["job"] as String })
        }
    }

    @Test fun `serverless handles an HTTP API event with no socket`() {
        Testing.createModule<DocHttpApp>().use { m ->
            val lambda = ServerlessHttp(m.container)
            val reply = Json.parseObject(lambda.handle("""{"version":"2.0","rawPath":"/users/3","rawQueryString":"","headers":{},"requestContext":{"http":{"method":"GET","path":"/users/3"}},"isBase64Encoded":false}"""))
            assertEquals(200, (reply["statusCode"] as Number).toInt())
            assertTrue("user 3" in reply["body"].toString())
        }
    }

    @Test fun `AI - a scripted model drives the real tool, and the test asserts on what it saw`() {
        val model = FakeChatModel.scripted(
            FakeChatModel.call("find_order", mapOf("id" to "1042")),
            FakeChatModel.text("Order 1042 ships tomorrow."),
        )
        val module = Testing.createModule<DocAiApp> { import(AiModule.forRoot { this.model = model }) }

        val result = module.get<AiService>().agent().run("Where is order 1042?")
        assertEquals("Order 1042 ships tomorrow.", result.text)
        assertEquals(1, result.steps.first().toolCalls.size)
        assertTrue("1042" in model.requests.last().messages.joinToString { it.content })
    }

    @Test fun `AI - a model that loops is stopped by the step limit`() {
        val endless = FakeChatModel { FakeChatModel.call("find_order", mapOf("id" to "1")) }
        val module = Testing.createModule<DocAiApp> { import(AiModule.forRoot { this.model = endless }) }

        val r = module.get<AiService>().agent(maxSteps = 3).run("go")
        assertEquals("max_steps", r.stoppedBy)
        assertEquals(3, r.steps.size)
    }

    @Test fun `GraphQL - middleware wraps every resolver call, and one class is the input`() {
        val seen = CopyOnWriteArrayList<String>()
        val calls = AtomicInteger()
        val m = Testing.createModule<DocGraphApp>()
        val s = m.startHttp(NettyHttpAdapter(0)) { useGraphQL {
            middleware { env, next ->
                calls.incrementAndGet()
                seen += env.field.name
                val start = System.nanoTime()
                try { next() } finally { assertTrue(System.nanoTime() >= start) }
            }
        } }
        try {
            val added = s.post("/graphql", Json.stringify(mapOf("query" to "mutation { addProduct(input: {name: \"Lamp\", price: 5}) }"))).text
            assertTrue("added Lamp at 5" in added, added)
            assertTrue("hi" in s.post("/graphql", Json.stringify(mapOf("query" to "{ greeting }"))).text)
            assertEquals(2, calls.get())
            assertEquals(listOf("addProduct", "greeting"), seen.toList())
        } finally { m.close() }
    }

    @Test fun `GraphQL - middleware can answer from a cache without calling the resolver`() {
        val cache = ConcurrentHashMap<String, Any?>()
        val m = Testing.createModule<DocCacheApp>()
        val s = m.startHttp(NettyHttpAdapter(0)) { useGraphQL {
            middleware { env, next ->
                cache.getOrPut(env.field.name) { next() }                // the resolver runs once; later calls read the cache
            }
        } }
        try {
            repeat(3) { assertTrue("9.99" in s.post("/graphql", Json.stringify(mapOf("query" to "{ price }"))).text) }
            assertEquals(1, DocPriceResolver.hits.get())
        } finally { m.close() }
    }

    @Test fun `observability - the SDK example counts, times, traces and reports`() {
        val exporter = InMemorySpanExporter.create()
        val tracing = Tracing.create { serviceName = "checkout"; this.exporter = exporter; immediate = true }
        val registry = MetricsRegistry()
        val gateway = object : DocPaymentGateway {
            override fun charge(order: DocOrder): DocReceipt = when (order.id) {
                "declined" -> throw DocCardDeclined()
                "boom" -> error("gateway down")
                else -> DocReceipt(order.id)
            }
        }
        val service = DocCheckoutService(gateway, registry, tracing)
        val reports = CopyOnWriteArrayList<String>()
        val sink: (Throwable, String, Map<String, String>) -> Unit = { _, source, _ -> reports += source }
        ErrorHooks.add(sink)
        try {
            assertNotNull(service.pay(DocOrder("1", "card")))
            assertFailsWith<DocCardDeclined> { service.pay(DocOrder("declined", "card")) }
            assertFailsWith<IllegalStateException> { service.pay(DocOrder("boom", "card")) }
        } finally { ErrorHooks.remove(sink) }

        assertEquals(1.0, registry.counter("checkout_paid_total", "Orders paid", "method").value("card"))
        assertEquals(1.0, registry.counter("checkout_failed_total", "Payments that failed", "reason").value("declined"))
        assertEquals(1.0, registry.counter("checkout_failed_total", "Payments that failed", "reason").value("error"))
        assertEquals(listOf("checkout"), reports.toList())                     // only the unexpected failure is reported
        assertTrue(exporter.finishedSpanItems.any { it.name == "checkout.pay" })
        tracing.close()

        Tracing.create { serviceName = "orders"; otlpEndpoint = "http://127.0.0.1:4317" }.close()   // builds the OTLP exporter; no collector needed to start
    }

    @Test fun `module reference - get, getOrNull and create, and what each refuses`() {
        Testing.createModule<DocLookupApp>().use { m ->
            val c = m.container
            assertEquals("hi", c.get(DocGreeter::class).hello())
            assertNull(c.getOrNull(DocNeedsGreeter::class), "getOrNull returns null for an unregistered type")
            assertEquals("hi!", c.create(DocNeedsGreeter::class).greet(), "create builds an unregistered class from the container")
            assertFailsWith<ProviderNotFoundException> { c.create(DocNeedsText::class) }
        }
    }

    @Test fun `introduction - the first controller answers`() {
        Testing.createModule<DocGreetingApp>().use { m ->
            m.startHttp(JdkHttpAdapter(0)) { }.get("/greetings/Ada").expectBodyContains("Hello, Ada")
        }
    }

    @Test fun `MCP - tools, resources and prompts without HTTP`() {
        val module = Testing.createModule<DocMcpApp> { import(McpModule.forRoot { name = "inventory" }) }
        val mcp = McpTestClient(module.get<McpServer>())

        assertTrue(mcp.tools().map { it["name"] }.contains("find_product"))
        assertEquals("7", mcp.call("find_product", mapOf("sku" to "A1")).text)
        assertTrue(mcp.call("explode").isError)
        assertTrue("B2" in mcp.read("inventory://low-stock"))
        assertEquals("user" to "Plan a restock for tools.", mcp.prompt("restock_plan", mapOf("category" to "tools")).single())
        assertFailsWith<McpServer.McpError> { mcp.call("no_such_tool") }

        val find = mcp.tools().single { it["name"] == "find_product" }
        assertEquals(true, (find["annotations"] as Map<*, *>)["readOnlyHint"])
        assertEquals(listOf("sku"), (find["inputSchema"] as Map<*, *>)["required"])

        val s = module.startHttp(JdkHttpAdapter(0)) { useMiddleware(module.get<McpServer>().middleware("/mcp")) }
        s.post("/mcp", """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""").expectStatus(200).expectBodyContains("find_product")
    }
}
