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
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Kills each real broker (docker restart) while a server and a client are connected, and checks that they carry on without being restarted. */
class FailoverTest {
    private class Spec(val name: String, val container: String, val port: Int, val server: () -> MicroserviceTransport, val client: () -> ClientTransport)
    private val run = UUID.randomUUID().toString().take(8)
    private val specs = listOf(
        Spec("redis", "kest-test-redis", 56379, { RedisServer("localhost", 56379) }, { RedisClient("localhost", 56379) }),
        Spec("nats", "kest-test-nats", 54222, { NatsServer("nats://localhost:54222") }, { NatsClient("nats://localhost:54222") }),
        Spec("mqtt", "kest-test-mqtt", 51883, { MqttServer("tcp://localhost:51883") }, { MqttClientTransport("tcp://localhost:51883") }),
        Spec("rabbitmq", "kest-test-rabbit", 55672, { RabbitServer("amqp://guest:guest@localhost:55672", "kest-fo-$run") }, { RabbitClient("amqp://guest:guest@localhost:55672", "kest-fo-$run") }),
        Spec("kafka", "kest-test-kafka", 59092, { KafkaServer("localhost:59092", "kest-fo-$run") }, { KafkaClient("localhost:59092") }),
    )
    private fun up(port: Int) = try { Socket().use { it.connect(InetSocketAddress("localhost", port), 500); true } } catch (e: Exception) { false }
    private fun docker(vararg a: String) = ProcessBuilder(listOf("docker") + a).redirectErrorStream(true).start().also { it.inputStream.readAllBytes() }.waitFor()

    @TestFactory
    fun `servers and clients survive a broker restart`(): List<DynamicTest> = specs.map { spec ->
        DynamicTest.dynamicTest(spec.name) {
            assumeTrue(up(spec.port), "${spec.name} is not running (tools/test-infra.sh up brokers)")
            val app = Kest.create<ServiceModule>()
            val running = app.microservice(spec.server())
            val client = ClientProxy(spec.client(), { app.get(Codec::class) }, Duration.ofSeconds(5))
            try {
                assertEquals(6, client.send<Int>("sum", listOf(1, 2, 3)), "[${spec.name}] works before the restart")
                docker("restart", spec.container)
                val deadline = System.currentTimeMillis() + 90_000
                while (!up(spec.port) && System.currentTimeMillis() < deadline) Thread.sleep(500)
                assertTrue(up(spec.port), "[${spec.name}] the broker came back")
                // the same server and client objects must recover on their own
                var recovered: Int? = null; var last: Throwable? = null
                val until = System.currentTimeMillis() + 60_000
                while (recovered == null && System.currentTimeMillis() < until) {
                    try { recovered = client.send<Int>("sum", listOf(4, 5)) } catch (e: Throwable) { last = e; Thread.sleep(1000) }
                }
                assertEquals(9, recovered, "[${spec.name}] request/response works again after the restart (last error: $last)")
            } finally { runCatching { client.close() }; runCatching { running.close() }; app.close() }
        }
    }
}
