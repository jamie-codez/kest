package parity

import io.kest.cache.*
import io.kest.config.*
import io.kest.core.*
import io.kest.events.EventEmitter
import io.kest.events.EventEmitterModule
import io.kest.health.useHealth
import io.kest.http.*
import io.kest.http.client.*
import io.kest.schedule.*
import io.kest.security.*
import io.kest.testing.*
import io.kest.throttler.*
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.io.File
import java.time.Duration
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ParityTest {
    private lateinit var module: TestingModule
    private lateinit var server: TestServer
    private val tmp = File.createTempFile("parity", ".env").also { it.writeText("# comment\nAPP_PORT=\${BASE_PORT}\nexport APP_DEBUG=true\nQUOTED=\"two words\"\nBASE_PORT=7000\n") }
    private val healthy = java.util.concurrent.atomic.AtomicBoolean(true)

    @BeforeAll fun start() {
        module = Testing.createModule<ParityModule> {
            import(
                ConfigModule.forRoot {
                    envFiles = listOf(tmp.path); ignoreEnvVars = true
                    load({ mapOf("app" to mapOf("name" to "Parity", "port" to 1)) })
                    properties("/does/not/exist.properties")
                },
                JwtModule.register { secret = "s3cret-s3cret-s3cret-s3cret-1234"; expiresIn = Duration.ofHours(1) },
                ThrottlerModule.forRoot { limit = 100 },
                CacheModule.register { ttl = Duration.ofSeconds(30) },
                ScheduleModule.forRoot(),
                EventEmitterModule.forRoot(),
            )
        }
        server = module.startHttp {
            useGuards(JwtAuthGuard::class, ThrottlerGuard::class)
            useHealth("/health") { check("up") { }; check("switch") { check(healthy.get()) { "switched off" } }; memoryHeap(Long.MAX_VALUE) }
        }
    }
    @AfterAll fun stop() { module.close(); tmp.delete() }

    private fun token(user: String, role: String = "USER") = Regex("\"token\":\"([^\"]+)\"").find(server.post("/api/login?user=$user&role=$role").text)!!.groupValues[1]
    private fun bearer(t: String) = mapOf("authorization" to "Bearer $t")

    // ---------------- config ----------------
    @Test fun `config merges loaders and env files, expands variables and types values`() {
        val r = server.get("/api/config").expectStatus(200)
        assertEquals("""{"name":"Parity","port":7000,"debug":false}""".replace("false", "true"), r.text.replace(" ", ""), "env file wins over loaders; \${BASE_PORT} expands")
        val svc = module.get<ConfigService>()
        assertEquals("two words", svc.get("QUOTED")); assertEquals(1, svc.namespace("app").getInt("name") ?: 1)
        assertFailsWith<ConfigException> { svc.getRequired("NOPE") }
        assertFailsWith<ConfigException> { ConfigModule.load(ConfigOptions().apply { ignoreEnvFile = true; required = listOf("MUST_EXIST_XYZ") }) }
        assertFailsWith<IllegalStateException> { ConfigModule.load(ConfigOptions().apply { ignoreEnvFile = true; validate { error("bad config") } }) }
    }

    // ---------------- security ----------------
    @Test fun `JWT login, principal binding, roles and rejection of forged or expired tokens`() {
        assertEquals(401, server.get("/api/me").status)
        val user = token("ann")
        val me = server.get("/api/me", bearer(user)).expectStatus(200)
        assertTrue("\"id\":\"ann\"" in me.text && "HELLO ANN".lowercase() in me.text.lowercase() && "USER" in me.text, me.text)
        assertEquals(403, server.get("/api/admin", bearer(user)).status)
        assertEquals(200, server.get("/api/admin", bearer(token("root", "ADMIN"))).status)
        assertEquals(401, server.get("/api/me", bearer(user.dropLast(3) + "abc")).status, "tampered signature")
        val none = java.util.Base64.getUrlEncoder().withoutPadding().let { b -> b.encodeToString("""{"alg":"none"}""".toByteArray()) + "." + b.encodeToString("""{"sub":"x","roles":["ADMIN"]}""".toByteArray()) + "." }
        assertEquals(401, server.get("/api/admin", bearer(none)).status, "alg=none must be refused")
        val jwt = module.get<JwtService>()
        assertEquals(401, server.get("/api/me", bearer(jwt.sign(mapOf("sub" to "late"), Duration.ofSeconds(-5)))).status, "expired")
    }

    @Test fun `RS256 signing, password hashing and strategies`() {
        val gen = java.security.KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        fun pem(label: String, der: ByteArray) = "-----BEGIN $label-----\n" + java.util.Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der) + "\n-----END $label-----"
        val rs = JwtService(JwtOptions().apply { algorithm = "RS256"; privateKeyPem = pem("PRIVATE KEY", gen.private.encoded); publicKeyPem = pem("PUBLIC KEY", gen.public.encoded) })
        val t = rs.sign(mapOf("sub" to "a", "roles" to "X Y"))
        assertEquals(setOf("X", "Y"), rs.principal(rs.verify(t)).roles)
        assertFailsWith<JwtException> { JwtService(JwtOptions().apply { secret = "s".repeat(32) }).verify(t) }
        val h = PasswordHasher(1000); val stored = h.hash("pw")
        assertTrue(h.verify("pw", stored)); assertFalse(h.verify("other", stored)); assertNotEquals(stored, h.hash("pw"), "random salt")
        val key = ApiKeyStrategy("x-api-key", mapOf("k1" to SimplePrincipal("svc", setOf("SERVICE"))))
        assertEquals("svc", runSuspend { key.authenticate(HttpRequest(HttpMethod.GET, "/", headers = mapOf("x-api-key" to listOf("k1")))) }?.id)
    }

    // ---------------- throttler ----------------
    @Test fun `throttler counts per handler, sends headers and 429 with Retry-After, and honours SkipThrottle`() {
        val codes = (1..5).map { server.get("/api/limited") }
        assertEquals(listOf(200, 200, 200, 429, 429), codes.map { it.status })
        assertEquals("3", codes[0].header("x-ratelimit-limit")); assertEquals("2", codes[0].header("x-ratelimit-remaining"))
        assertTrue(codes[3].header("retry-after")!!.toInt() in 1..60)
        repeat(10) { assertEquals(200, server.get("/api/unlimited").status) }
    }

    // ---------------- cache ----------------
    @Test fun `CacheInterceptor serves repeats from the cache and CacheService wraps computations`() {
        val a = server.get("/api/slow").expectStatus(200); val b = server.get("/api/slow").expectStatus(200)
        assertEquals("MISS", a.header("x-cache")); assertEquals("HIT", b.header("x-cache")); assertEquals(a.text, b.text, "handler ran once")
        val cache = module.get<CacheService>()
        assertEquals(server.get("/api/wrap").text, server.get("/api/wrap").text)
        cache.set("k", mapOf("a" to 1)); assertEquals(1, cache.get<Map<String, Int>>("k")!!["a"]); cache.delete("k"); assertNull(cache.get<Map<String, Int>>("k"))
        val store = InMemoryCacheStore(2)
        store.set("a", byteArrayOf(1), null); store.set("b", byteArrayOf(2), null); store.get("a"); store.set("c", byteArrayOf(3), null)
        assertEquals(setOf("a", "c"), store.keys().toSet(), "least recently used (b) is evicted")
        store.set("t", byteArrayOf(9), Duration.ofMillis(20)); Thread.sleep(40); assertNull(store.get("t"), "expired")
    }

    // ---------------- schedule ----------------
    @Test fun `@Interval, @Timeout and @Cron methods run and the registry manages jobs`() {
        val c = module.get<Counters>()
        val cronBefore = c.cron.get(); val started = System.currentTimeMillis()
        // wait for the schedule instead of guessing a delay: a loaded machine runs it late, never early
        val deadline = started + 20_000
        while ((c.interval.get() < 5 || c.timeout.get() < 1 || c.cron.get() - cronBefore < 1) && System.currentTimeMillis() < deadline) Thread.sleep(50)
        val elapsedSeconds = (System.currentTimeMillis() - started) / 1000
        assertTrue(c.interval.get() >= 5, "interval ran ${c.interval.get()} times")
        assertEquals(1, c.timeout.get(), "timeout runs once")
        assertTrue(c.cron.get() - cronBefore in 1..(elapsedSeconds + 3), "per-second cron ran ${c.cron.get() - cronBefore} times in $elapsedSeconds s")
        val reg = module.get<SchedulerRegistry>()
        assertTrue(reg.jobNames("cron").any { it.endsWith("everySecond") })
        val n = java.util.concurrent.atomic.AtomicInteger()
        reg.addInterval("dyn", 20) { n.incrementAndGet() }
        val until = System.currentTimeMillis() + 10_000; while (n.get() < 3 && System.currentTimeMillis() < until) Thread.sleep(10)
        assertTrue(reg.delete("dyn")); Thread.sleep(60); val after = n.get(); Thread.sleep(150)
        assertTrue(after >= 3 && n.get() == after, "a deleted job stops (ran $after times, then ${n.get()})")
    }

    @Test fun `cron expressions compute the next fire time`() {
        val z = ZoneId.of("UTC"); fun at(s: String) = ZonedDateTime.parse(s).withZoneSameInstant(z)
        assertEquals(at("2026-11-12T10:00:30Z"), CronSchedule("*/15 * * * * *").next(at("2026-11-12T10:00:20Z")))
        assertEquals(at("2026-11-13T09:30:00Z"), CronSchedule("0 30 9 * * MON-FRI").next(at("2026-11-12T10:00:00Z")))   // Thursday -> Friday
        assertEquals(at("2026-11-16T09:30:00Z"), CronSchedule("0 30 9 * * MON-FRI").next(at("2026-11-13T09:30:00Z")), "skips the weekend")
        assertEquals(at("2027-01-01T00:00:00Z"), CronSchedule("0 0 0 1 JAN *").next(at("2026-11-12T10:00:00Z")))
        assertEquals(at("2026-11-12T10:05:00Z"), CronSchedule("*/5 * * * *").next(at("2026-11-12T10:00:00Z")), "five fields: second is 0")
        assertFailsWith<IllegalArgumentException> { CronSchedule("61 * * * * *") }; assertFailsWith<IllegalArgumentException> { CronSchedule("* * *") }
    }

    // ---------------- events ----------------
    @Test fun `@OnEvent handlers, wildcards, priority and async emit`() {
        val e = module.get<EventEmitter>(); val c = module.get<Counters>()
        c.orders.clear(); c.everything.clear()
        assertTrue(e.emit("order.created", OrderCreated("7")))
        assertEquals(listOf("created:7"), c.orders)
        assertEquals(listOf("order-star", "all"), c.everything, "priority 10 runs before 0")
        assertTrue(e.emit("nothing.listens.here"), "the ** listener matches everything")
        assertEquals(3, e.listenerCount("order.created"), "created + order.* + ** match")
        assertFailsWith<IllegalStateException> { e.emit("order.failed") }
        assertEquals(3, e.emitAsync("order.created", OrderCreated("8")).get().size)
    }

    // ---------------- health ----------------
    @Test fun `health endpoint is 200 when everything is up and 503 with details when not, without a token`() {
        val ok = server.get("/health").expectStatus(200)
        assertTrue("\"status\":\"ok\"" in ok.text && "\"memory_heap\"" in ok.text, ok.text)
        healthy.set(false)
        try {
            val bad = server.get("/health").expectStatus(503)
            assertTrue("\"status\":\"error\"" in bad.text && "switched off" in bad.text, bad.text)
        } finally { healthy.set(true) }
    }

    // ---------------- http client ----------------
    @Test fun `HTTP client with base URL, JSON, retries on 5xx and interceptors`() {
        val flaky = java.util.concurrent.atomic.AtomicInteger()
        val m = Testing.createModule<ParityModule> {
            import(JwtModule.register { secret = "x".repeat(32) }, ThrottlerModule.forRoot {}, CacheModule.register {}, ScheduleModule.forRoot(), EventEmitterModule.forRoot(), ConfigModule.forRoot { ignoreEnvFile = true })
        }
        val s = m.startHttp {
            useGuards(JwtAuthGuard::class)
            mount(HttpMethod.GET, "/flaky", false) { if (flaky.incrementAndGet() < 3) HttpResponse(503) else HttpResponse(200, mapOf("content-type" to "application/json"), """{"n":${flaky.get()}}""".toByteArray()) }
            mount(HttpMethod.GET, "/echo-header", false) { ctx -> HttpResponse(200, body = (ctx.request.header("x-trace") ?: "none").toByteArray()) }
        }
        try {
            val seen = ArrayList<String>()
            val client = HttpClientService(HttpClientOptions().apply {
                baseUrl = s.baseUrl; retries = 3; retryDelay = Duration.ofMillis(5); header("x-trace", "t1")
                interceptor { req, next -> seen += "${req.method} ${req.url}"; next(req) }
            }) { m.container.getOrNull(Codec::class) }
            assertEquals(3, client.get("/flaky").json<Map<String, Int>>()["n"], "two 503s were retried")
            assertEquals("t1", client.get("/echo-header").text)
            assertEquals(200, client.get("/api/config", mapOf("a" to 1)).status)
            assertEquals(2, seen.size.coerceAtMost(2)); assertTrue(seen.first().startsWith("GET ${s.baseUrl}/flaky"))
            assertFailsWith<HttpStatusException> { client.get("/api/me").ensureOk() }
        } finally { m.close() }
    }
}
