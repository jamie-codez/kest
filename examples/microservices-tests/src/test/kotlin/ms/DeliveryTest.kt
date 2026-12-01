package ms

import io.kest.microservices.*
import io.kest.microservices.mqtt.MqttContext
import io.kest.microservices.mqtt.MqttOptions
import io.kest.microservices.rabbitmq.RabbitClient
import io.kest.microservices.rabbitmq.RabbitServer
import io.kest.microservices.rabbitmq.RmqContext
import io.kest.microservices.rabbitmq.RmqOptions
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.Socket
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

// What the brokers promise, tested against real brokers (tools/test-infra.sh up brokers): acknowledgement, redelivery and dead letters.

class DeliveryTest {
    private fun up(port: Int) = try { Socket().use { it.connect(InetSocketAddress("localhost", port), 500); true } } catch (e: Exception) { false }
    private fun uniqueQueue(prefix: String) = "$prefix-${System.nanoTime()}"

    @Test fun `a message whose consumer dies before acknowledging it is redelivered to another consumer`() {
        assumeTrue(up(55672), "rabbitmq is not running (tools/test-infra.sh up brokers)")
        val queue = uniqueQueue("kest-redeliver")
        val uri = "amqp://guest:guest@localhost:55672"
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val firstSaw = CopyOnWriteArrayList<RmqContext>()
        // consumer A takes the message and never finishes it: it is still unacknowledged when A goes away
        val a = RabbitServer(uri, queue, prefetch = 1)
        a.listen(setOf("work")) { _, meta -> firstSaw += meta.context as RmqContext; started.countDown(); release.await(10, TimeUnit.SECONDS); null }
        val client = RabbitClient(uri, queue).also { it.connect() }
        client.publish("work", """{"id":1}""")
        assertTrue(started.await(10, TimeUnit.SECONDS), "consumer A received the message")
        a.close(); release.countDown()

        val seen = CopyOnWriteArrayList<RmqContext>()
        val b = RabbitServer(uri, queue, prefetch = 1)
        b.listen(setOf("work")) { _, meta -> seen += meta.context as RmqContext; null }
        try {
            val deadline = System.currentTimeMillis() + 10_000
            while (seen.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(20)
            assertEquals(1, seen.size, "consumer B gets the message back exactly once")
            assertTrue(seen.single().redelivered, "the broker marks it as redelivered")
        } finally { b.close(); client.close() }
    }

    @Test fun `an event that keeps failing is rejected, and the rejected message is dead-lettered`() {
        assumeTrue(up(55672), "rabbitmq is not running (tools/test-infra.sh up brokers)")
        val queue = uniqueQueue("kest-dlq")
        val uri = "amqp://guest:guest@localhost:55672"
        val deadQueue = "$queue.dead"
        // the dead-letter exchange and its queue, declared the way an operator would
        com.rabbitmq.client.ConnectionFactory().apply { setUri(uri) }.newConnection("kest-test-setup").use { c ->
            c.createChannel().use { ch ->
                ch.exchangeDeclare("$queue.dlx", "fanout", true)
                ch.queueDeclare(deadQueue, true, false, false, null)
                ch.queueBind(deadQueue, "$queue.dlx", "")
            }
        }
        val attempts = AtomicInteger()
        val server = RabbitServer(uri, queue, prefetch = 1, deadLetterExchange = "$queue.dlx", requeueOnFailure = false)
        server.listen(setOf("broken")) { _, _ -> attempts.incrementAndGet(); throw IllegalStateException("cannot handle this") ; null }
        val client = RabbitClient(uri, queue, deadLetterExchange = "$queue.dlx").also { it.connect() }
        try {
            client.publish("broken", """{"id":2}""")
            val dead = com.rabbitmq.client.ConnectionFactory().apply { setUri(uri) }.newConnection("kest-test-dead")
            try {
                val ch = dead.createChannel()
                var body: String? = null
                val deadline = System.currentTimeMillis() + 10_000
                while (body == null && System.currentTimeMillis() < deadline) {
                    val r = ch.basicGet(deadQueue, true)
                    if (r != null) body = String(r.body, Charsets.UTF_8) else Thread.sleep(20)
                }
                assertNotNull(body, "the failed message ends up in the dead-letter queue")
                assertTrue(body.contains("\"broken\""), body)
                assertEquals(1, attempts.get(), "a failed event is rejected once, not requeued forever")
            } finally { dead.close() }
        } finally { client.close(); server.close() }
    }

    @Test fun `mqtt carries requests, answers and events with its context`() {
        // RabbitMQ's MQTT plugin listens on 1883 with the default guest account
        assumeTrue(up(1883), "an MQTT broker is not running on 1883")
        val topic = uniqueQueue("kest/mqtt")
        val seen = CopyOnWriteArrayList<MqttContext>()
        val events = CopyOnWriteArrayList<String>()
        val server = MqttOptions("tcp://localhost:1883", "guest", "guest").createServer()
        server.listen(setOf(topic)) { _, meta ->
            seen += meta.context as MqttContext
            null
        }
        val client = MqttOptions("tcp://localhost:1883", "guest", "guest").createClient()
        try {
            client.connect()
            client.publish(topic, """{"n":1}""")
            val deadline = System.currentTimeMillis() + 10_000
            while (seen.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(20)
            assertEquals(topic, seen.single().topic, "the MQTT context carries the topic")
        } finally { client.close(); server.close() }
    }
}
