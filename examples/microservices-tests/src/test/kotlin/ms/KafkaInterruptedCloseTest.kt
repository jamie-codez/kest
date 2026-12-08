package ms

import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.Codec
import io.kest.json.jackson.JacksonJsonModule
import io.kest.microservices.*
import io.kest.microservices.kafka.KafkaClient
import io.kest.microservices.kafka.KafkaOptions
import org.apache.kafka.clients.admin.AdminClient
import org.apache.kafka.clients.admin.AdminClientConfig
import org.apache.kafka.clients.admin.NewTopic
import org.apache.kafka.common.errors.TopicExistsException
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.Duration
import java.util.Properties
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// A service that runs Kafka and TCP together is closed while Kafka waits for a handler in flight, and the close is interrupted in that wait.
// The TCP port must still be released, and the interrupt handed back to the caller. Needs the test broker (tools/test-infra.sh up brokers).

private const val IC_TOPIC = "kest.interrupted.close"
private const val IC_BOOTSTRAP = "localhost:59092"

object InterruptedClose {
    val started = CountDownLatch(1)
    val release = CountDownLatch(1)
}

@Handler class InterruptedCloseService {
    @MessagePattern(IC_TOPIC) fun work(id: String): String {
        InterruptedClose.started.countDown()
        InterruptedClose.release.await()
        return "done $id"
    }
}

@Module(imports = [JacksonJsonModule::class], providers = [InterruptedCloseService::class]) class InterruptedCloseModule

class KafkaInterruptedCloseTest {
    private val up = try { Socket().use { it.connect(InetSocketAddress("localhost", 59092), 500); true } } catch (e: Exception) { false }

    private fun ensureTopic() {
        val props = Properties().apply { put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, IC_BOOTSTRAP) }
        AdminClient.create(props).use { admin ->
            try { admin.createTopics(listOf(NewTopic(IC_TOPIC, 1, 1))).all().get() }
            catch (e: ExecutionException) { if (e.cause !is TopicExistsException) throw e }
        }
    }

    /** A port nothing is listening on now, for the TCP transport to bind. */
    private fun freePort(): Int = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { it.localPort }

    /** True when nothing listens on [port] any more: a fresh server can bind it. */
    private fun portFree(port: Int): Boolean = try {
        ServerSocket(port, 50, InetAddress.getByName("127.0.0.1")).use { true }
    } catch (e: IOException) { false }

    @Test fun `an interrupted close of Kafka and TCP still releases the TCP port`() {
        assumeTrue(up, "kafka is not running (tools/test-infra.sh up brokers)")
        ensureTopic()
        val host = Kest.create<InterruptedCloseModule>()
        val service = host.microservices()
        val port = freePort()
        service.connect(KafkaOptions(brokers = IC_BOOTSTRAP, groupId = "kest-interrupted-" + UUID.randomUUID(), concurrency = 2, shutdownTimeout = Duration.ofSeconds(30)))
        service.connect(TcpOptions(port, host = "127.0.0.1"))
        service.listen()
        val client = ClientProxy(KafkaClient(IC_BOOTSTRAP), { host.get(Codec::class) }, Duration.ofSeconds(60))
        val pool = Executors.newSingleThreadExecutor()
        val flagAfterClose = java.util.concurrent.atomic.AtomicBoolean(false)
        try {
            pool.submit { runCatching { client.send<String>(IC_TOPIC, "in-flight") } }
            assertTrue(InterruptedClose.started.await(20, TimeUnit.SECONDS), "the handler is in flight")

            val closer = Thread {
                service.close()
                flagAfterClose.set(Thread.currentThread().isInterrupted)
            }
            closer.start()
            // wait until the close is blocked in Kafka's drain, then interrupt it there
            val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (closer.state != Thread.State.TIMED_WAITING && closer.state != Thread.State.WAITING && System.nanoTime() < until) Thread.onSpinWait()
            closer.interrupt()
            InterruptedClose.release.countDown()     // the handler finishes, so the drain can
            closer.join(60_000)

            assertFalse(closer.isAlive, "close returns")
            assertTrue(flagAfterClose.get(), "the interrupt that reached close is handed back to the caller")
            assertTrue(portFree(port), "the TCP port is released after the interrupted close")
        } finally {
            InterruptedClose.release.countDown()
            pool.shutdownNow(); client.close(); host.close()
        }
    }
}
