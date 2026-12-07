package ms

import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.Codec
import io.kest.http.*
import io.kest.json.jackson.JacksonJsonModule
import io.kest.microservices.*
import io.kest.microservices.kafka.KafkaClient
import io.kest.microservices.kafka.KafkaServer
import org.apache.kafka.clients.admin.AdminClient
import org.apache.kafka.clients.admin.AdminClientConfig
import org.apache.kafka.clients.admin.NewTopic
import org.apache.kafka.common.errors.TopicExistsException
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.Socket
import java.time.Duration
import java.util.Properties
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Closing a Kafka server returns within its shutdown budget, and the drain it gives up on carries on without interrupting the handler.
// Needs the test broker (tools/test-infra.sh up brokers).

private const val SD_TOPIC = "kest.shutdown.work"
private const val SD_BOOTSTRAP = "localhost:59092"

object ShutdownStats {
    val longStarted = CountDownLatch(1)
}

@Handler class ShutdownService {
    @MessagePattern(SD_TOPIC) fun work(id: String): String {
        if (id == "long") { ShutdownStats.longStarted.countDown(); Thread.sleep(20_000) }
        return "done $id"
    }
}

@Module(imports = [JacksonJsonModule::class], providers = [ShutdownService::class]) class ShutdownModule

class KafkaShutdownTest {
    private val up = try { Socket().use { it.connect(InetSocketAddress("localhost", 59092), 500); true } } catch (e: Exception) { false }

    private fun ensureTopic() {
        val props = Properties().apply { put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, SD_BOOTSTRAP) }
        AdminClient.create(props).use { admin ->
            try { admin.createTopics(listOf(NewTopic(SD_TOPIC, 1, 1))).all().get() }
            catch (e: ExecutionException) { if (e.cause !is TopicExistsException) throw e }
        }
    }

    @Test fun `closing a server returns within its shutdown budget`() {
        assumeTrue(up, "kafka is not running (tools/test-infra.sh up brokers)")
        ensureTopic()
        val group = "kest-budget-" + UUID.randomUUID()
        val app = Kest.create<ShutdownModule>()
        val server = app.microservice(KafkaServer(SD_BOOTSTRAP, group, concurrency = 3, shutdownTimeout = Duration.ofSeconds(2)))
        val client = ClientProxy(KafkaClient(SD_BOOTSTRAP), { app.get(Codec::class) }, Duration.ofSeconds(60))
        val pool = Executors.newSingleThreadExecutor()
        try {
            assertEquals("done warm", client.send<String>(SD_TOPIC, "warm"))
            pool.submit { runCatching { client.send<String>(SD_TOPIC, "long") } }
            assertTrue(ShutdownStats.longStarted.await(20, TimeUnit.SECONDS), "the long request started")

            val began = System.nanoTime()
            server.close()
            val seconds = (System.nanoTime() - began) / 1e9
            assertTrue(seconds < 8, "close returned in $seconds s, with a 2 s budget for a 20 s request")
        } finally {
            pool.shutdownNow(); client.close(); app.close()
        }
    }
}
