package ms.docs

import io.kest.microservices.Handler

import io.kest.core.Injectable
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.Codec
import io.kest.json.jackson.JacksonJsonModule
import io.kest.microservices.ClientProxy
import io.kest.microservices.ClientTransport
import io.kest.microservices.Envelope
import io.kest.microservices.EventPattern
import io.kest.microservices.MessageMeta
import io.kest.microservices.MessagePattern
import io.kest.microservices.MicroserviceTransport
import io.kest.microservices.microservice
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// The custom transporter example from website/content/microservices/custom-transporters.mdx, run as a test.

/** A stand-in broker: the server registers its handlers here, the client delivers envelopes to them. */
object MemBus {
    val handlers = ConcurrentHashMap<String, (String, MessageMeta) -> Sequence<String>?>()
}

class MemBusServer : MicroserviceTransport {
    override val name = "mem"
    override fun listen(patterns: Set<String>, handler: (String, MessageMeta) -> Sequence<String>?) {
        patterns.forEach { MemBus.handlers[it] = handler }          // subscribe to each pattern
    }
    override fun close() { MemBus.handlers.clear() }
}

class MemBusClient : ClientTransport {
    override val name = "mem"
    override fun connect() { }
    override fun request(pattern: String, id: String, dataJson: String, timeout: Duration, headers: Map<String, String>): String {
        val handler = MemBus.handlers[pattern] ?: return Envelope.error(id, "no handler for $pattern", 404)
        return handler(Envelope.request(pattern, id, dataJson, null, headers), MessageMeta.NONE)?.first() ?: error("no reply for $pattern")
    }
    // a streamed reply is the handler's own sequence: each chunk is handed over as it is produced
    override fun requestStream(pattern: String, id: String, dataJson: String, timeout: Duration, headers: Map<String, String>): Sequence<String> {
        val handler = MemBus.handlers[pattern] ?: return sequenceOf(Envelope.error(id, "no handler for $pattern", 404))
        return handler(Envelope.request(pattern, id, dataJson, null, headers), MessageMeta.NONE) ?: error("no reply for $pattern")
    }
    override fun publish(pattern: String, dataJson: String, headers: Map<String, String>) {
        MemBus.handlers[pattern]?.invoke(Envelope.request(pattern, null, dataJson, null, headers), MessageMeta.NONE)
    }
    override fun close() { }
}

data class MemOrder(val id: String = "", val total: Int = 0)

@Handler
class MemHandlers {
    companion object { val placed: MutableList<String> = CopyOnWriteArrayList() }
    @MessagePattern("orders.find") fun find(id: String): MemOrder = MemOrder(id, 42)
    @EventPattern("orders.placed") fun onPlaced(e: MemOrder) { placed += e.id }
}

@Module(imports = [JacksonJsonModule::class], providers = [MemHandlers::class])
class MemModule

class CustomTransporterDocsTest {
    private fun waitFor(timeoutMs: Long = 5_000, cond: () -> Boolean) { val end = System.currentTimeMillis() + timeoutMs; while (!cond() && System.currentTimeMillis() < end) Thread.sleep(10) }

    @Test fun `a custom transport carries requests, replies and events`() {
        MemHandlers.placed.clear()
        val service = Kest.create<MemModule>()
        val running = service.microservice(MemBusServer())
        try {
            val client = ClientProxy(MemBusClient(), { service.get(Codec::class) }, Duration.ofSeconds(5))
            assertEquals(MemOrder("o1", 42), client.send<MemOrder>("orders.find", "o1"), "a request gets its typed reply")
            client.emit("orders.placed", MemOrder("o2", 9))
            waitFor { "o2" in MemHandlers.placed }
            assertTrue("o2" in MemHandlers.placed, "an event reaches its handler")
        } finally { running.close() }
    }
}
