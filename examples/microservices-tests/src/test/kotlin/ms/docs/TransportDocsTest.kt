package ms.docs

import io.kest.core.Container
import io.kest.core.Injectable
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.json.jackson.JacksonJsonModule
import io.kest.microservices.*
import io.kest.microservices.kafka.KafkaOptions
import io.kest.microservices.mqtt.MqttOptions
import io.kest.microservices.nats.NatsOptions
import io.kest.microservices.rabbitmq.RmqOptions
import io.kest.microservices.redis.RedisOptions
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// The examples in website/content/microservices/*.mdx, run as tests. The same handlers and caller work on every transport.

data class Order(val id: String = "", val total: Int = 0)
data class OrderPlaced(val id: String = "", val total: Int = 0)

// 1. The service: its handlers do not depend on the transport.
@Injectable
class OrderHandlers {
    companion object { val placed: MutableList<String> = CopyOnWriteArrayList() }
    @MessagePattern("orders.find") fun find(id: String): Order = Order(id, 42)
    @EventPattern("orders.placed") fun onPlaced(e: OrderPlaced) { placed += e.id }
}

@Module(imports = [JacksonJsonModule::class], providers = [OrderHandlers::class])
class OrdersModule

// 2. The caller: a named client, registered once for the transport it uses.
@Injectable
class OrderClient(private val clients: Clients) {
    fun find(id: String): Order? = clients["ORDERS"].send<Order>("orders.find", id)
    fun placed(e: OrderPlaced) = clients["ORDERS"].emit("orders.placed", e)
}

@Module(imports = [JacksonJsonModule::class], providers = [OrderClient::class])
class ApiModule

/** The caller's container, with the ORDERS client on [transport]. */
fun apiWith(transport: MicroserviceOptions): Container =
    Kest.create<ApiModule> { import(ClientsModule.register { client("ORDERS", transport) }) }

/** A hybrid application: HTTP (or nothing) plus a message transport in one process. */
fun hybrid(transport: MicroserviceOptions): KestMicroservice {
    val app = Kest.create<OrdersModule>()
    app.connectMicroservice(transport)
    return app.startAllMicroservices()
}

class TransportDocsTest {
    private fun waitFor(timeoutMs: Long = 10_000, cond: () -> Boolean) { val end = System.currentTimeMillis() + timeoutMs; while (!cond() && System.currentTimeMillis() < end) Thread.sleep(20) }

    @Test fun `TCP - a standalone service and a caller, request reply and events`() {
        val options = TcpOptions(port = 47611, host = "127.0.0.1")
        OrderHandlers.placed.clear()
        val service = createMicroservice<OrdersModule>(options).listen()
        val api = apiWith(options)
        try {
            val client = api.get(OrderClient::class)
            assertEquals(Order("o1", 42), client.find("o1"), "a request gets its reply, typed")
            client.placed(OrderPlaced("o2", 9))
            waitFor { "o2" in OrderHandlers.placed }
            assertEquals(listOf("o2"), OrderHandlers.placed.toList(), "an event reaches its @EventPattern handler")
        } finally { api.close(); service.close() }
    }

    @Test fun `the broker options the docs show are the constructors that exist`() {
        // not run: they need a broker. This compiles every option set in the docs.
        val options: List<MicroserviceOptions> = listOf(
            RedisOptions(host = "redis", port = 6379, password = System.getenv("REDIS_PASSWORD")),
            NatsOptions(url = "nats://nats:4222", queue = "orders"),
            MqttOptions(url = "tcp://broker:1883", username = "svc", password = System.getenv("MQTT_PASSWORD")),
            RmqOptions(uri = "amqp://user:pass@rabbit:5672", queue = "orders", prefetch = 10, deadLetterExchange = "orders.dlx"),
            KafkaOptions(brokers = "kafka:9092", groupId = "orders-service", fromBeginning = false),
        )
        assertEquals(5, options.size)
        assertTrue(options.all { it.handlerRetry == HandlerRetry.NONE })
    }
}
