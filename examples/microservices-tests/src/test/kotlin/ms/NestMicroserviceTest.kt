package ms

import io.kest.core.*
import io.kest.json.jackson.JacksonJsonModule
import io.kest.microservices.*
import io.kest.testing.Testing
import org.junit.jupiter.api.Test
import java.net.ServerSocket
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

// The NestJS microservices surface, over TCP (no broker needed): createMicroservice, patterns, payload and context binding,
// RPC errors, event retries, client reconnects, startup retries and the hybrid lifecycle.

data class OrderPlaced(val id: String, val total: Int)

@Injectable
class NestOrderHandlers {
    val placed = CopyOnWriteArrayList<OrderPlaced>()
    val flakyTries = AtomicInteger()

    @MessagePattern("sum") fun sum(numbers: List<Int>): Int = numbers.sum()

    /** An object pattern: sent as {"cmd":"total"} and matched by content. */
    @MessagePattern("""{"cmd":"total","scope":"orders"}""") fun total(@Payload("items") items: List<Int>): Int = items.sum()

    @MessagePattern("reject") fun reject(): Int = throw RpcException("quantity must be positive", 422, mapOf("field" to "quantity"))

    @MessagePattern("crash") fun crash(): Int = error("an unexpected bug")

    @MessagePattern("who") fun who(@Ctx ctx: MessageContext, value: Int): String = "${ctx.pattern}:$value:${ctx.transport}"

    @EventPattern("order.placed") fun onPlaced(order: OrderPlaced) { placed += order }

    /** Fails twice, then works: with HandlerRetry(attempts = 3) it is handled on the third try. */
    @EventPattern("flaky") fun flaky(order: OrderPlaced) { if (flakyTries.incrementAndGet() < 3) error("not yet") }
}

@Module(imports = [JacksonJsonModule::class], providers = [NestOrderHandlers::class])
class NestServiceModule

@Module(imports = [JacksonJsonModule::class])
class NestCallerModule

private fun freePort(): Int = ServerSocket(0).use { it.localPort }

class NestMicroserviceTest {
    @Test fun `createMicroservice serves patterns, events and RPC errors, and a client calls it through ClientsModule`() {
        val port = freePort()
        val service = createMicroservice<NestServiceModule>(TcpOptions(port)).listen()
        val handlers = service.container.get(NestOrderHandlers::class)
        try {
            Testing.createModule<NestCallerModule> { import(ClientsModule.register { client("SHOP", TcpOptions(port)) }) }.use { caller ->
                val shop = caller.get<Clients>()["SHOP"]
                assertEquals(6, shop.send<Int>("sum", listOf(1, 2, 3)), "request/response")
                assertEquals(9, shop.send<Int>(mapOf("scope" to "orders", "cmd" to "total"), mapOf("items" to listOf(4, 5))), "object pattern, matched by content")
                assertEquals("who:7:tcp", shop.send<String>("who", 7), "@Ctx binds the message context")

                val e = assertFailsWith<RpcException> { shop.send<Int>("reject") }
                assertEquals(422, e.status); assertEquals("quantity must be positive", e.message)
                assertEquals(mapOf("field" to "quantity"), e.error, "the error object comes back as sent")

                val crashed = assertFailsWith<RpcException> { shop.send<Int>("crash") }
                assertEquals(500, crashed.status, "an unexpected failure is answered, not left hanging")

                shop.emit("order.placed", OrderPlaced("o1", 42))
                assertTrue(waitFor { handlers.placed.size == 1 }, "the event handler runs")
                assertEquals(OrderPlaced("o1", 42), handlers.placed.single())
            }
        } finally { service.close() }
    }

    @Test fun `a handler that crashes does not take the service down`() {
        val port = freePort()
        val service = createMicroservice<NestServiceModule>(TcpOptions(port)).listen()
        try {
            Testing.createModule<NestCallerModule> { import(ClientsModule.register { client("SHOP", TcpOptions(port)) }) }.use { caller ->
                val shop = caller.get<Clients>()["SHOP"]
                var failures = 0; var answers = 0
                repeat(60) { i ->
                    try {
                        if (i % 3 == 0) shop.send<Int>("crash") else { assertEquals(i, shop.send<Int>("sum", listOf(i))); answers++ }
                    } catch (e: RpcException) { failures++ }
                }
                assertEquals(20, failures); assertEquals(40, answers, "every healthy call still gets its answer")
                assertEquals(3, shop.send<Int>("sum", listOf(1, 2)).let { it!! - 0 }, "the service is still fine after the crashes")
            }
        } finally { service.close() }
    }

    @Test fun `a client reconnects after the service restarts on the same port`() {
        val port = freePort()
        val first = createMicroservice<NestServiceModule>(TcpOptions(port)).listen()
        Testing.createModule<NestCallerModule> { import(ClientsModule.register { client("SHOP", TcpOptions(port)) }) }.use { caller ->
            val shop = caller.get<Clients>()["SHOP"]
            assertEquals(3, shop.send<Int>("sum", listOf(1, 2)))
            first.close(); first.await()
            val second = createMicroservice<NestServiceModule>(TcpOptions(port)).listen()
            try {
                // The first request after a restart can fail: it may be written to the old connection before the client notices the
                // close. The client reconnects on the next request, so the guarantee is that it reaches the service within a few seconds.
                val deadline = System.nanoTime() + 10_000_000_000L
                var reply: Int? = null
                while (reply == null) {
                    try { reply = shop.send<Int>("sum", listOf(4, 6)) } catch (e: RpcException) {
                        if (System.nanoTime() > deadline) throw e
                        Thread.sleep(50)
                    }
                }
                assertEquals(10, reply, "the same client reaches the restarted service")
            } finally { second.close() }
        }
    }

    @Test fun `startup retries wait for a service that is not up yet`() {
        val port = freePort()
        Testing.createModule<NestCallerModule> { import(ClientsModule.register { client("SHOP", TcpOptions(port, retryAttempts = 50, retryDelay = Duration.ofMillis(100))) }) }.use { caller ->
            val shop = caller.get<Clients>()["SHOP"]
            val late = Thread.ofVirtual().start { Thread.sleep(600); createMicroservice<NestServiceModule>(TcpOptions(port)).listen().also { lateService = it } }
            assertEquals(5, shop.send<Int>("sum", listOf(2, 3)), "the first call retries until the service listens")
            late.join(); lateService?.close()
        }
    }

    private var lateService: KestMicroservice? = null

    @Test fun `event handlers are retried according to the transport's handler retry`() {
        val port = freePort()
        val service = createMicroservice<NestServiceModule>(TcpOptions(port, handlerRetry = HandlerRetry(attempts = 3, delay = Duration.ofMillis(5)))).listen()
        val handlers = service.container.get(NestOrderHandlers::class)
        try {
            Testing.createModule<NestCallerModule> { import(ClientsModule.register { client("SHOP", TcpOptions(port)) }) }.use { caller ->
                caller.get<Clients>()["SHOP"].emit("flaky", OrderPlaced("f1", 1))
                assertTrue(waitFor { handlers.flakyTries.get() == 3 }, "failed twice, handled on the third try: ${handlers.flakyTries.get()}")
            }
        } finally { service.close() }
    }

    @Test fun `hybrid applications connect a microservice to a running container and start it`() {
        val httpLess = Kest.create<NestServiceModule>()
        val port = freePort()
        val ms = httpLess.connectMicroservice(TcpOptions(port)).startAllMicroservices()
        try {
            assertEquals(1, ms.transports().size)
            Testing.createModule<NestCallerModule> { import(ClientsModule.register { client("SHOP", TcpOptions(port)) }) }.use { caller ->
                assertEquals(4, caller.get<Clients>()["SHOP"].send<Int>("sum", listOf(4)))
            }
        } finally { ms.close(); httpLess.close() }
    }

    @Test fun `closing the service frees its port and releases await`() {
        val port = freePort()
        val service = createMicroservice<NestServiceModule>(TcpOptions(port)).listen()
        val waiter = Thread.ofVirtual().start { service.await() }
        service.close()
        waiter.join(5_000)
        assertFalse(waiter.isAlive, "await() returns after close()")
        ServerSocket(port).close()      // the port is free again
    }

    private fun waitFor(timeoutMs: Long = 5_000, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(10) }
        return cond()
    }
}
