package ms

import io.kest.core.Kest
import io.kest.http.Codec
import io.kest.microservices.*
import io.kest.microservices.kafka.KafkaClient
import io.kest.microservices.kafka.KafkaServer
import io.kest.microservices.mqtt.MqttClientTransport
import io.kest.microservices.mqtt.MqttServer
import io.kest.microservices.nats.NatsClient
import io.kest.microservices.nats.NatsServer
import io.kest.microservices.rabbitmq.RabbitClient
import io.kest.microservices.rabbitmq.RabbitServer
import io.kest.microservices.redis.RedisClient
import io.kest.microservices.redis.RedisServer
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.net.InetSocketAddress
import java.net.Socket
import java.time.Duration
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The behaviour every transport must provide, checked against a real server for each. */
class TransportContractTest {
    private class Spec(val name: String, val port: Int, val server: () -> MicroserviceTransport, val client: () -> ClientTransport, val brokered: Boolean = true)

    private val run = UUID.randomUUID().toString().take(8)
    private val specs = listOf(
        Spec("tcp", 0, { TcpServer(0, "127.0.0.1") }, { error("replaced below") }, brokered = false),
        Spec("redis", 56379, { RedisServer("localhost", 56379) }, { RedisClient("localhost", 56379) }),
        Spec("nats", 54222, { NatsServer("nats://localhost:54222") }, { NatsClient("nats://localhost:54222") }),
        Spec("mqtt", 51883, { MqttServer("tcp://localhost:51883") }, { MqttClientTransport("tcp://localhost:51883") }),
        Spec("rabbitmq", 55672, { RabbitServer("amqp://guest:guest@localhost:55672", "kest-$run") }, { RabbitClient("amqp://guest:guest@localhost:55672", "kest-$run") }),
        Spec("kafka", 59092, { KafkaServer("localhost:59092", "kest-$run") }, { KafkaClient("localhost:59092") }),
    )

    private fun reachable(port: Int) = port == 0 || try { Socket().use { it.connect(InetSocketAddress("localhost", port), 500); true } } catch (e: Exception) { false }

    @TestFactory
    fun `every transport honours the same contract`(): List<DynamicTest> = specs.map { spec ->
        DynamicTest.dynamicTest(spec.name) {
            assumeTrue(reachable(spec.port), "${spec.name} is not running (tools/test-infra.sh up brokers)")
            val app = Kest.create<ServiceModule>()
            val tcp = if (spec.name == "tcp") TcpServer(0, "127.0.0.1") else null
            val server = tcp ?: spec.server()
            val running = app.microservice(server)
            val client = ClientProxy(if (tcp != null) TcpClient("127.0.0.1", tcp.boundPort) else spec.client(), { app.get(Codec::class) }, Duration.ofSeconds(20))
            try {
                Calculator.received.clear()
                assertEquals(6, client.send<Int>("sum", listOf(1, 2, 3)), "request/response with a typed payload")
                assertEquals("hello Ann via ${spec.name.let { if (it == "rabbitmq") "rmq" else it }}", client.send<String>("greet", "Ann"), "the handler can ask for the MessageContext")
                val p = client.send<Profile>("profile", 7)!!
                assertEquals(7, p.id); assertEquals("user7", p.name)
                assertEquals("pong", client.send<String>("ping"), "no payload")

                val notFound = assertFailsWith<RpcException> { client.send<String>("fail") }
                assertEquals(404, notFound.status); assertEquals("no such thing", notFound.message)
                val boom = assertFailsWith<RpcException> { client.send<String>("boom") }
                assertEquals(500, boom.status); assertTrue("secret" !in boom.message!!, "internal details must not leak to the caller")

                client.emit("user.created", UserCreated("u1", "Zed"))
                val deadline = System.currentTimeMillis() + 15_000
                while (Calculator.received.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(50)
                assertEquals(listOf("u1:Zed"), Calculator.received.toList(), "events reach @EventPattern handlers")

                val timeout = assertFailsWith<RpcException> { client.send<String>("slow", null, typeOfString, Duration.ofMillis(300)) }
                assertEquals(408, timeout.status)

                val pool = Executors.newFixedThreadPool(8)
                val results = (1..24).map { n -> pool.submit<Int?> { client.send<Int>("sum", listOf(n, n)) } }.map { it.get() }
                pool.shutdown()
                assertEquals((1..24).map { it * 2 }, results, "concurrent requests are matched to their own answers")
                if (spec.name == "tcp") {
                    val unknown = assertFailsWith<RpcException> { client.send<String>("no.such.pattern") }
                    assertEquals(404, unknown.status)
                }
            } finally { client.close(); running.close(); app.close() }
        }
    }

    private val typeOfString = kotlin.reflect.typeOf<String>()
}
