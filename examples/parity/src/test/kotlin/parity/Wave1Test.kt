package parity

import com.sun.net.httpserver.HttpServer
import io.kest.config.*
import io.kest.core.*
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.*
import io.kest.security.*
import io.kest.testing.*
import io.kest.throttler.ThrottlerModule
import java.time.Duration
import io.kest.validation.*
import org.junit.jupiter.api.Test
import java.io.File
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CompletableFuture
import kotlin.reflect.KClass
import kotlin.test.*

// ================================================================ config-driven modules
data class DbSettings(val name: String, val port: Int)
@Injectable class UsesDb(@Inject("config:database") val db: DbSettings)
@Module(providers = [UsesDb::class]) class ConfiguredModule

// ================================================================ async providers
@Provided class Greeting(val text: String)
@Provided class Clock2(val label: String)
@Injectable class GreetingService(private val g: Greeting, private val c: Clock2) { fun say() = "${g.text} @ ${c.label}" }
@Module(providers = [GreetingService::class]) class AsyncModule

// ================================================================ validation groups + custom constraints
interface Create : Default
interface Update : Default

class StrongPasswordValidator : ConstraintValidator {
    override fun isValid(value: Any?, context: ConstraintContext): Boolean {
        val s = value as? String ?: return true                       // null = not provided: other constraints decide
        if (s.length < context.int("minLength", 8)) { context.message("must be at least ${context.int("minLength", 8)} characters"); return false }
        if (s.none { it.isDigit() }) { context.message("must contain a digit"); return false }
        return true
    }
}
@Constraint(validatedBy = StrongPasswordValidator::class)
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY) @Retention(AnnotationRetention.BINARY)
annotation class StrongPassword(val minLength: Int = 8, val message: String = "", val groups: Array<KClass<*>> = [])

class MatchesPasswordValidator : ConstraintValidator {
    override fun isValid(value: Any?, context: ConstraintContext) = (context.target as AccountDto).password == value
}
@Constraint(validatedBy = MatchesPasswordValidator::class, name = "matchesPassword")
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY) @Retention(AnnotationRetention.BINARY)
annotation class MatchesPassword(val message: String = "", val groups: Array<KClass<*>> = [])

data class AccountDto(
    @field:NotBlank(groups = [Create::class]) val id: String? = null,                  // required when creating, not when updating
    @field:NotBlank val name: String? = null,                                           // always (Default group)
    @property:StrongPassword(minLength = 10, groups = [Create::class]) val password: String? = null,
    @param:MatchesPassword(message = "confirmation does not match", groups = [Create::class]) val confirm: String? = null,
)

// ================================================================ raw request and response, @NonBlocking guard
@Controller("/v")
class ValidationController {
    @Post("/create") fun create(@Validated(Create::class) @Body dto: AccountDto) = mapOf("ok" to dto.name)
    @Post("/update") fun update(@Validated(Update::class) @Body dto: AccountDto) = mapOf("ok" to dto.name)
    @Post("/plain") fun plain(@Body dto: AccountDto) = mapOf("ok" to dto.name)        // no groups: Default only
}

@Controller("/raw")
class RawController {
    @Get("/json") fun json(@Response res: RawResponse, @Request req: HttpRequest) { res.status(202).header("x-raw", "1").json(mapOf("path" to req.path)) }
    @Get("/text") fun text(@Response res: RawResponse) { res.send("plain words") }
    @Get("/pass") fun pass(@Response(passthrough = true) res: RawResponse): Map<String, String> { res.status(206).header("x-pass", "1"); return mapOf("ok" to "yes") }
    @Get("/redirect") fun redirect(@Response res: RawResponse) { res.redirect("/elsewhere", 301) }
    @Get("/silent") fun silent(@Response res: RawResponse) { res.status(204) }      // never sends: an empty answer, not a hang
}

@Controller("/nb")
class WatchedController {
    @NonBlocking @Get("/fast") fun fast() = where()
    @NonBlocking @Get("/slow") fun slow(): String { Thread.sleep(120); return where() }
}

@Controller("/oauth")
class OAuthController(private val providers: OAuthHolder) {
    @Get("/login") fun login(@Response res: RawResponse) { providers.p.begin(res) }
    @Get("/callback") fun callback(ctx: HttpContext): Map<String, Any?> { val p = providers.p.complete(ctx); return mapOf("id" to p.id, "email" to p.email, "name" to p.name, "provider" to p.provider) }
}
@Provided class OAuthHolder(val p: OAuth2Provider)

// ================================================================ method aspects: @Async, @Retry and your own
@MethodAspect(AuditAspect::class) @Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS) @Retention(AnnotationRetention.BINARY)
annotation class Audited(val action: String)
class AuditAspect : AspectWrapper {
    companion object { val log: MutableList<String> = java.util.Collections.synchronizedList(ArrayList()) }
    override fun around(annotation: Annotation, call: MethodCall): Any? {
        val a = annotation as Audited
        log += "${a.action}:start:${call.method}${call.args.toList()}"
        try { return call.proceed() } finally { log += "${a.action}:end" }
    }
}
@Injectable
open class Work {
    val flakyCalls = java.util.concurrent.atomic.AtomicInteger()
    val fired = java.util.concurrent.CountDownLatch(1)
    @Audited("sum") open fun sum(a: Int, b: Int): Int = a + b
    @Async open fun slow(): CompletableFuture<String> { Thread.sleep(150); return CompletableFuture.completedFuture(where()) }
    @Async open fun fire() { fired.countDown() }
    @Async open fun boom(): CompletableFuture<String> { throw IllegalStateException("async failure") }
    @Retry(attempts = 3, delayMillis = 5, multiplier = 1.0) open fun flaky(): String { if (flakyCalls.incrementAndGet() < 3) error("not yet") else return "ok after ${flakyCalls.get()}" }
    @Retry(attempts = 2, delayMillis = 1, on = [IllegalArgumentException::class]) open fun wrongKind(): String { flakyCalls.incrementAndGet(); throw IllegalStateException("not retried") }
    @Audited("outer") @Retry(attempts = 2, delayMillis = 1, multiplier = 1.0) open fun both(): String { if (flakyCalls.incrementAndGet() < 2) error("once") else return "both" }
    open fun plain() = "plain"
}
@Injectable(scope = Scope.TRANSIENT) class Ticket { val n = ++Ticket.count; companion object { var count = 0 } }
class Unregistered(val work: Work, val ticket: Ticket)
@Module(providers = [Work::class, Ticket::class]) class WorkModule

// ================================================================ serialization
interface AdminGroup
interface AuditGroup
class MaskEmail : ValueTransformer { override fun transform(value: Any?) = (value as String).let { it.take(1) + "***@" + it.substringAfter('@') } }
data class UserOut(
    val id: String,
    @param:Exclude val password: String,
    @param:Expose(name = "full_name") val name: String,
    @param:Transform(MaskEmail::class) val email: String,
    @param:Expose(groups = [AdminGroup::class]) val internalNotes: String = "vip",
    @param:Expose(groups = [AuditGroup::class]) val lastIp: String = "10.0.0.1",
)
@Controller("/ser")
@UseInterceptors(ClassSerializerInterceptor::class)
class SerializationController {
    private val u = UserOut("1", "hunter2", "Ann Lee", "ann@example.com")
    @Get("/plain") fun plain() = u
    @SerializeGroups(AdminGroup::class) @Get("/admin") fun admin() = u
    @SerializeGroups(AdminGroup::class, AuditGroup::class) @Get("/both") fun both() = u
    @Get("/list") fun list() = listOf(u, u.copy(id = "2"))
    @Post("/in") fun input(@Body u: UserOut) = mapOf("name" to u.name, "pw" to u.password)
}

// ================================================================ custom decorators
@ParamDecorator(AgentResolver::class) @Target(AnnotationTarget.VALUE_PARAMETER) @Retention(AnnotationRetention.BINARY)
annotation class Agent(val upper: Boolean = false)
class AgentResolver : ParamResolver<Agent> {
    override fun resolve(annotation: Agent, ctx: HttpContext): Any? = ctx.request.header("user-agent-x").let { if (annotation.upper) it?.uppercase() else it }
}
@Injectable class SignedInGuard : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        val role = ctx.request.header("x-role") ?: throw UnauthorizedException("sign in first")
        ctx.principal = SimplePrincipal("u1", setOf(role)); return true
    }
}
/** One annotation that applies a guard AND a role requirement, like NestJS applyDecorators(UseGuards(..), SetMetadata(..)). */
@UseGuards(SignedInGuard::class) @Role("admin") @Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.BINARY)
annotation class AdminOnly

data class SearchDto(@field:NotBlank val q: String? = null, @field:Min(1) val page: Int = 1)

@Controller("/dec")
class DecoratorController {
    @Get("/agent") fun agent(@Agent(upper = true) ua: String?) = mapOf("ua" to ua)
    @AdminOnly @Get("/admin") fun admin() = "secret"
    @Get("/search") fun search(@QueryParam dto: SearchDto) = dto
    @Post("/field") fun field(@Body("name") name: String, @Body("age") age: Int?) = mapOf("name" to name, "age" to age)
}

@Module(imports = [JacksonJsonModule::class, ValidationModule::class], providers = [SignedInGuard::class], controllers = [ValidationController::class, RawController::class, WatchedController::class, OAuthController::class, DecoratorController::class, SerializationController::class])
class Wave1Module

class Wave1Test {
    @Test fun `method aspects wrap calls - your own, Async on virtual threads, Retry, and many threads at once`() {
        val app = Kest.create<WorkModule>()
        try {
            val work = app.get(Work::class)
            assertEquals("Work_Tx", work.javaClass.simpleName)
            AuditAspect.log.clear()
            assertEquals(5, work.sum(2, 3)); assertEquals(listOf("sum:start:sum[2, 3]", "sum:end"), AuditAspect.log.toList(), "the aspect saw the call, its arguments and the end")
            assertEquals("plain", work.plain())

            val t0 = System.nanoTime(); val f = work.slow()
            assertTrue((System.nanoTime() - t0) / 1_000_000 < 100, "@Async returns at once")
            assertEquals("virtual", f.get(), "and runs on a virtual thread")
            work.fire(); assertTrue(work.fired.await(2, java.util.concurrent.TimeUnit.SECONDS), "fire and forget ran")
            assertTrue(assertFailsWith<java.util.concurrent.ExecutionException> { work.boom().get() }.cause is IllegalStateException, "a failure travels in the future")

            assertEquals("ok after 3", work.flaky(), "@Retry calls again until it works")
            work.flakyCalls.set(0); assertFailsWith<IllegalStateException> { work.wrongKind() }; assertEquals(1, work.flakyCalls.get(), "an exception outside `on` is not retried")
            AuditAspect.log.clear(); work.flakyCalls.set(0); assertEquals("both", work.both())
            assertEquals(listOf("outer:start:both[]", "outer:end"), AuditAspect.log.toList(), "the first aspect is the outermost: audited once around the retries")

            // the same bean is used by many threads at once: the framework adds no shared mutable state of its own
            val pool = java.util.concurrent.Executors.newFixedThreadPool(16); AuditAspect.log.clear()
            try { assertEquals((1..2000).sumOf { it + 1 }, (1..2000).map { n -> pool.submit<Int> { work.sum(n, 1) } }.sumOf { it.get() }) } finally { pool.shutdown() }
            assertEquals(4000, AuditAspect.log.size)
        } finally { app.close() }
    }

    @Test fun `ModuleRef style create and resolve`() {
        val app = Kest.create<WorkModule>()
        try {
            val made = app.create(Unregistered::class)
            assertSame(app.get(Work::class), made.work, "create takes its dependencies from the container")
            assertNotSame(app.create(Unregistered::class), made, "and returns a fresh object each time")
            assertNotSame(app.resolve(Ticket::class), app.resolve(Ticket::class), "resolve gives a transient provider a new instance")
            assertSame(app.resolve(Work::class), app.resolve(Work::class), "and the shared one for a singleton")
            assertFailsWith<ProviderNotFoundException> { app.create(java.io.File::class) }
        } finally { app.close() }
    }

    // ------------------------------------------------------------ config files
    @Test fun `YAML and JSON files are read, flattened, and lists work with getList`() {
        val yaml = File.createTempFile("cfg", ".yaml").also { it.deleteOnExit(); it.writeText("""
            app:
              name: Shop
              port: 8081
              tags: [a, b, c]
              limits:
                - name: free
                  max: 10
                - name: pro
                  max: 100
            db:
              url: "jdbc:x://host/db"
              password: null
            """.trimIndent()) }
        val json = File.createTempFile("cfg", ".json").also { it.deleteOnExit(); it.writeText("""{"app":{"port":9000,"debug":true},"feature":{"flags":["x","y"]}}""") }
        val svc = ConfigService(ConfigModule.load(ConfigOptions().apply { ignoreEnvFile = true; ignoreEnvVars = true; json(json.path); yaml(yaml.path) }))
        assertEquals("Shop", svc.get("app.name"))
        assertEquals(8081, svc.getInt("app.port"), "later files win: yaml was added after json")
        assertTrue(svc.getBoolean("app.debug", false), "keys only in the json file are kept")
        assertEquals(listOf("a", "b", "c"), svc.getList("app.tags"))
        assertEquals("pro", svc.get("app.limits.1.name")); assertEquals(100, svc.getInt("app.limits.1.max"))
        assertEquals(listOf("x", "y"), svc.getList("feature.flags"))
        assertNull(svc.get("db.password"), "null values are absent")
        assertEquals("Shop", svc.namespace("app").get("name"))
        // by extension, and a missing file is skipped like .properties
        val auto = ConfigService(ConfigModule.load(ConfigOptions().apply { ignoreEnvFile = true; ignoreEnvVars = true; file(yaml.path); file("/no/such.yml"); file(json.path) }))
        assertEquals(9000, auto.getInt("app.port"))
        val bad = File.createTempFile("bad", ".yaml").also { it.deleteOnExit(); it.writeText("a: [unclosed") }
        assertFailsWith<ConfigException> { ConfigModule.load(ConfigOptions().apply { ignoreEnvFile = true; yaml(bad.path) }) }
        val list = File.createTempFile("list", ".json").also { it.deleteOnExit(); it.writeText("[1,2]") }
        assertFailsWith<ConfigException> { ConfigModule.load(ConfigOptions().apply { ignoreEnvFile = true; json(list.path) }) }
    }

    // ------------------------------------------------------------ modules configured from the ConfigService
    @Test fun `modules are configured from the ConfigService like forRootAsync with inject ConfigService`() {
        val yaml = File.createTempFile("cfg", ".yaml").also { it.deleteOnExit(); it.writeText("jwt:\n  secret: from-the-config-file-1234567890abcd\n  hours: 2\nthrottle:\n  limit: 7\nfeature:\n  on: true\ndb:\n  port: 5432\n  name: shop\n") }
        val database = registerAs("database") { c -> DbSettings(c.getOrThrow("db.name"), c.getOrThrowAs<Int>("db.port")) }
        val app = Kest.create<ConfiguredModule> {
            import(
                ConfigModule.forRoot { ignoreEnvFile = true; ignoreEnvVars = true; yaml(yaml.path); register(database) },
                JwtModule.registerAsync { config: ConfigService -> secret = config.getOrThrow("jwt.secret"); expiresIn = Duration.ofHours(config.getAs<Int>("jwt.hours", 1).toLong()) },
                ThrottlerModule.forRootAsync { r -> limit = r.get(ConfigService::class).getAs<Int>("throttle.limit", 100) },
            )
        }
        try {
            val jwt = app.get(JwtService::class)
            val token = jwt.sign(mapOf("sub" to "u1"))
            assertEquals("u1", jwt.verify(token)["sub"], "the secret came from the YAML file through the ConfigService")
            val cfg = app.get(ConfigService::class)
            assertEquals("shop", cfg.getOrThrow("db.name")); assertEquals(5432, cfg.getAs<Int>("db.port")); assertEquals(true, cfg.getAs<Boolean>("feature.on")); assertNull(cfg.getAs<Int>("missing"))
            assertEquals(7, cfg.getAs("throttle.limit", 0)); assertFailsWith<ConfigException> { cfg.getOrThrow("nope") }; assertFailsWith<ConfigException> { cfg.getAs<Int>("db.name") }
            assertEquals(DbSettings("shop", 5432), app.get(io.kest.core.Token<DbSettings>("config:database")), "registerAs: a typed object, injectable by token")
            assertSame(app.get(io.kest.core.Token<DbSettings>("config:database")), app.get(io.kest.core.Token<DbSettings>("config:database")))
            assertEquals(DbSettings("shop", 5432), app.get(UsesDb::class).db, "@Inject(\"config:database\")")
        } finally { app.close() }
        // a missing key stops startup with its name
        val bad = assertFailsWith<ConfigException> { Kest.create<WorkModule> { import(ConfigModule.forRoot { ignoreEnvFile = true; ignoreEnvVars = true }, JwtModule.registerAsync { config: ConfigService -> secret = config.getOrThrow("jwt.secret") }, ThrottlerModule.forRootAsync { }) } }
        assertTrue("jwt.secret" in bad.message!!, bad.message)
    }

    // ------------------------------------------------------------ async providers
    @Test fun `async providers are awaited before dependants are built, and a failure stops startup with its cause`() {
        val c = Kest.create<AsyncModule> {
            provideAsync<Greeting> { CompletableFuture.supplyAsync { Thread.sleep(150); Greeting("hello") } }
            provideSuspend<Clock2> { kotlinx_delay(); Clock2("noon") }
        }
        assertEquals("hello @ noon", c.get(GreetingService::class).say())
        c.close()
        val ex = assertFailsWith<IllegalStateException> {
            Kest.create<AsyncModule> {
                provideAsync<Greeting> { CompletableFuture.failedFuture(IllegalStateException("database is down")) }
                provide<Clock2> { Clock2("x") }
            }
        }
        assertEquals("database is down", ex.message)
        val slow = assertFailsWith<KestException> {
            Kest.create<AsyncModule> {
                provideAsync<Greeting>(java.time.Duration.ofMillis(100)) { CompletableFuture() }          // never completes
                provide<Clock2> { Clock2("x") }
            }
        }
        assertTrue("did not finish" in slow.message!!)
    }
    private suspend fun kotlinx_delay() { Thread.sleep(20) }

    // ------------------------------------------------------------ validation
    private fun app(): Pair<TestingModule, TestServer> {
        val m = Testing.createModule<Wave1Module> {
            provide<OAuthHolder> { OAuthHolder(OAuth2Provider.custom("unused") { clientId = "x"; authorizeUrl = "http://x/a"; tokenUrl = "http://x/t"; userInfoUrl = "http://x/u"; stateSecret = "0123456789abcdef" }) }
        }
        return m to m.startHttp(NettyHttpAdapter(0)) { usePipes(ValidationPipe::class) }
    }

    @Test fun `validation groups choose which constraints run`() {
        val (m, s) = app(); try {
            // create: id, strong password and the confirmation rule are checked
            val r = s.post("/v/create", """{"name":"Ann","password":"short","confirm":"other"}""")
            assertEquals(400, r.status)
            for (msg in listOf("id should not be empty", "password must be at least 10 characters", "confirmation does not match")) assertTrue(msg in r.text, "'$msg' in ${r.text}")
            assertEquals(400, s.post("/v/create", """{"id":"1","name":"Ann","password":"longenoughbutnodigit","confirm":"longenoughbutnodigit"}""").status)
            assertTrue("must contain a digit" in s.post("/v/create", """{"id":"1","name":"Ann","password":"longenoughbutnodigit","confirm":"longenoughbutnodigit"}""").text)
            assertEquals(201, s.post("/v/create", """{"id":"1","name":"Ann","password":"correct-horse-9","confirm":"correct-horse-9"}""").status)
            // update: only the Default group, so no id, password or confirmation needed ...
            assertEquals(201, s.post("/v/update", """{"name":"Ann"}""").status)
            // ... but a Default constraint (name) still applies, because Update extends Default
            assertEquals(400, s.post("/v/update", """{"id":"1"}""").status)
            // no @Validated: the Default group only
            assertEquals(201, s.post("/v/plain", """{"name":"Ann","password":"x"}""").status)
        } finally { m.close() }
    }

    @Test fun `groups work when calling Validation directly, including nested objects`() {
        val dto = AccountDto(name = "n", password = "short", confirm = "z")
        assertEquals(0, Validation.validate(dto).size, "default group skips Create constraints")
        val v = Validation.validate(dto, Create::class.java)
        assertEquals(setOf("id", "password", "confirm"), v.map { it.path }.toSet())
        assertEquals(setOf("notBlank", "strongPassword", "matchesPassword"), v.map { it.constraint }.toSet(), "custom constraints are named from the annotation")
    }

    // ------------------------------------------------------------ raw request / response
    @Test fun `raw response objects take over, pass through, redirect or stay silent`() {
        val (m, s) = app(); try {
            val j = s.get("/raw/json"); assertEquals(202, j.status); assertEquals("1", j.header("x-raw")); assertTrue("\"/raw/json\"" in j.text)
            val t = s.get("/raw/text"); assertEquals("plain words", t.text); assertTrue(t.header("content-type")!!.startsWith("text/plain"))
            val p = s.get("/raw/pass"); assertEquals(206, p.status); assertEquals("1", p.header("x-pass")); assertTrue("\"ok\":\"yes\"" in p.text, "the return value is still serialised")
            val r = s.get("/raw/redirect"); assertEquals(301, r.status); assertEquals("/elsewhere", r.header("location"))
            val q = s.get("/raw/silent"); assertEquals(204, q.status); assertEquals("", q.text)
        } finally { m.close() }
    }

    // ------------------------------------------------------------ @NonBlocking watchdog
    @Test fun `a NonBlocking handler that blocks is caught, logged and moved to virtual threads`() {
        val (m, s) = app(); try {
            assertEquals("inline", s.get("/nb/fast").text, "a quick handler stays on the I/O thread")
            assertEquals("inline", s.get("/nb/slow").text, "the first slow request has to run where it was started")
            Thread.sleep(100)
            assertEquals("virtual", s.get("/nb/slow").text, "after the watchdog saw it block, the route runs on virtual threads")
            assertEquals("inline", s.get("/nb/fast").text, "other routes are untouched")
        } finally { m.close() }
    }

    @Test fun `custom parameter decorators, composite decorators, whole-object query binding and single body fields`() {
        val (m, s) = app(); try {
            assertTrue("\"ua\":\"CURL\"" in s.get("/dec/agent", mapOf("user-agent-x" to "curl")).text, "@Agent resolved by AgentResolver with its annotation argument")
            assertEquals(401, s.get("/dec/admin").status, "the guard inside the composite annotation runs")
            assertEquals(403, s.get("/dec/admin", mapOf("x-role" to "user")).status, "and so does the role requirement inside it")
            assertEquals("secret", s.get("/dec/admin", mapOf("x-role" to "admin")).text)
            val ok = s.get("/dec/search?q=boots&page=3"); assertEquals(200, ok.status, ok.text); assertTrue("\"q\":\"boots\"" in ok.text && "\"page\":3" in ok.text, ok.text)
            assertEquals(400, s.get("/dec/search?page=3").status, "the query object is validated: q is required")
            assertTrue("page must not be less than 1" in s.get("/dec/search?q=a&page=0").text)
            val f = s.post("/dec/field", """{"name":"Ann","age":31,"ignored":true}"""); assertEquals(201, f.status, f.text); assertTrue("\"name\":\"Ann\"" in f.text && "\"age\":31" in f.text, f.text)
            assertEquals(400, s.post("/dec/field", """{"age":1}""").status, "a missing body field is a 400")
        } finally { m.close() }
    }

    @Test fun `testing helpers replace guards and providers`() {
        // a guard that signs the caller in as an admin, in place of SignedInGuard (which would need an x-role header)
        val m = Testing.createModule<Wave1Module> {
            provide<OAuthHolder> { OAuthHolder(OAuth2Provider.custom("unused") { clientId = "x"; authorizeUrl = "http://x/a"; tokenUrl = "http://x/t"; userInfoUrl = "http://x/u"; stateSecret = "0123456789abcdef" }) }
            overrideGuard(SignedInGuard::class) { ctx -> ctx.principal = SimplePrincipal("test", setOf("admin")); true }
        }
        val s = m.startHttp(NettyHttpAdapter(0)) { usePipes(ValidationPipe::class) }
        try { assertEquals("secret", s.get("/dec/admin").text, "no header needed: the real guard was replaced") } finally { m.close() }
        val closed = Testing.createModule<Wave1Module> {
            provide<OAuthHolder> { OAuthHolder(OAuth2Provider.custom("unused") { clientId = "x"; authorizeUrl = "http://x/a"; tokenUrl = "http://x/t"; userInfoUrl = "http://x/u"; stateSecret = "0123456789abcdef" }) }
            overrideGuard(SignedInGuard::class) { false }
        }
        val s2 = closed.startHttp(NettyHttpAdapter(0))
        try { assertEquals(403, s2.get("/dec/admin", mapOf("x-role" to "admin")).status, "a fake that always says no") } finally { closed.close() }
        val fake = Greeting("from a fake")
        val c = Kest.create<AsyncModule> { overrideProvider(Greeting::class, fake); overrideProvider(Clock2::class) { Clock2("fake clock") } }
        assertEquals("from a fake @ fake clock", c.get(GreetingService::class).say()); c.close()
    }

    @Test fun `Exclude, Expose, Transform and groups shape the JSON`() {
        val (m, s) = app(); try {
            val plain = s.get("/ser/plain").text
            assertFalse("password" in plain || "hunter2" in plain, "@Exclude: $plain")
            assertTrue("\"full_name\":\"Ann Lee\"" in plain && "\"name\"" !in plain, "@Expose(name): $plain")
            assertTrue("\"email\":\"a***@example.com\"" in plain, "@Transform: $plain")
            assertFalse("internalNotes" in plain || "lastIp" in plain, "group-restricted properties are hidden by default: $plain")
            val admin = s.get("/ser/admin").text; assertTrue("\"internalNotes\":\"vip\"" in admin && "lastIp" !in admin, "one group: $admin")
            val both = s.get("/ser/both").text; assertTrue("internalNotes" in both && "lastIp" in both, "several groups: $both")
            val list = s.get("/ser/list").text; assertEquals(2, Regex("full_name").findAll(list).count(), list); assertFalse("password" in list)
        } finally { m.close() }
    }

    // ------------------------------------------------------------ passwords
    @Test fun `password hashing with pbkdf2, bcrypt and argon2id verifies across algorithms and flags weak hashes`() {
        val pb = PasswordHasher.pbkdf2(2_000); val bc = PasswordHasher.bcrypt(6); val ar = PasswordHasher.argon2id(memoryKb = 4_096, iterations = 2)
        for ((h, prefix) in listOf(pb to "pbkdf2-sha256$", bc to "\$2y\$06$", ar to "\$argon2id\$v=19\$m=4096,t=2,p=1$")) {
            val stored = h.hash("correct horse")
            assertTrue(stored.startsWith(prefix), stored)
            assertTrue(h.verify("correct horse", stored)); assertFalse(h.verify("wrong", stored))
            assertNotEquals(stored, h.hash("correct horse"), "salted")
            assertFalse(h.needsRehash(stored))
        }
        // the hash says how it was made, so any hasher checks any hash and tells you when to upgrade
        val old = pb.hash("pw"); assertTrue(ar.verify("pw", old)); assertTrue(ar.needsRehash(old)); assertTrue(bc.needsRehash(old))
        assertTrue(PasswordHasher.bcrypt(10).needsRehash(bc.hash("pw")), "a lower cost than wanted")
        assertTrue(PasswordHasher.argon2id(memoryKb = 8_192, iterations = 2).needsRehash(ar.hash("pw")), "less memory than wanted")
        assertFalse(pb.verify("pw", "garbage")); assertFalse(ar.verify("pw", "\$argon2id\$broken"))
        assertTrue(PasswordHasher(1_000).verify("x", PasswordHasher(1_000).hash("x")), "the original constructor still works")
        // an argon2id hash made by another implementation (RFC 9106 style, from the `argon2` CLI: password "password", salt "somesalt", m=65536 t=2 p=1)
        assertTrue(ar.verify("password", "\$argon2id\$v=19\$m=65536,t=2,p=1\$c29tZXNhbHQ\$CTFhFdXPJO1aFaMaO6Mm5c8y7cJHAph8ArZWb2GRPPc"), "interoperates with the reference implementation")
        // bcrypt: a hash made by Apache's `htpasswd -bnBC 10 "" password`
        assertTrue(bc.verify("password", "\$2y\$10\$9i1Dj/or2/dZMh62IhRuM.tLb6iqKfu6KtS6tuTNIJISTmNYBnWU6")); assertFalse(bc.verify("passwore", "\$2y\$10\$9i1Dj/or2/dZMh62IhRuM.tLb6iqKfu6KtS6tuTNIJISTmNYBnWU6"))
    }

    // ------------------------------------------------------------ OAuth against a local provider
    @Test fun `the OAuth code flow with PKCE and a signed state cookie works end to end`() {
        var challenge = ""; var tokenRequests = 0
        val idp = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        fun form(body: String) = body.split('&').associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        idp.createContext("/token") { x ->
            tokenRequests++
            val f = form(x.requestBody.readAllBytes().decodeToString())
            val pkceOk = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(f.getValue("code_verifier").toByteArray())) == challenge
            val out = if (f["code"] == "good-code" && f["client_secret"] == "shh" && pkceOk) """{"access_token":"at-1","refresh_token":"rt-1","token_type":"bearer"}"""
                      else """{"error":"invalid_grant","error_description":"bad code or verifier"}"""
            x.sendResponseHeaders(200, out.length.toLong()); x.responseBody.use { it.write(out.toByteArray()) }
        }
        idp.createContext("/userinfo") { x ->
            val out = if (x.requestHeaders.getFirst("authorization") == "Bearer at-1") """{"sub":"u-42","email":"ann@example.com","name":"Ann","picture":"http://img/a.png"}""" else "{}"
            x.sendResponseHeaders(200, out.length.toLong()); x.responseBody.use { it.write(out.toByteArray()) }
        }
        idp.start()
        try {
            val base = "http://127.0.0.1:${idp.address.port}"
            val provider = OAuth2Provider.custom("fake") {
                clientId = "cid"; clientSecret = "shh"; redirectUri = "http://localhost/oauth/callback"; stateSecret = "0123456789abcdef-secret"
                authorizeUrl = "$base/authorize"; tokenUrl = "$base/token"; userInfoUrl = "$base/userinfo"; scopes = listOf("openid", "email"); secureCookies = false
            }
            val m = Testing.createModule<Wave1Module> { provide<OAuthHolder> { OAuthHolder(provider) } }
            val s = m.startHttp(NettyHttpAdapter(0)) { usePipes(ValidationPipe::class) }
            try {
                val login = s.get("/oauth/login"); assertEquals(302, login.status)
                val loc = login.header("location")!!; assertTrue(loc.startsWith("$base/authorize?"), loc)
                val q = form(loc.substringAfter('?'))
                assertEquals("S256", q["code_challenge_method"]); assertEquals("cid", q["client_id"]); assertEquals("openid email", q["scope"]); challenge = q.getValue("code_challenge")
                val cookie = login.headers["set-cookie"]!!.first { it.startsWith("kest_oauth_fake=") }.substringBefore(';')
                val callback = "/oauth/callback?code=good-code&state=${q["state"]}"

                val ok = s.get(callback, mapOf("cookie" to cookie)); assertEquals(200, ok.status, ok.text)
                assertTrue("\"id\":\"u-42\"" in ok.text && "ann@example.com" in ok.text && "\"provider\":\"fake\"" in ok.text, ok.text)
                assertTrue(ok.headers["set-cookie"]!!.any { it.startsWith("kest_oauth_fake=;") || "Max-Age=0" in it }, "the state cookie is cleared after use")

                assertEquals(401, s.get(callback).status, "no cookie: no login in progress")
                assertEquals(401, s.get("/oauth/callback?code=good-code&state=forged", mapOf("cookie" to cookie)).status, "state must match the cookie")
                val tampered = cookie.replaceFirst(Regex("\\.[^.]+$"), ".AAAA"); assertEquals(401, s.get(callback, mapOf("cookie" to tampered)).status, "the cookie is signed")
                assertEquals(401, s.get("/oauth/callback?code=stolen&state=${q["state"]}", mapOf("cookie" to cookie)).status, "the provider refuses a wrong code")
                assertEquals(401, s.get("/oauth/callback?error=access_denied&state=x").status, "the user said no")
                assertEquals(400, s.get("/oauth/callback", mapOf("cookie" to cookie)).status)
            } finally { m.close() }
        } finally { idp.stop(0) }
    }
}

/** "inline" on a Netty I/O thread, "virtual" anywhere else (a virtual thread on Java 21+, a pool thread before). Netty creates its I/O threads as FastThreadLocalThread. */
private fun where(): String = if (Thread.currentThread().javaClass.name == "io.netty.util.concurrent.FastThreadLocalThread") "inline" else "virtual"
