package plat

import io.kest.apidocs.useDocs
import io.kest.commander.*
import io.kest.core.*
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.serverless.ServerlessHttp
import io.kest.testing.*
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.util.concurrent.Executors
import kotlin.test.*

// ================================================================ request context (async local storage)
@Injectable class Audit { fun who(): String = "${RequestContext["tenant"]}/${RequestContext["requestId"]}" }
@Controller("/ctx")
class CtxController(private val audit: Audit) {
    @Get("/who") fun who(): Map<String, String> = mapOf("who" to audit.who(), "viaThread" to Executors.newVirtualThreadPerTaskExecutor().submit<String> { audit.who() }.get())
}
// ================================================================ router module
@Controller("/items") class AdminItems { @Get fun all() = "admin items" }
@Controller("/users") class AdminUsers { @Get fun all() = "admin users" }
@Controller("/items") class PublicItems { @Get fun all() = "public items" }
@Module(controllers = [AdminItems::class]) class AdminItemsModule
@Module(controllers = [AdminUsers::class]) class AdminUsersModule
@Module(controllers = [PublicItems::class]) class PublicItemsModule
@Module(imports = [AdminItemsModule::class, AdminUsersModule::class, PublicItemsModule::class, JacksonJsonModule::class], providers = [Audit::class], controllers = [CtxController::class]) class RoutesApp

// ================================================================ commander
@Injectable class Greeter { fun hello(name: String, loud: Boolean) = if (loud) "HELLO ${name.uppercase()}" else "hello $name" }
@Command("greet", "Says hello", aliases = ["hi"])
class GreetCommand(private val g: Greeter) : CommandRunner {
    override fun run(args: CommandArgs): Int { println(g.hello(args.positional.firstOrNull() ?: "world", args.flag("shout"))); return 0 }
}
@Command("sum", "Adds numbers")
class SumCommand : CommandRunner {
    override fun run(args: CommandArgs): Int { println(args.positional.sumOf { it.toInt() } + (args.int("plus") ?: 0)); if (args.flag("fail")) error("asked to fail"); return 0 }
}
@Module(providers = [Greeter::class], controllers = [GreetCommand::class, SumCommand::class]) class CliApp

// ================================================================ serverless
@Controller("/fn")
class FnController {
    @Get("/hello") fun hello(@Query(defaultValue = "world") name: String) = "hello $name"
    @Post("/echo") fun echo(@Body body: Map<String, Any?>) = mapOf("got" to body["x"])
    @Get("/cookie") fun cookie(ctx: HttpContext): String { ctx.setCookie(ResponseCookie("sid", "abc")); return ctx.request.header("cookie") ?: "none" }
    @Get("/missing") fun missing(): String = throw NotFoundException("nope")
}
@Module(imports = [JacksonJsonModule::class], controllers = [FnController::class]) class FnApp

class RuntimeExtrasTest {
    @Test fun `request context follows a request into services and the threads it starts, and never leaks between requests`() {
        val m = Testing.createModule<RoutesApp>()
        val s = m.startHttp(NettyHttpAdapter(0)) { routeModule(AdminItemsModule::class, "/a"); routeModule(AdminUsersModule::class, "/a"); useRequestContext { r -> mapOf("tenant" to (r.header("x-tenant") ?: "none"), "requestId" to (r.header("x-request-id") ?: "r0")) } }
        try {
            val a = s.get("/ctx/who", mapOf("x-tenant" to "acme", "x-request-id" to "r1")).text
            assertTrue("\"who\":\"acme/r1\"" in a && "\"viaThread\":\"acme/r1\"" in a, a)
            val pool = Executors.newFixedThreadPool(16)
            val results = (1..64).map { n -> pool.submit<String> { s.get("/ctx/who", mapOf("x-tenant" to "t$n", "x-request-id" to "id$n")).text } }.map { it.get() }; pool.shutdown()
            results.forEachIndexed { i, body -> assertTrue("\"who\":\"t${i + 1}/id${i + 1}\"" in body, "request ${i + 1} saw another request's context: $body") }
            assertFalse(RequestContext.active, "nothing leaks into the calling thread")
            assertEquals("t/1", RequestContext.run(mapOf("tenant" to "t", "requestId" to "1")) { Audit().who() }, "outside a request you can open one yourself")
            assertFailsWith<IllegalStateException> { RequestContext["x"] = 1 }
        } finally { m.close() }
    }

    @Test fun `routeModule serves a module's controllers below a path, nested, after the global prefix, and the API reference follows`() {
        val m = Testing.createModule<RoutesApp>()
        val s = m.startHttp(NettyHttpAdapter(0)) {
            setGlobalPrefix("/api")
            routeModule(AdminItemsModule::class, "/admin") { routeModule(AdminUsersModule::class, "/team") }
            useDocs()
        }
        try {
            assertEquals("admin items", s.get("/api/admin/items").expectStatus(200).text)
            assertEquals("admin users", s.get("/api/admin/team/users").expectStatus(200).text, "nested: parent path + child path")
            assertEquals("public items", s.get("/api/items").expectStatus(200).text, "a module with no route keeps its controller's own path")
            assertEquals(404, s.get("/api/users").status); assertEquals(404, s.get("/items").status, "the global prefix applies")
            val spec = s.get("/docs/spec.json").text
            assertTrue("/api/admin/items" in spec && "/api/admin/team/users" in spec && "/api/items" in spec, "the API reference shows the paths as served: $spec")
        } finally { m.close() }
    }

    @Test fun `commands are found by name or alias, parse options, report errors and print help`() {
        val app = Kest.create<CliApp>()
        try {
            fun run(vararg argv: String): Triple<Int, String, String> {
                val o = ByteArrayOutputStream(); val e = ByteArrayOutputStream(); val old = System.out; System.setOut(PrintStream(o))
                try { val code = Commander(app, PrintStream(o), PrintStream(e), "tool").run(argv.toList()); return Triple(code, o.toString().trim(), e.toString().trim()) } finally { System.setOut(old) }
            }
            assertEquals(Triple(0, "hello Ann", ""), run("greet", "Ann")); assertEquals(Triple(0, "HELLO ANN", ""), run("hi", "Ann", "--shout")); assertEquals(Triple(0, "hello world", ""), run("greet"))
            assertEquals("10", run("sum", "1", "2", "3", "--plus=4").second); assertEquals("10", run("sum", "1", "2", "3", "--plus", "4").second); assertEquals("3", run("sum", "--", "1", "2").second)
            val bad = run("sum", "1", "--plus=x"); assertEquals(2, bad.first); assertContains(bad.third, "--plus must be a whole number")
            val failed = run("sum", "1", "--fail"); assertEquals(1, failed.first); assertContains(failed.third, "asked to fail")
            val unknown = run("nope"); assertEquals(2, unknown.first); assertContains(unknown.third, "Unknown command 'nope'")
            val help = run("help"); assertEquals(0, help.first); assertTrue("greet (hi)" in help.second && "Adds numbers" in help.second && "Usage: tool" in help.second, help.second)
            assertEquals(2, run().first); assertContains(run("greet", "--help").second, "Says hello")
            val a = CommandArgs.parse(listOf("x", "-abc", "--name=Ann", "--n", "5", "y")); assertEquals(listOf("x", "y"), a.positional); assertTrue(a.flag("a") && a.flag("b") && a.flag("c")); assertEquals("Ann", a.option("name")); assertEquals(5, a.int("n"))
        } finally { app.close() }
    }

    @Test fun `API Gateway REST and HTTP API events run through the whole pipeline`() {
        val lambda = ServerlessHttp(Kest.create<FnApp>())
        fun v2(method: String, path: String, qs: String = "", body: String? = null, extra: String = "") =
            """{"version":"2.0","rawPath":"$path","rawQueryString":"$qs","headers":{"content-type":"application/json"},"requestContext":{"http":{"method":"$method","sourceIp":"1.2.3.4"}},"body":${body?.let { Json.stringify(it) } ?: "null"},"isBase64Encoded":false$extra}"""
        fun out(json: String) = Json.parseObject(json)
        val hello = out(lambda.handle(v2("GET", "/fn/hello", "name=Ann%20Lee"))); assertEquals(200L, (hello["statusCode"] as Number).toLong()); assertEquals("hello Ann Lee", hello["body"])
        val echo = out(lambda.handle(v2("POST", "/fn/echo", body = """{"x":42}"""))); assertEquals(201L, (echo["statusCode"] as Number).toLong()); assertEquals("""{"got":42}""", echo["body"])
        val ck = out(lambda.handle(v2("GET", "/fn/cookie", extra = ""","cookies":["a=1","b=2"]"""))); assertEquals("a=1; b=2", ck["body"]); assertTrue((ck["cookies"] as List<*>).single().toString().startsWith("sid=abc"), "Set-Cookie goes in the v2 cookies list")
        assertEquals(404L, (out(lambda.handle(v2("GET", "/fn/missing")))["statusCode"] as Number).toLong())
        // a REST API (v1) event
        val v1 = """{"httpMethod":"GET","path":"/fn/hello","queryStringParameters":{"name":"v1"},"multiValueQueryStringParameters":{"name":["v1"]},"headers":{"Accept":"*/*"},"body":null,"isBase64Encoded":false,"requestContext":{"identity":{"sourceIp":"9.9.9.9"}}}"""
        val r1 = out(lambda.handle(v1)); assertEquals("hello v1", r1["body"]); assertEquals(false, r1["isBase64Encoded"])
        val ck1 = out(lambda.handle(v1.replace("/fn/hello", "/fn/cookie"))); assertTrue((ck1["multiValueHeaders"] as Map<*, *>)["set-cookie"].toString().contains("sid=abc"))
        assertEquals(400L, (out(lambda.handle(v2("BREW", "/fn/hello")))["statusCode"] as Number).toLong(), "an unknown method")
    }
}
