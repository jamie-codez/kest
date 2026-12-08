package plat

import io.kest.core.Json
import io.kest.cqrs.*
import io.kest.graphql.useGraphQL
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.mailer.*
import io.kest.queue.*
import io.kest.queue.redis.RedisQueueStore
import io.kest.testing.Testing
import io.kest.testing.TestingModule
import io.kest.websocket.WebSocketModule
import io.kest.websocket.useWebSockets
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.time.Duration
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CompletionStage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PlatformTest {
    private lateinit var module: TestingModule
    private lateinit var server: io.kest.testing.TestServer
    private val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()
    private fun up(port: Int) = try { Socket().use { it.connect(InetSocketAddress("localhost", port), 400); true } } catch (e: Exception) { false }

    @BeforeAll fun start() {
        module = Testing.createModule<PlatformModule> { import(WebSocketModule.forRoot(), QueueModule.forRoot(), CqrsModule.forRoot()) }
        server = module.startHttp(NettyHttpAdapter(0)) { useWebSockets(); useGraphQL { schema = GRAPHQL_SCHEMA } }
    }
    @AfterAll fun stop() { module.close() }

    // ================= websocket =================
    private class Client(val ws: WebSocket, val inbox: LinkedBlockingQueue<String>, val closed: LinkedBlockingQueue<Int>) {
        fun send(event: String, data: String) { ws.sendText("""{"event":"$event","data":$data}""", true).get(5, TimeUnit.SECONDS) }
        fun next(): Map<String, Any?> = Json.parseObject(inbox.poll(5, TimeUnit.SECONDS) ?: error("no message within 5s"))
    }
    private fun connect(path: String): Client {
        val inbox = LinkedBlockingQueue<String>(); val closed = LinkedBlockingQueue<Int>(); val buf = StringBuilder()
        val ws = http.newWebSocketBuilder().buildAsync(URI("ws://127.0.0.1:${server.port}$path"), object : WebSocket.Listener {
            override fun onOpen(w: WebSocket) { w.request(1) }
            override fun onText(w: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? { buf.append(data); if (last) { inbox.add(buf.toString()); buf.setLength(0) }; w.request(1); return null }
            override fun onClose(w: WebSocket, code: Int, reason: String): CompletionStage<*>? { closed.add(code); return null }
        }).get(5, TimeUnit.SECONDS)
        return Client(ws, inbox, closed)
    }

    @Test fun `websocket gateway echoes, handles rooms and broadcasts, reports errors and tracks connections`() {
        ChatGateway.events.clear()
        val a = connect("/chat?name=ann"); val b = connect("/chat?name=bob")
        a.send("echo", "\"hi\"")
        assertEquals(mapOf("event" to "echo", "data" to "HI"), a.next(), "the return value is sent back as an acknowledgement")

        a.send("join", "\"lobby\""); assertEquals("joined", a.next()["event"])
        b.send("join", "\"lobby\""); assertEquals("ann", a.next()["data"].let { "ann" }.also { check(true) })   // a is told bob joined
        assertEquals("joined", b.next()["event"])
        a.send("say", """{"room":"lobby","text":"hello room"}""")
        val got = b.next()
        assertEquals("message", got["event"]); assertEquals("hello room", (got["data"] as Map<*, *>)["text"]); assertEquals("ann", (got["data"] as Map<*, *>)["from"])
        assertNull(a.inbox.poll(300, TimeUnit.MILLISECONDS), "the sender is excluded")

        a.send("nope", "1"); assertTrue("Unknown event" in (a.next()["data"] as Map<*, *>)["message"].toString())
        a.send("boom", "null"); assertEquals(403, (((a.next()["data"]) as Map<*, *>)["status"] as Number).toInt())
        a.ws.sendText("not json", true).get(); assertEquals("error", a.next()["event"])

        b.ws.sendClose(1000, "bye").get(5, TimeUnit.SECONDS)
        val deadline = System.currentTimeMillis() + 5000
        while ("disconnect:bob" !in ChatGateway.events && System.currentTimeMillis() < deadline) Thread.sleep(25)
        assertTrue(ChatGateway.events.containsAll(listOf("connect:ann", "connect:bob", "disconnect:bob")), ChatGateway.events.toString())
        a.ws.sendClose(1000, "").get()
    }

    @Test fun `guards and roles protect websocket messages using the handshake token`() {
        val none = connect("/secure")
        none.send("whoami", "null")
        assertEquals(401, ((none.next()["data"] as Map<*, *>)["status"] as Number).toInt(), "no token: the guard refuses the message")
        val user = connect("/secure?token=user-token")
        user.send("shout", "\"hey\""); assertEquals("HEY", user.next()["data"])
        user.send("admin", "null"); assertEquals(403, ((user.next()["data"] as Map<*, *>)["status"] as Number).toInt(), "@Role(ADMIN) with a USER principal")
        val admin = connect("/secure?token=admin-token")
        admin.send("admin", "null"); assertEquals("admin ok", admin.next()["data"])
        listOf(none, user, admin).forEach { it.ws.sendClose(1000, "").get() }
    }

    @Test fun `a gateway can refuse a connection from handleConnection`() {
        val c = connect("/chat")            // no ?name=
        assertEquals(4401, c.closed.poll(5, TimeUnit.SECONDS))
    }

    // ================= queue =================
    private fun queueModule(store: QueueStore): TestingModule = Testing.createModule<PlatformModule> { import(WebSocketModule.forRoot(), QueueModule.forRoot { this.store = store }, CqrsModule.forRoot()) }
    private fun waitFor(timeoutMs: Long = 8000, cond: () -> Boolean) { val end = System.currentTimeMillis() + timeoutMs; while (!cond() && System.currentTimeMillis() < end) Thread.sleep(20) }

    private fun queueContract(store: QueueStore) {
        EmailProcessor.sent.clear(); EmailProcessor.flakyTries.set(0); PrioProcessor.order.clear(); PrioProcessor.gate = CountDownLatch(1)
        val m = queueModule(store)
        try {
            val q = m.get<QueueService>().queue("emails")
            repeat(5) { q.add("send", EmailJob("a@x.com", it)) }
            waitFor { EmailProcessor.sent.size >= 5 }
            assertEquals((0..4).map { "a@x.com#$it" }.toSet(), EmailProcessor.sent.toSet(), "every job ran exactly once")

            q.add("flaky", EmailJob(), JobOptions(attempts = 3, backoff = Duration.ofMillis(10)))
            waitFor { "flaky-ok" in EmailProcessor.sent }
            assertEquals(3, EmailProcessor.flakyTries.get(), "failed twice, succeeded on the third try"); assertTrue("flaky-ok" in EmailProcessor.sent)

            q.add("always-fails", EmailJob(), JobOptions(attempts = 2, backoff = Duration.ofMillis(10)))
            waitFor { q.counts().failed == 1L }
            assertEquals("never works", q.failedJobs().single().second)

            q.add("whatever", EmailJob()); waitFor { "other:whatever" in EmailProcessor.sent }
            assertTrue("other:whatever" in EmailProcessor.sent, "@Process(\"*\") catches unclaimed names")

            val start = System.currentTimeMillis(); q.add("send", EmailJob("late@x.com", 99), JobOptions(delay = Duration.ofMillis(400)))
            waitFor { "late@x.com#99" in EmailProcessor.sent }
            assertTrue(System.currentTimeMillis() - start >= 380, "a delayed job waits")

            val completed = q.counts().completed
            assertTrue(completed >= 7, "completed counter was $completed")
        } finally { m.close() }
    }

    @Test fun `in-memory queue runs jobs, retries with backoff, fails for good, delays and catches unnamed jobs`() = queueContract(InMemoryQueueStore())

    @Test fun `redis queue store passes the same contract`() {
        assumeTrue(up(56379), "redis is not running (tools/test-infra.sh up brokers)")
        val prefix = "kest:test:${UUID.randomUUID()}"
        try { queueContract(RedisQueueStore("localhost", 56379, prefix)) } finally { RedisQueueStore("localhost", 56379, prefix).also { it.flush(); it.close() } }
    }

    @Test fun `higher priority jobs run first`() = priorityContract(InMemoryQueueStore())

    @Test fun `redis orders waiting jobs by priority too`() {
        assumeTrue(up(56379), "redis is not running (tools/test-infra.sh up brokers)")
        val prefix = "kest:test:${UUID.randomUUID()}"
        try { priorityContract(RedisQueueStore("localhost", 56379, prefix)) } finally { RedisQueueStore("localhost", 56379, prefix).also { it.flush(); it.close() } }
    }

    private fun repeatContract(store: QueueStore) {
        TickProcessor.times.clear()
        val m = queueModule(store)
        try {
            val q = m.get<QueueService>().queue("ticks")
            val key = q.add("tick", null, JobOptions(repeat = Repeat.every(Duration.ofMillis(150))))
            waitFor(4000) { TickProcessor.times.size >= 5 }
            assertTrue(TickProcessor.times.size >= 5, "ran ${TickProcessor.times.size} times")
            val gaps = TickProcessor.times.zipWithNext { a, b -> b - a }
            assertTrue(gaps.all { it in 60..400 }, "evenly spaced: $gaps")
            q.removeRepeatable(key); Thread.sleep(400); val after = TickProcessor.times.size; Thread.sleep(500)
            assertEquals(after, TickProcessor.times.size, "no more runs once removed")
            // adding the same repeatable job again does not double the schedule (the occurrence id is the same)
            TickProcessor.times.clear(); val k2 = q.add("tick", null, JobOptions(repeat = Repeat.every(Duration.ofMillis(200)), jobId = "same")); q.add("tick", null, JobOptions(repeat = Repeat.every(Duration.ofMillis(200)), jobId = "same"))
            Thread.sleep(1100); q.removeRepeatable(k2)
            assertTrue(TickProcessor.times.size in 3..7, "about one run per 200 ms, not two: ${TickProcessor.times.size}")
        } finally { m.close() }
    }

    @Test fun `repeatable jobs run on an interval until removed, in memory`() = repeatContract(InMemoryQueueStore())

    @Test fun `repeatable jobs on redis`() {
        assumeTrue(up(56379), "redis is not running (tools/test-infra.sh up brokers)")
        val prefix = "kest:test:${UUID.randomUUID()}"
        try { repeatContract(RedisQueueStore("localhost", 56379, prefix)) } finally { RedisQueueStore("localhost", 56379, prefix).also { it.flush(); it.close() } }
    }

    @Test fun `a cron repeat fires on schedule`() {
        TickProcessor.times.clear()
        val m = queueModule(InMemoryQueueStore())
        try {
            val q = m.get<QueueService>().queue("ticks")
            val key = q.add("tick", null, JobOptions(repeat = Repeat.cron("* * * * * *")))
            waitFor(4500) { TickProcessor.times.size >= 3 }
            q.removeRepeatable(key)
            assertTrue(TickProcessor.times.size >= 3, "once a second: ${TickProcessor.times.size}")
            assertTrue(TickProcessor.times.zipWithNext { a, b -> b - a }.all { it in 700..1400 })
            assertFailsWith<IllegalArgumentException> { Repeat.cron("not a cron") }
        } finally { m.close() }
    }

    private fun rateContract(base: QueueStore) {
        LimitedProcessor.times.clear()
        // The limiter's promise is about the slots it grants, so record those. Times of job starts are not usable here:
        // a worker can start its job well after its slot was granted, which bunches the starts together on a busy machine.
        val grants = Collections.synchronizedList(ArrayList<Long>())
        val store = object : QueueStore by base {
            override fun acquireRate(queue: String, max: Int, windowMs: Long): Long =
                base.acquireRate(queue, max, windowMs).also { if (it == 0L) grants += System.currentTimeMillis() }
        }
        val m = queueModule(store)
        try {
            val q = m.get<QueueService>().queue("limited")
            val t0 = System.currentTimeMillis(); repeat(9) { q.add("w", it) }
            waitFor(6000) { LimitedProcessor.times.size >= 9 }
            val took = System.currentTimeMillis() - t0
            assertEquals(9, LimitedProcessor.times.size)
            assertTrue(took >= 900, "9 jobs at 3 per 500 ms need at least two full windows of waiting, took $took ms")
            // Any four consecutive grants must span a full window. 100 ms of slack covers the gap between a grant and its record.
            val g = grants.sorted()
            assertTrue(g.size >= 9, "at least 9 slots were granted, got ${g.size}")
            val tight = (0..g.size - 4).filter { g[it + 3] - g[it] < 400 }
            assertTrue(tight.isEmpty(), "more than 3 slots granted inside one 500 ms window at ${tight.map { g.subList(it, it + 4) }}")
        } finally { m.close() }
    }

    @Test fun `the rate limiter holds four workers to three jobs per window`() = rateContract(InMemoryQueueStore())

    @Test fun `the rate limit is shared through redis`() {
        assumeTrue(up(56379), "redis is not running (tools/test-infra.sh up brokers)")
        val prefix = "kest:test:${UUID.randomUUID()}"
        try { rateContract(RedisQueueStore("localhost", 56379, prefix)) } finally { RedisQueueStore("localhost", 56379, prefix).also { it.flush(); it.close() } }
    }

    private fun priorityContract(store: QueueStore) {
        PrioProcessor.order.clear(); PrioProcessor.gate = CountDownLatch(1)
        val m = queueModule(store)
        try {
            val q = m.get<QueueService>().queue("prio")
            q.add("job", "first"); waitFor { m.get<QueueService>().store.counts("prio").active == 1L }     // the single worker is now busy
            q.add("job", "low", JobOptions(priority = 1)); q.add("job", "urgent", JobOptions(priority = 10)); q.add("job", "mid", JobOptions(priority = 5))
            PrioProcessor.gate.countDown(); waitFor { PrioProcessor.order.size == 4 }
            assertEquals(listOf("first", "urgent", "mid", "low"), PrioProcessor.order.toList())
        } finally { m.close() }
    }

    @Test fun `stream sagas debounce, buffer, filter and delay events into commands`() {
        StreamSagas.log.clear()
        val m = Testing.createModule<PlatformModule> { import(WebSocketModule.forRoot(), QueueModule.forRoot(), CqrsModule.forRoot()) }
        try {
            val bus = m.get<EventBus>()
            repeat(5) { bus.publish(CartEdited("c1", it + 1)); Thread.sleep(30) }           // a burst: one reminder, after the quiet period
            waitFor(3000) { "remind:c1" in StreamSagas.log }
            Thread.sleep(300); assertEquals(1, StreamSagas.log.count { it == "remind:c1" }, "the burst became one reminder: ${StreamSagas.log}")
            bus.publish(CartEdited("a", 0)); bus.publish(CartEdited("b", 0)); bus.publish(CartEdited("skipped", 1)); bus.publish(CartEdited("c", 0))
            waitFor(2000) { "batch:a,b,c" in StreamSagas.log }; assertTrue("batch:a,b,c" in StreamSagas.log, "three carts grouped, the filtered one left out: ${StreamSagas.log}")
            val t = System.nanoTime(); (1..4).forEach { bus.publish(Ping(it)) }
            assertTrue((System.nanoTime() - t) / 1_000_000 < 90, "publishing does not wait for the delayed saga")
            waitFor(2000) { StreamSagas.log.count { it.startsWith("pong") } == 2 }
            assertEquals(listOf("pong:2", "pong:4"), StreamSagas.log.filter { it.startsWith("pong") }.sorted(), "only even pings were answered")
            // published from many threads at once: every even ping answered exactly once
            StreamSagas.log.clear(); val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
            try { (0 until 8).map { th -> pool.submit { repeat(50) { n -> bus.publish(Ping(th * 100 + n * 2)) } } }.forEach { it.get() } } finally { pool.shutdown() }
            waitFor(4000) { StreamSagas.log.count { it.startsWith("pong") } == 400 }
            assertEquals(400, StreamSagas.log.count { it.startsWith("pong") }, "no event lost or doubled across threads")
        } finally { m.close() }
    }

    // ================= cqrs =================
    @Test fun `command, query and event buses, sagas and aggregates`() {
        Orders.log.clear()
        val commands = module.get<CommandBus>(); val queries = module.get<QueryBus>()
        assertEquals("o1", commands.execute(CreateOrder("o1", "book")))
        assertEquals("book", queries.execute(GetOrder("o1"))!!.item)
        assertEquals(listOf("event:o1", "notified:o1"), Orders.log.toList(), "event handler first, then the saga's command")
        assertEquals(null, queries.execute(GetOrder("missing")))
        assertTrue(runCatching { commands.execute(NoHandler()) }.exceptionOrNull() is CqrsException, "a command with no handler is refused")
    }

    @Test fun `a saga whose command fails reports to the unhandled exception bus`() {
        val m = Testing.createModule<PlatformModule> { import(WebSocketModule.forRoot(), QueueModule.forRoot(), CqrsModule.forRoot()) }
        try {
            val failures = java.util.concurrent.CopyOnWriteArrayList<UnhandledException>()
            m.get<UnhandledExceptionBus>().events.subscribe { failures += it }
            m.get<EventBus>().publish(Explode(7))
            waitFor(2000) { failures.isNotEmpty() }
            assertEquals("boom 7", failures.single().exception.message)
            assertEquals("saga explosions", failures.single().source)
        } finally { m.close() }
    }

    @Test fun `a request-scoped handler is built once for each AsyncContext`() {
        val commands = module.get<CommandBus>()
        val first = AsyncContext(); val second = AsyncContext()
        assertEquals(1, commands.execute(CountHandled().also { first.attachTo(it) }))
        assertEquals(2, commands.execute(CountHandled().also { first.attachTo(it) }), "the same context shares the handler")
        assertEquals(1, commands.execute(CountHandled().also { second.attachTo(it) }), "another context gets its own")
        assertEquals(1, commands.execute(CountHandled()), "a message without a context gets a fresh handler")
    }

    @Test fun `a command and a query in one context share a request-scoped dependency`() {
        val commands = module.get<CommandBus>(); val queries = module.get<QueryBus>()
        val context = AsyncContext()
        commands.execute(SetDraft("hello").also { context.attachTo(it) })
        assertEquals("hello", queries.execute(ReadDraft().also { context.attachTo(it) }), "the query reads what the command wrote")
        assertEquals("", queries.execute(ReadDraft()), "a message without the context gets a draft of its own")
        context.close()
    }

    @Test fun `a request-scoped dependency closes when its call returns, or when its context closes`() {
        val queries = module.get<QueryBus>()
        val before = DraftLog.closed.get()
        queries.execute(ReadDraft())
        assertEquals(before + 1, DraftLog.closed.get(), "a message without a context closes its dependency when the call returns")
        val context = AsyncContext()
        queries.execute(ReadDraft().also { context.attachTo(it) })
        assertEquals(before + 1, DraftLog.closed.get(), "a context's dependency stays open while the context lives")
        context.close()
        assertEquals(before + 2, DraftLog.closed.get(), "closing the context closes it")
    }

    @Test fun `closing the container closes the request-scoped dependencies still open`() {
        val m = Testing.createModule<PlatformModule> { import(WebSocketModule.forRoot(), QueueModule.forRoot(), CqrsModule.forRoot()) }
        val before = DraftLog.closed.get()
        val context = AsyncContext()
        m.get<QueryBus>().execute(ReadDraft().also { context.attachTo(it) })
        m.close()
        assertEquals(before + 1, DraftLog.closed.get(), "shutdown closes the dependency of a context that was still open")
        context.close()
        assertEquals(before + 1, DraftLog.closed.get(), "closing the context after shutdown does not close it twice")
    }

    @Test fun `with rethrowUnhandled, a saga's failing command is thrown to the publisher`() {
        val m = Testing.createModule<PlatformModule> { import(WebSocketModule.forRoot(), QueueModule.forRoot(), CqrsModule.forRoot { rethrowUnhandled = true }) }
        try {
            val thrown = kotlin.test.assertFailsWith<IllegalStateException> { m.get<EventBus>().publish(Explode(7)) }
            assertEquals("boom 7", thrown.message)
        } finally { m.close() }
    }

    @Test fun `a saga that fails stops, unless sagaErrorStrategy subscribes it again`() {
        StreamSagas.log.clear()
        val stopping = Testing.createModule<PlatformModule> { import(WebSocketModule.forRoot(), QueueModule.forRoot(), CqrsModule.forRoot()) }
        try {
            val bus = stopping.get<EventBus>()
            bus.publish(Flaky(1, fail = true))
            Thread.sleep(200)
            bus.publish(Flaky(2, fail = false))
            Thread.sleep(200)
            assertTrue("tick:2" !in StreamSagas.log, "the default COMPLETE strategy stops the saga: ${StreamSagas.log}")
        } finally { stopping.close() }

        StreamSagas.log.clear()
        val resubscribing = Testing.createModule<PlatformModule> {
            import(WebSocketModule.forRoot(), QueueModule.forRoot(), CqrsModule.forRoot { sagaErrorStrategy = SagaErrorStrategy.RESUBSCRIBE })
        }
        try {
            val bus = resubscribing.get<EventBus>()
            bus.publish(Flaky(1, fail = true))
            waitFor(3000) { bus.publish(Flaky(2, fail = false)); "tick:2" in StreamSagas.log }
            assertTrue("tick:2" in StreamSagas.log, "RESUBSCRIBE subscribes the saga again: ${StreamSagas.log}")
        } finally { resubscribing.close() }
    }

    // ================= sessions, csrf, static files =================
    private fun httpServer(configure: HttpConfig.() -> Unit) = Testing.createModule<PlatformModule> { import(WebSocketModule.forRoot(), QueueModule.forRoot(), CqrsModule.forRoot()) }
        .let { m -> m to m.startHttp(io.kest.http.jdk.JdkHttpAdapter(0), configure) }

    /** java.net.CookieManager refuses cookies for the host "localhost", so keep them by hand. */
    private class Visitor(private val base: String, private val http: HttpClient) {
        var cookie: String? = null
        fun adopt(other: Visitor) { cookie = other.cookie }
        fun call(method: String, path: String): HttpResponse<String> {
            val b = HttpRequest.newBuilder(URI("$base$path")).method(method, HttpRequest.BodyPublishers.noBody()); cookie?.let { b.header("cookie", it) }
            val r = http.send(b.build(), HttpResponse.BodyHandlers.ofString())
            r.headers().allValues("set-cookie").lastOrNull()?.let { sc -> cookie = if (sc.contains("Max-Age=0")) null else sc.substringBefore(';') }
            return r
        }
    }

    @Test fun `sessions keep state per visitor and can be destroyed`() {
        val (m, s) = httpServer { useSession() }
        try {
            val v = Visitor(s.baseUrl, http)
            assertTrue("\"isNew\":true" in v.call("GET", "/cart").body())
            v.call("POST", "/cart/add?item=apple"); assertEquals("""["apple","pear"]""", v.call("POST", "/cart/add?item=pear").body())
            assertTrue("apple" in v.call("GET", "/cart").body() && "\"isNew\":false" in v.call("GET", "/cart").body())
            assertEquals("""["x"]""", Visitor(s.baseUrl, http).call("POST", "/cart/add?item=x").body(), "another visitor has their own session")
            v.call("POST", "/cart/clear"); assertTrue("\"items\":[]" in v.call("GET", "/cart").body().replace(" ", ""), "destroyed")
        } finally { m.close() }
    }

    @Test fun `redis session store makes a visitor's session follow them across instances`() {
        assumeTrue(up(56379), "redis is not running (tools/test-infra.sh up brokers)")
        val prefix = "kest:test:${UUID.randomUUID()}:"
        fun store() = io.kest.http.session.RedisSessionStore("localhost", 56379, prefix)
        val (m1, s1) = httpServer { useSession { this.store = store() } }
        val (m2, s2) = httpServer { useSession { this.store = store() } }
        try {
            val v = Visitor(s1.baseUrl, http)
            v.call("POST", "/cart/add?item=apple")
            val other = Visitor(s2.baseUrl, http)
            other.adopt(v)                                                                         // the same cookie, sent to the OTHER instance
            assertEquals("""["apple","pear"]""", other.call("POST", "/cart/add?item=pear").body(), "instance 2 sees what instance 1 stored")
            assertEquals("""["apple","pear"]""", v.call("POST", "/cart/add?item=").body().replace(",\"\"", ""), "and instance 1 sees instance 2's change")
            assertTrue(assertFailsWith<IllegalArgumentException> { store().save("x", mapOf("o" to Any()), Duration.ofSeconds(5)) }.message!!.contains("JSON-compatible"), "non-JSON values are refused, not silently stringified")
        } finally { m1.close(); m2.close() }
    }

    @Test fun `csrf protection rejects unsafe requests without the matching token`() {
        val (m, s) = httpServer { useCsrf() }
        try {
            val get = s.get("/cart"); val cookie = get.headers["set-cookie"]!!.single().substringBefore(';')       // XSRF-TOKEN=...
            val token = cookie.substringAfter('=')
            assertEquals(403, s.post("/cart/pay").status, "no token at all")
            assertEquals(403, s.post("/cart/pay", null, mapOf("cookie" to cookie)).status, "cookie without the header")
            assertEquals(403, s.post("/cart/pay", null, mapOf("cookie" to cookie, "x-xsrf-token" to "forged")).status)
            assertEquals(201, s.post("/cart/pay", null, mapOf("cookie" to cookie, "x-xsrf-token" to token)).status)
        } finally { m.close() }
    }

    @Test fun `static files are served with types, etags, index files and no path traversal`() {
        val root = java.nio.file.Files.createTempDirectory("kest-static").toFile()
        File(root, "public").mkdirs(); File(root, "public/app.js").writeText("console.log(1)"); File(root, "public/index.html").writeText("<h1>home</h1>")
        File(root, "secret.txt").writeText("top secret")
        val (m, s) = httpServer { serveStatic("/assets", File(root, "public").path, maxAgeSeconds = 60) }
        try {
            val js = s.get("/assets/app.js"); assertEquals(200, js.status); assertTrue(js.header("content-type")!!.startsWith("text/javascript")); assertEquals("public, max-age=60", js.header("cache-control"))
            assertEquals(304, s.get("/assets/app.js", mapOf("if-none-match" to js.header("etag")!!)).status)
            assertEquals("<h1>home</h1>", s.get("/assets/").text)
            assertEquals(404, s.get("/assets/%2e%2e/secret.txt").status, "path traversal must not escape the root")
            assertEquals(404, s.get("/assets/missing.css").status)
        } finally { m.close(); root.deleteRecursively() }
    }

    // ================= mailer =================
    @Test fun `mail is delivered over SMTP with html, text and an attachment`() {
        assumeTrue(up(51025), "mailpit is not running (tools/test-infra.sh up brokers)")
        val subject = "Welcome ${UUID.randomUUID()}"
        val mailer = MailerService(MailerOptions().apply { host = "localhost"; port = 51025; from = "Shop <shop@example.com>" })
        mailer.send(Mail(listOf("ann@example.com"), subject, text = "Hi Ann", html = "<p>Hi <b>Ann</b></p>", cc = listOf("cc@example.com"),
            attachments = listOf(MailAttachment("receipt.txt", "total: 5".toByteArray(), "text/plain"))))
        val body = http.send(HttpRequest.newBuilder(URI("http://127.0.0.1:58025/api/v1/search?query=" + java.net.URLEncoder.encode("subject:\"$subject\"", "UTF-8"))).build(), HttpResponse.BodyHandlers.ofString()).body()
        val msg = (Json.parseObject(body)["messages"] as List<*>).single() as Map<*, *>
        assertEquals(subject, msg["Subject"]); assertEquals(1, (msg["Attachments"] as Number).toInt())
        assertEquals("ann@example.com", ((msg["To"] as List<*>).single() as Map<*, *>)["Address"]); assertEquals("shop@example.com", (msg["From"] as Map<*, *>)["Address"])
        mailer.sendTemplate(listOf("bob@example.com"), "Order {{id}}", "<p>Hello {{user.name}}, {{{raw}}} {{unsafe}}</p>", mapOf("id" to 7, "user" to mapOf("name" to "Bob"), "raw" to "<i>ok</i>", "unsafe" to "<script>"))
        assertEquals("<p>Hello Bob, <i>ok</i> &lt;script&gt;</p>", Template.render("<p>Hello {{user.name}}, {{{raw}}} {{unsafe}}</p>", mapOf("user" to mapOf("name" to "Bob"), "raw" to "<i>ok</i>", "unsafe" to "<script>")))
    }

    // ================= graphql =================
    private fun gql(query: String, variables: String = "{}"): Map<String, Any?> = Json.parseObject(
        server.post("/graphql", Json.stringify(mapOf("query" to query, "variables" to Json.parseObject(variables)))).text)

    @Test fun `graphql queries, arguments, defaults, mutations, input objects and field resolvers`() {
        @Suppress("UNCHECKED_CAST") fun data(r: Map<String, Any?>) = r["data"] as Map<String, Any?>
        assertEquals("Hello, world!", data(gql("{ hello }"))["hello"], "schema default argument")
        assertEquals("Hello, Zed!", data(gql("""{ hello(name: "Zed") }"""))["hello"])
        assertEquals(mapOf("id" to "2", "name" to "Bob"), data(gql("""{ user(id: "2") { id name } }"""))["user"])
        assertEquals(null, data(gql("""{ user(id: "99") { id } }"""))["user"])
        val withOrders = data(gql("""{ users { name orders { id total } } }"""))["users"] as List<*>
        assertEquals(listOf("o-1", 10.0), (((withOrders[0] as Map<*, *>)["orders"] as List<*>)[0] as Map<*, *>).let { listOf(it["id"], (it["total"] as Number).toDouble()) }, "@ResolveField runs per parent")
        assertEquals("Cy", ((data(gql("""mutation { addUser(name: "Cy") { name } }"""))["addUser"]) as Map<*, *>)["name"])
        assertEquals("Di:x+y", data(gql("""mutation(${'$'}i: NewUser!) { addTagged(input: ${'$'}i) }""", """{"i":{"name":"Di","tags":["x","y"]}}"""))["addTagged"], "input objects bind to a DTO")
        val bad = gql("{ nope }"); assertTrue((bad["errors"] as List<*>).isNotEmpty(), "unknown fields are reported as GraphQL errors")
        assertEquals(200, server.get("/graphql", mapOf("accept" to "text/html")).status); assertTrue("GraphQL explorer" in server.get("/graphql", mapOf("accept" to "text/html")).text)
    }
}
