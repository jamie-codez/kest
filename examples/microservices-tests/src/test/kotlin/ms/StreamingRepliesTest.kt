package ms

import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.Codec
import io.kest.json.jackson.JacksonJsonModule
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
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

// A handler that returns a Sequence answers with a streamed reply: each item is sent as it is produced.
@Handler class CountHandler {
    @MessagePattern("count") fun count(n: Int): Sequence<Int> = (1..n).asSequence()
    @MessagePattern("nothing") fun nothing(): Sequence<Int> = emptySequence()
    @MessagePattern("breaks") fun breaks(): Sequence<Int> = sequence { yield(1); yield(2); throw IllegalStateException("boom part way") }
}

@Module(imports = [JacksonJsonModule::class], providers = [CountHandler::class])
class CountModule

/** The same streamed-reply checks on every transport. */
class StreamingRepliesTest {
    private class Spec(val name: String, val port: Int, val server: () -> MicroserviceTransport, val client: () -> ClientTransport)
    private val run = UUID.randomUUID().toString().take(8)
    private val specs = listOf(
        Spec("redis", 56379, { RedisServer("localhost", 56379) }, { RedisClient("localhost", 56379) }),
        Spec("nats", 54222, { NatsServer("nats://localhost:54222") }, { NatsClient("nats://localhost:54222") }),
        Spec("mqtt", 51883, { MqttServer("tcp://localhost:51883") }, { MqttClientTransport("tcp://localhost:51883") }),
        Spec("rabbitmq", 55672, { RabbitServer("amqp://guest:guest@localhost:55672", "kest-stream-$run") }, { RabbitClient("amqp://guest:guest@localhost:55672", "kest-stream-$run") }),
        Spec("kafka", 59092, { KafkaServer("localhost:59092", "kest-stream-$run") }, { KafkaClient("localhost:59092") }),
    )

    private fun reachable(port: Int) = try { Socket().use { it.connect(InetSocketAddress("localhost", port), 500); true } } catch (e: Exception) { false }

    private fun check(name: String, server: MicroserviceTransport, client: () -> ClientTransport) {
        val app = Kest.create<CountModule>()
        val running = app.microservice(server)
        val proxy = ClientProxy(client(), { app.get(Codec::class) }, Duration.ofSeconds(20))
        try {
            assertEquals(listOf(1, 2, 3, 4), proxy.stream<Int>("count", 4).toList(), "$name: every item arrives, in order")
            assertEquals(emptyList<Int?>(), proxy.stream<Int>("nothing").toList(), "$name: an empty stream ends at once")
            val got = mutableListOf<Int>()
            val failure = assertFailsWith<RpcException> { proxy.stream<Int>("breaks").forEach { got += it!! } }
            assertEquals(listOf(1, 2), got, "$name: the items before the failure arrive")
            assertTrue(failure.message!!.contains("Streamed answer failed"), "$name: the caller gets the failure: ${failure.message}")
            assertEquals(1, proxy.send<Int>("count", 3), "$name: send on a streamed handler gives its first item")
        } finally { running.close(); app.close() }
    }

    @TestFactory
    fun `a streamed reply arrives item by item on every transport`(): List<DynamicTest> {
        val tcp = DynamicTest.dynamicTest("tcp") {
            val server = TcpServer(0, "127.0.0.1")
            // the client is built once the server listens, so the port it connects to is the bound one
            check("tcp", server) { TcpClient("127.0.0.1", server.boundPort) }
        }
        val brokers = specs.map { spec -> DynamicTest.dynamicTest(spec.name) {
            assumeTrue(reachable(spec.port), "${spec.name} is not running (tools/test-infra.sh up brokers)")
            check(spec.name, spec.server()) { spec.client() }
        } }
        return listOf(tcp) + brokers
    }
}
