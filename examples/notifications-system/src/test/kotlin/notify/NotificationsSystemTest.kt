package notify

import io.kest.core.Kest
import io.kest.core.Container
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.microservices.ClientsModule
import io.kest.microservices.RunningMicroservice
import io.kest.microservices.microservice
import io.kest.microservices.nats.NatsOptions
import io.kest.microservices.nats.NatsServer
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.net.Socket
import java.net.URI
import java.sql.DriverManager
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// The whole system against a real PostgreSQL and NATS: two notifications instances, one orders service.
// Needs PostgreSQL on localhost:55440 and NATS on localhost:54240 (see README.md in this directory); without them the tests are skipped.

class NotificationsSystemTest {
    init { System.setProperty("SERVICE_TOKEN", TOKEN) }    // read by ServiceTokenGuard when a container starts

    private val pgUrl = env("PG_URL", "jdbc:postgresql://localhost:55440/kest")
    private val pgUser = env("PG_USER", "kest")
    private val pgPassword = env("PG_PASSWORD", "kest")
    private val natsUrl = env("NATS_URL", DEV_NATS_URL)
    private val natsUser = env("NATS_USER", DEV_NATS_USER)
    private val natsPassword = env("NATS_PASSWORD", DEV_NATS_PASSWORD)
    private val http = HttpClient.newBuilder().build()

    /** One running notifications instance: its own port, its own NATS subscription, its own SSE streams. */
    private inner class Instance {
        val container: Container = Kest.create<NotificationsModule> { import(ormModule(pgUrl, pgUser, pgPassword)) }
        val server = container.http(NettyHttpAdapter(port = 0, host = "127.0.0.1")) { useGuards(ServiceTokenGuard::class) }
        val nats: RunningMicroservice = container.microservice(NatsServer(natsUrl, username = natsUser, password = natsPassword))
        val port: Int get() = server.port
        fun close() { nats.close(); server.stop(); container.close() }
    }

    /** The orders service: it only publishes. */
    private inner class Orders {
        val container: Container = Kest.create<OrdersModule> {
            import(ClientsModule.register { client("NOTIFICATIONS", NatsOptions(natsUrl, username = natsUser, password = natsPassword)) })
        }
        val server = container.http(NettyHttpAdapter(port = 0, host = "127.0.0.1")) { useGuards(ServiceTokenGuard::class) }
        val port: Int get() = server.port
        fun close() { server.stop(); container.close() }
    }

    /** The events of one SSE stream, read by a background thread so a test can wait for them with a timeout. */
    private class Sse(private val stream: InputStream) {
        private val events = LinkedBlockingQueue<Map<String, String>>()
        /** The id of the `connected` event: where a reconnecting browser resumes from. */
        var connectedId: String? = null
        init {
            Thread {
                val reader = BufferedReader(InputStreamReader(stream))
                val fields = HashMap<String, String>()
                while (true) {
                    val line = reader.readLine() ?: break
                    when {
                        line.isEmpty() -> if (fields.isNotEmpty()) { events.add(HashMap(fields)); fields.clear() }
                        line.startsWith(":") -> Unit                        // a keep-alive comment
                        else -> fields[line.substringBefore(':')] = line.substringAfter(':').removePrefix(" ")
                    }
                }
            }.apply { isDaemon = true; start() }
        }
        fun next(timeoutMillis: Long = 5_000): Map<String, String>? = events.poll(timeoutMillis, TimeUnit.MILLISECONDS)
        fun close() = stream.close()                                        // the browser goes away
    }

    /** Opens a stream and takes its `connected` event, so the caller sees only the notifications. */
    private fun connect(port: Int, user: String, lastId: String? = null): Sse {
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/notifications/stream"))
            .header("x-user-id", user).header("x-service-token", TOKEN).header("accept", "text/event-stream").GET()
        if (lastId != null) request.header("last-event-id", lastId)
        val response = http.send(request.build(), HttpResponse.BodyHandlers.ofInputStream())
        assertEquals(200, response.statusCode())
        val sse = Sse(response.body())
        val connected = sse.next() ?: error("no connected event")
        assertEquals("connected", connected["event"])
        sse.connectedId = connected["id"]
        return sse
    }

    private fun post(port: Int, path: String, user: String? = null, json: String? = null): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path"))
            .header("content-type", "application/json").header("x-service-token", TOKEN)
        if (user != null) request.header("x-user-id", user)
        request.POST(HttpRequest.BodyPublishers.ofString(json ?: ""))
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun get(port: Int, path: String, user: String): String {
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path"))
            .header("x-user-id", user).header("x-service-token", TOKEN).GET().build()
        return http.send(request, HttpResponse.BodyHandlers.ofString()).body()
    }

    private fun subscribe(port: Int, user: String, topic: String) {
        assertTrue(post(port, "/notifications/subscriptions", user, """{"topic":"$topic"}""").statusCode() in 200..299)
    }

    /** Skips the tests when PostgreSQL or NATS is not running, as the other suites do: CI runs the build without these servers. */
    private fun requireServers() {
        assumeTrue(reachable(pgUrl), "PostgreSQL is not reachable at $pgUrl")
        assumeTrue(reachable(natsUrl), "NATS is not reachable at $natsUrl")
    }

    private fun reachable(url: String): Boolean {
        val uri = URI.create(url.removePrefix("jdbc:"))
        return try { java.net.Socket().use { it.connect(java.net.InetSocketAddress(uri.host, uri.port), 1_000) }; true } catch (e: Exception) { false }
    }

    /** The brokers subscribe when the instances start: send probes until every probe stream has heard one. */
    private fun awaitBroker(orders: Orders, probe: String, streams: List<Sse>) {
        val heard = BooleanArray(streams.size)
        repeat(40) {
            if (heard.all { it }) return
            post(orders.port, "/orders/users/$probe/messages", json = """{"text":"ready"}""")
            streams.forEachIndexed { i, s -> if (!heard[i] && s.next(500) != null) heard[i] = true }
        }
        error("the instances did not receive events from NATS")
    }

    @Test
    fun `a topic event reaches every subscriber, connected to any instance`() {
        requireServers()
        val a = Instance(); val b = Instance(); val orders = Orders()
        try {
            val probe = "probe-${UUID.randomUUID()}"
            awaitBroker(orders, probe, listOf(connect(a.port, probe), connect(b.port, probe)))

            val alice = "alice-${UUID.randomUUID()}"; val bob = "bob-${UUID.randomUUID()}"
            subscribe(a.port, alice, "orders.shipped"); subscribe(a.port, bob, "orders.shipped")
            val aliceOnB = connect(b.port, alice)         // alice's tab is open on instance B
            val bobOnA = connect(a.port, bob)             // bob's tab is open on instance A

            assertTrue(post(orders.port, "/orders/7/ship").statusCode() in 200..299)

            val aliceEvent = aliceOnB.next()!!
            assertEquals("Order 7 has shipped", aliceEvent["data"])
            assertEquals("orders.shipped", aliceEvent["event"])
            assertEquals("Order 7 has shipped", bobOnA.next()!!["data"])
        } finally { orders.close(); b.close(); a.close() }
    }

    @Test
    fun `a targeted message reaches only that user, subscribed or not`() {
        requireServers()
        val a = Instance(); val b = Instance(); val orders = Orders()
        try {
            val probe = "probe-${UUID.randomUUID()}"
            awaitBroker(orders, probe, listOf(connect(a.port, probe), connect(b.port, probe)))

            val carol = "carol-${UUID.randomUUID()}"; val dave = "dave-${UUID.randomUUID()}"
            val carolStream = connect(a.port, carol)      // not subscribed to anything
            val daveStream = connect(b.port, dave)

            assertTrue(post(orders.port, "/orders/users/$carol/messages", json = """{"text":"Hi Carol"}""").statusCode() in 200..299)

            val received = carolStream.next()!!
            assertEquals("Hi Carol", received["data"])
            assertEquals("messages", received["event"])
            assertNull(daveStream.next(1_000), "dave was sent a message meant for carol")
        } finally { orders.close(); b.close(); a.close() }
    }

    @Test
    fun `a user who is not connected has the notification stored, and gets it on connect`() {
        requireServers()
        val a = Instance(); val orders = Orders()
        try {
            val probe = "probe-${UUID.randomUUID()}"
            awaitBroker(orders, probe, listOf(connect(a.port, probe)))

            val erin = "erin-${UUID.randomUUID()}"
            subscribe(a.port, erin, "orders.shipped")
            assertTrue(post(orders.port, "/orders/9/ship").statusCode() in 200..299)

            // the row is stored when the instance handles the event: wait for it, then reconnect from the start
            awaitValue { get(a.port, "/notifications/history", erin).takeIf { it.contains("Order 9 has shipped") } }
            val onConnect = connect(a.port, erin, lastId = "0")
            assertEquals("Order 9 has shipped", onConnect.next()!!["data"])
        } finally { orders.close(); a.close() }
    }

    @Test
    fun `a tab that drops before any notification still gets what was stored while it was away`() {
        requireServers()
        val a = Instance(); val orders = Orders()
        try {
            val probe = "probe-${UUID.randomUUID()}"
            awaitBroker(orders, probe, listOf(connect(a.port, probe)))

            val hana = "hana-${UUID.randomUUID()}"
            val tab = connect(a.port, hana)               // a new tab: nothing has been sent to it yet
            val resumeFrom = tab.connectedId!!            // the browser keeps this id from the `connected` event
            tab.close()

            assertTrue(post(orders.port, "/orders/users/$hana/messages", json = """{"text":"while away"}""").statusCode() in 200..299)
            val resumed = connect(a.port, hana, lastId = resumeFrom)
            assertEquals("while away", resumed.next()!!["data"])
            resumed.close()
        } finally { orders.close(); a.close() }
    }

    @Test
    fun `notifications from several writers arrive in id order, none missing`() {
        requireServers()
        val a = Instance(); val orders = Orders()
        try {
            val probe = "probe-${UUID.randomUUID()}"
            awaitBroker(orders, probe, listOf(connect(a.port, probe)))

            val ivy = "ivy-${UUID.randomUUID()}"
            val tab = connect(a.port, ivy)
            val publisher = orders.container.get(EventPublisher::class)
            val pool = Executors.newFixedThreadPool(4)
            try {
                (1..30).map { i -> pool.submit { publisher.publish(topic = "messages", payload = "m$i", userId = ivy) } }.forEach { it.get() }
            } finally { pool.shutdown() }

            val ids = (1..30).map { tab.next(10_000)!!["id"]!!.toLong() }
            assertEquals(ids.sorted(), ids, "the stream sent the ids out of order")
            assertEquals(30, ids.toSet().size, "a notification was sent twice or not at all")
            tab.close()
        } finally { orders.close(); a.close() }
    }

    @Test
    fun `a request without the service token is refused`() {
        requireServers()
        val a = Instance(); val orders = Orders()
        try {
            val direct = HttpRequest.newBuilder(URI.create("http://127.0.0.1:${a.port}/notifications/history"))
                .header("x-user-id", "someone-else").GET().build()
            assertEquals(403, http.send(direct, HttpResponse.BodyHandlers.ofString()).statusCode())
            val publish = HttpRequest.newBuilder(URI.create("http://127.0.0.1:${orders.port}/orders/1/ship"))
                .POST(HttpRequest.BodyPublishers.ofString("")).build()
            assertEquals(403, http.send(publish, HttpResponse.BodyHandlers.ofString()).statusCode())
        } finally { orders.close(); a.close() }
    }

    @Test
    fun `an event that arrives twice is stored once per user, and sent once`() {
        requireServers()
        val a = Instance(); val b = Instance(); val orders = Orders()
        try {
            val probe = "probe-${UUID.randomUUID()}"
            awaitBroker(orders, probe, listOf(connect(a.port, probe), connect(b.port, probe)))

            val frank = "frank-${UUID.randomUUID()}"
            val stream = connect(a.port, frank)
            val publisher = orders.container.get(EventPublisher::class)
            publisher.publish(topic = "messages", payload = "once", userId = frank, eventId = "fixed-$frank")
            publisher.publish(topic = "messages", payload = "once", userId = frank, eventId = "fixed-$frank")   // the same event again

            assertEquals("once", stream.next()!!["data"])
            assertNull(stream.next(1_000), "the repeated event was sent again")
            assertEquals(1, Regex("\"payload\":\"once\"").findAll(get(a.port, "/notifications/history", frank)).count())
        } finally { orders.close(); b.close(); a.close() }
    }

    @Test
    fun `a new stream sends only what happens after it opens, and a reconnect resumes after Last-Event-ID`() {
        requireServers()
        val a = Instance(); val orders = Orders()
        try {
            val probe = "probe-${UUID.randomUUID()}"
            awaitBroker(orders, probe, listOf(connect(a.port, probe)))

            val gina = "gina-${UUID.randomUUID()}"
            post(orders.port, "/orders/users/$gina/messages", json = """{"text":"old"}""")
            awaitValue { get(a.port, "/notifications/history", gina).takeIf { it.contains("old") } }

            val tab = connect(a.port, gina)                  // a new tab: no Last-Event-ID
            post(orders.port, "/orders/users/$gina/messages", json = """{"text":"new"}""")
            val first = tab.next()!!
            assertEquals("new", first["data"], "a new tab was sent the history")
            tab.close()

            post(orders.port, "/orders/users/$gina/messages", json = """{"text":"missed"}""")   // while the tab is closed
            val resumed = connect(a.port, gina, lastId = first["id"])
            assertEquals("missed", resumed.next()!!["data"])
            resumed.close()
        } finally { orders.close(); a.close() }
    }

    @Test
    fun `a message to a user nobody knows is accepted and stored, not refused`() {
        requireServers()
        val a = Instance(); val orders = Orders()
        try {
            val probe = "probe-${UUID.randomUUID()}"
            awaitBroker(orders, probe, listOf(connect(a.port, probe)))

            val ghost = "ghost-${UUID.randomUUID()}"       // no subscription, no account, no open stream
            val response = post(orders.port, "/orders/users/$ghost/messages", json = """{"text":"Hello?"}""")
            assertTrue(response.statusCode() in 200..299, "refused: ${response.body()}")
            awaitValue { get(a.port, "/notifications/history", ghost).takeIf { it.contains("Hello?") } }
        } finally { orders.close(); a.close() }
    }

    @Test
    fun `a copy of an event handled before a subscription does not reach the new subscriber`() {
        requireServers()
        val a = Instance(); val b = Instance(); val orders = Orders()
        try {
            val probe = "probe-${UUID.randomUUID()}"
            awaitBroker(orders, probe, listOf(connect(a.port, probe), connect(b.port, probe)))

            val ivan = "ivan-${UUID.randomUUID()}"
            val eventId = "early-${UUID.randomUUID()}"
            val publisher = orders.container.get(EventPublisher::class)
            publisher.publish(topic = "orders.shipped", payload = "Order 3 has shipped", eventId = eventId)   // nobody subscribed yet
            awaitValue { if (handled(eventId)) true else null }                                              // the first copy is recorded

            subscribe(a.port, ivan, "orders.shipped")                                                       // subscribes after that
            val tab = connect(b.port, ivan)
            publisher.publish(topic = "orders.shipped", payload = "Order 3 has shipped", eventId = eventId)   // the second copy
            Thread.sleep(1_500)                                                                              // both instances have had time to handle it
            assertNull(tab.next(500), "the late subscriber was sent an event handled before it subscribed")
            assertEquals(0, get(a.port, "/notifications/history", ivan).let { Regex("\"payload\"").findAll(it).count() })
        } finally { orders.close(); b.close(); a.close() }
    }

    /** Whether the database has recorded [eventId] as handled: the first copy writes this in the transaction that stores its rows. */
    private fun handled(eventId: String): Boolean = DriverManager.getConnection(pgUrl, pgUser, pgPassword).use { c ->
        c.prepareStatement("select count(*) from processed_events where event_id = ?").use { s ->
            s.setString(1, eventId)
            s.executeQuery().use { r -> r.next(); r.getInt(1) > 0 }
        }
    }

    @Test
    fun `a topic that is not one path segment is refused, so every subscription can be removed`() {
        requireServers()
        val a = Instance()
        try {
            for (topic in listOf("orders/shipped", ".", "..")) {
                val response = post(a.port, "/notifications/subscriptions", "heidi-${UUID.randomUUID()}", """{"topic":"$topic"}""")
                assertEquals(400, response.statusCode(), "accepted topic '$topic': ${response.body()}")
            }
        } finally { a.close() }
    }

    @Test
    fun `the broker refuses a connection without credentials`() {
        requireServers()
        val uri = URI.create(natsUrl)
        Socket(uri.host, uri.port).use { socket ->
            socket.soTimeout = 3_000
            val reader = socket.getInputStream().bufferedReader()
            reader.readLine()                                                       // the server's INFO
            socket.getOutputStream().write("CONNECT {\"verbose\":false,\"pedantic\":false}\r\nPING\r\n".toByteArray())
            socket.getOutputStream().flush()
            val reply = generateSequence { reader.readLine() }.take(5).firstOrNull { it.startsWith("-ERR") }
            assertNotNull(reply, "the broker accepted a connection that gave no credentials")
        }
    }

    @Test
    fun `events published just before shutdown are all delivered`() {
        requireServers()
        val a = Instance(); val orders = Orders()
        try {
            val probe = "probe-${UUID.randomUUID()}"
            awaitBroker(orders, probe, listOf(connect(a.port, probe)))

            val judy = "judy-${UUID.randomUUID()}"
            val publisher = orders.container.get(EventPublisher::class)
            for (i in 1..50) publisher.publish(topic = "messages", payload = "m$i", userId = judy)
            orders.close()                                                          // shutdown right after: the queued events must still go out

            awaitValue(20_000) {
                val history = get(a.port, "/notifications/history", judy)
                history.takeIf { Regex("\"payload\"").findAll(it).count() == 50 }
            }
        } finally { a.close() }
    }

    @Test
    fun `an event is trusted only with the signature the orders service made`() {
        val signed = DomainEvent("e-1", "orders.shipped", "Order 1 has shipped", null, EventSignature.sign("e-1", "orders.shipped", null, "Order 1 has shipped"))
        assertTrue(EventSignature.verify(signed))
        assertFalse(EventSignature.verify(signed.copy(payload = "Order 2 has shipped")), "a changed payload verified")
        assertFalse(EventSignature.verify(signed.copy(userId = "mallory")), "a changed recipient verified")
        assertFalse(EventSignature.verify(signed.copy(signature = "")), "an unsigned event verified")
    }

    private fun <T : Any> awaitValue(timeoutMillis: Long = 10_000, read: () -> T?): T {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (true) {
            read()?.let { return it }
            if (System.currentTimeMillis() > deadline) error("timed out")
            Thread.sleep(100)
        }
    }

    companion object {
        /** The service token of the tests. It is a fixed test value, not a secret. */
        const val TOKEN = "test-service-token"
    }
}
