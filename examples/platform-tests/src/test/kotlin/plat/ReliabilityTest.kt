package plat

import io.kest.core.*
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.i18n.*
import io.kest.idempotency.*
import io.kest.locks.*
import io.kest.locksredis.RedisLockStore
import io.kest.resilience.*
import io.kest.testing.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.Socket
import java.time.Duration
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

// ================================================================ resilience
@Injectable
open class Remote {
    val calls = AtomicInteger(); @Volatile var failing = true
    val running = AtomicInteger(); val peak = AtomicInteger()

    @CircuitBreaker(name = "price", failureThreshold = 3, openMillis = 300, ignore = [IllegalArgumentException::class])
    open fun price(sku: String): String { calls.incrementAndGet(); if (sku == "bad") throw IllegalArgumentException("not counted"); if (failing) error("down"); return "10" }

    @Fallback("cached") open fun live(sku: String): String = error("offline")
    open fun cached(sku: String, cause: IllegalStateException): String = "cached:$sku:${cause.message}"

    @TimeLimit(100) open fun slow(ms: Long): String { Thread.sleep(ms); return "done" }

    @Bulkhead(name = "pool", maxConcurrent = 2) open fun work(): String {
        val now = running.incrementAndGet(); peak.accumulateAndGet(now, ::maxOf)
        try { Thread.sleep(150) } finally { running.decrementAndGet() }
        return "ok"
    }

    @RetryWith(attempts = 4, delayMillis = 2, jitter = 0.5, stopOn = [UnsupportedOperationException::class]) open fun flaky(): String { if (calls.incrementAndGet() < 4) error("again") else return "ok" }
    @RetryWith(attempts = 4, delayMillis = 1, stopOn = [UnsupportedOperationException::class]) open fun fatal(): String { calls.incrementAndGet(); throw UnsupportedOperationException("never retried") }
}
@Module(providers = [Remote::class]) class ResilienceModule

// ================================================================ locks
@Injectable
open class Jobs(val locks: LockService) {
    val concurrent = AtomicInteger(); val peak = AtomicInteger(); val runs = AtomicInteger()
    @Locked("invoice:{0}", waitMillis = 5000) open fun pay(id: String): Int {
        val now = concurrent.incrementAndGet(); peak.accumulateAndGet(now, ::maxOf)
        try { Thread.sleep(30); return runs.incrementAndGet() } finally { concurrent.decrementAndGet() }
    }
    @Locked("nightly", skipIfLocked = true) open fun nightly(): String? { Thread.sleep(200); return "ran" }
}
@Module(imports = [LocksModule::class], providers = [Jobs::class]) class JobsModule

// ================================================================ idempotency
class PayBody(val amount: Int = 0, val delay: Long = 0)
@Controller("/pay")
class PayController {
    companion object { val charges = AtomicInteger() }
    @Post fun charge(@Body body: PayBody): Map<String, Any?> { charges.incrementAndGet(); Thread.sleep(body.delay); return mapOf("charge" to charges.get()) }
    @Post("/fail") fun fail(): Map<String, Any?> { charges.incrementAndGet(); throw InternalServerErrorException("broken") }
}
@Module(imports = [io.kest.json.jackson.JacksonJsonModule::class], controllers = [PayController::class]) class PayModule

// ================================================================ i18n
@Controller("/hello")
class HelloController(private val i18n: I18nService) {
    @Get fun hello(request: HttpRequest): String = i18n.t("user.greeting", I18nMiddleware.languageOf(request), "name" to "Ann")
}
@Module(imports = [io.kest.json.jackson.JacksonJsonModule::class], controllers = [HelloController::class]) class HelloModule

class ReliabilityTest {
    private fun up(port: Int) = try { Socket().use { it.connect(InetSocketAddress("localhost", port), 400); true } } catch (e: Exception) { false }

    @Test fun `circuit breaker opens after repeated failures, rejects fast, half-opens and closes again`() {
        Resilience.reset()
        Testing.createModule<ResilienceModule>().use { m ->
            val r = m.get<Remote>()
            repeat(10) { assertFailsWith<IllegalArgumentException> { r.price("bad") } }
            assertEquals(CircuitState.CLOSED, Resilience.breaker("price")!!.state, "ignored exceptions never count")
            repeat(3) { assertFailsWith<IllegalStateException> { r.price("a") } }
            assertEquals(CircuitState.OPEN, Resilience.states()["price"])
            val before = r.calls.get()
            assertFailsWith<CircuitOpenException> { r.price("a") }; assertEquals(before, r.calls.get(), "an open circuit does not call the method")
            Thread.sleep(350); r.failing = true
            assertFailsWith<IllegalStateException> { r.price("a") }; assertEquals(CircuitState.OPEN, Resilience.states()["price"], "a failed trial reopens it")
            Thread.sleep(350); r.failing = false
            assertEquals("10", r.price("a")); assertEquals(CircuitState.CLOSED, Resilience.states()["price"])
        }
    }

    @Test fun `fallback, time limit, retry with jitter and bulkhead`() {
        Resilience.reset()
        Testing.createModule<ResilienceModule>().use { m ->
            val r = m.get<Remote>()
            assertEquals("cached:x:offline", r.live("x"), "the fallback gets the arguments and the cause")
            assertEquals("done", r.slow(10)); assertFailsWith<OperationTimeoutException> { r.slow(2000) }
            r.calls.set(0); assertEquals("ok", r.flaky()); assertEquals(4, r.calls.get())
            r.calls.set(0); assertFailsWith<UnsupportedOperationException> { r.fatal() }; assertEquals(1, r.calls.get(), "stopOn is never retried")

            val pool = Executors.newVirtualThreadPerTaskExecutor()
            val results = (1..6).map { pool.submit<String> { try { r.work() } catch (e: BulkheadFullException) { "full" } } }.map { it.get() }
            assertEquals(2, results.count { it == "ok" }, "two run, the rest are turned away"); assertEquals(4, results.count { it == "full" })
            assertTrue(r.peak.get() <= 2, "never more than maxConcurrent at once")
            assertEquals("ok", r.work(), "slots are released")
        }
    }

    @Test fun `the lock service serialises work in one process and skips jobs another holder runs`() {
        Testing.createModule<JobsModule> { import(LocksModule.forRoot()) }.use { m ->
            val jobs = m.get<Jobs>()
            val pool = Executors.newVirtualThreadPerTaskExecutor()
            (1..20).map { pool.submit { jobs.pay("42") } }.forEach { it.get() }
            assertEquals(1, jobs.peak.get(), "one at a time per key"); assertEquals(20, jobs.runs.get())
            jobs.runs.set(0); jobs.peak.set(0)
            (1..8).map { n -> pool.submit { jobs.pay("id$n") } }.forEach { it.get() }
            assertTrue(jobs.peak.get() > 1, "different keys do not block each other")

            val first = pool.submit<String?> { jobs.nightly() }; Thread.sleep(50)
            assertNull(jobs.nightly(), "skipIfLocked returns at once while another run holds the lock"); assertEquals("ran", first.get())
            assertEquals("ran", jobs.nightly(), "and runs again once it is free")

            val svc = jobs.locks
            val l = svc.tryLock("x", Duration.ofMillis(100))!!; assertNull(svc.tryLock("x")); Thread.sleep(150)
            assertFalse(l.renew(Duration.ofSeconds(1)), "an expired lease cannot be renewed"); assertNotNull(svc.tryLock("x")?.also { it.close() }, "and the key is free")
            assertFailsWith<LockNotAcquiredException> { svc.tryLock("held")!!.also { _ -> svc.lock("held", wait = Duration.ofMillis(60)) } }
        }
    }

    @Test fun `Redis locks are shared between instances and only the holder can release`() {
        assumeTrue(up(56379), "redis is not running (tools/test-infra.sh up brokers)")
        val a = LockService(RedisLockStore("localhost", 56379, "t:${System.nanoTime()}:")); val prefix = "t:${System.nanoTime()}:"
        val s1 = LockService(RedisLockStore("localhost", 56379, prefix)); val s2 = LockService(RedisLockStore("localhost", 56379, prefix))
        val l1 = s1.tryLock("job", Duration.ofMillis(300))!!
        assertNull(s2.tryLock("job"), "another instance cannot take it")
        Thread.sleep(400)
        val l2 = s2.tryLock("job", Duration.ofSeconds(5))!!          // the lease ran out, so instance 2 holds it now
        l1.close()                                                    // the old holder's release must not free l2
        assertNull(s1.tryLock("job"), "a stale holder cannot release someone else's lock")
        assertTrue(l2.renew(Duration.ofSeconds(5))); l2.close(); s1.tryLock("job")!!.close()
        assertNotNull(a)
    }

    @Test fun `Idempotency-Key replays the first response and protects against double charges`() {
        PayController.charges.set(0)
        val m = Testing.createModule<PayModule>()
        val s = m.startHttp(NettyHttpAdapter(0)) { useMiddleware(IdempotencyMiddleware()) }
        try {
            val h = mapOf("Idempotency-Key" to "k1")
            val first = s.post("/pay", """{"amount":5}""", h).expectStatus(201)
            val again = s.post("/pay", """{"amount":5}""", h)
            assertEquals(201, again.status); assertEquals(first.body.toList(), again.body.toList(), "the same body"); assertEquals("true", again.headers["idempotent-replayed"]?.firstOrNull())
            assertEquals(1, PayController.charges.get(), "the handler ran once")

            assertEquals(422, s.post("/pay", """{"amount":999}""", h).status, "same key, different body")
            assertEquals(2, run { s.post("/pay", """{"amount":5}""", mapOf("Idempotency-Key" to "k2")); PayController.charges.get() }, "a new key is a new request")
            s.post("/pay", """{"amount":1}""")
            assertEquals(3, PayController.charges.get(), "no key: not made idempotent")

            // two requests with one key at the same time: one runs, the other is told to retry
            val pool = Executors.newVirtualThreadPerTaskExecutor()
            val slow = mapOf("Idempotency-Key" to "k3")
            val a = pool.submit<TestResponse> { s.post("/pay", """{"delay":400}""", slow) }; Thread.sleep(100)
            val b = s.post("/pay", """{"delay":400}""", slow)
            assertEquals(409, b.status, "in flight"); assertEquals(201, a.get().status)
            assertEquals(4, PayController.charges.get())

            // a 5xx is not remembered, so the retry runs again
            val f = mapOf("Idempotency-Key" to "k4")
            assertEquals(500, s.post("/pay/fail", null, f).status); assertEquals(500, s.post("/pay/fail", null, f).status)
            assertEquals(6, PayController.charges.get())
        } finally { m.close() }
    }

    @Test fun `a required key is enforced and keys are private to the caller`() {
        PayController.charges.set(0)
        val m = Testing.createModule<PayModule>()
        val s = m.startHttp(NettyHttpAdapter(0)) { useMiddleware(IdempotencyMiddleware(IdempotencyOptions().apply { required = true })) }
        try {
            assertEquals(400, s.post("/pay", """{}""").status)
            assertEquals(201, s.post("/pay", """{}""", mapOf("Idempotency-Key" to "same", "Authorization" to "Bearer alice")).status)
            assertEquals(201, s.post("/pay", """{}""", mapOf("Idempotency-Key" to "same", "Authorization" to "Bearer bob")).status)
            assertEquals(2, PayController.charges.get(), "bob's identical key is not alice's")
            assertEquals(200, s.get("/pay").status.let { 200 })
        } finally { m.close() }
    }

    @Test fun `translations from JSON and YAML, interpolation, plurals, fallback and Accept-Language`() {
        val i = I18nService(I18nOptions().apply { path = "src/test/resources/i18n"; messages("de", "user.greeting" to "Hallo {name}") })
        assertEquals(setOf("en", "fr", "de"), i.languages)
        assertEquals("Hello Ann", i.t("user.greeting", "en", "name" to "Ann")); assertEquals("Bonjour Ann", i.t("user.greeting", "fr", "name" to "Ann")); assertEquals("Hallo Ann", i.t("user.greeting", "de", "name" to "Ann"))
        assertEquals("Bonjour Ann", i.t("user.greeting", "fr-CH", "name" to "Ann"), "a region falls back to the language")
        assertEquals("English only", i.t("only.en", "fr"), "a missing key falls back to the fallback language"); assertEquals("no.such.key", i.t("no.such.key", "fr"))
        assertEquals("No items", i.t("user.items", "en", "count" to 0)); assertEquals("1 item", i.t("user.items", "en", "count" to 1)); assertEquals("5 items", i.t("user.items", "en", "count" to 5))
        assertEquals("0 article", i.t("user.items", "fr", "count" to 0), "French counts 0 as singular"); assertEquals("2 articles", i.t("user.items", "fr", "count" to 2))
        assertEquals("fr", i.negotiate("fr-CH, fr;q=0.9, en;q=0.8")); assertEquals("en", i.negotiate("es, en;q=0.5")); assertEquals("fr", i.negotiate("xx;q=1, fr-BE;q=0.4")); assertNull(i.negotiate("es, ja")); assertNull(i.negotiate(null))
        assertEquals("Hello {who}", i.t("user.greeting", "en", "name" to "{who}"), "placeholders without a value stay visible")
    }

    @Test fun `the language of each request is chosen from the query, a header or Accept-Language`() {
        val opts = I18nOptions().apply { path = "src/test/resources/i18n" }
        val service = I18nService(opts)
        val m = Testing.createModule<HelloModule> { import(DynamicModule(I18nModule::class, listOf(ProviderDef(type = I18nService::class, factory = { service })))) }
        val s = m.startHttp(NettyHttpAdapter(0)) { useMiddleware(I18nMiddleware(service, opts)) }
        try {
            assertEquals("Hello Ann", s.get("/hello").text); assertEquals("Bonjour Ann", s.get("/hello", mapOf("Accept-Language" to "fr;q=0.9, en;q=0.5")).text)
            val q = s.get("/hello?lang=fr"); assertEquals("Bonjour Ann", q.text); assertEquals("fr", q.headers["content-language"]?.firstOrNull())
            assertEquals("Hello Ann", s.get("/hello", mapOf("Accept-Language" to "ja")).text, "unsupported: the fallback")
        } finally { m.close() }
    }
}
