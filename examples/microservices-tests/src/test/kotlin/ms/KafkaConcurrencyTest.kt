package ms

import io.kest.core.Kest
import io.kest.http.Codec
import io.kest.core.Module
import io.kest.http.*
import io.kest.json.jackson.JacksonJsonModule
import io.kest.microservices.*
import io.kest.microservices.kafka.KafkaClient
import io.kest.microservices.kafka.KafkaServer
import org.apache.kafka.clients.admin.AdminClient
import org.apache.kafka.clients.admin.AdminClientConfig
import org.apache.kafka.clients.admin.NewPartitions
import org.apache.kafka.clients.admin.NewTopic
import org.apache.kafka.common.errors.TopicExistsException
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.Socket
import java.time.Duration
import java.util.Properties
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// `KafkaOptions.concurrency`: records of different partitions are handled side by side, records of one partition in order.
// NestJS handles one Kafka message at a time per consumer; this is the JVM's extra. Needs the test broker (tools/test-infra.sh up brokers).

private const val CONC_TOPIC = "kest.conc.work"
private const val CONC_BOOTSTRAP = "localhost:59092"

object ConcStats {
    val inFlight = AtomicInteger(); val peak = AtomicInteger(); val handled = AtomicInteger()
    fun reset() { inFlight.set(0); peak.set(0); handled.set(0) }
}

@Handler class ConcService {
    @MessagePattern(CONC_TOPIC) fun work(id: String): String {
        val now = ConcStats.inFlight.incrementAndGet()
        ConcStats.peak.accumulateAndGet(now, ::maxOf)
        try { Thread.sleep(300); return "done $id" }
        finally { ConcStats.inFlight.decrementAndGet(); ConcStats.handled.incrementAndGet() }
    }
}

@Module(imports = [JacksonJsonModule::class], providers = [ConcService::class]) class ConcModule

class KafkaConcurrencyTest {
    private val up = try { Socket().use { it.connect(InetSocketAddress("localhost", 59092), 500); true } } catch (e: Exception) { false }

    /** The topic must have several partitions for the test to mean anything; the test broker's topic is created or grown here. */
    private fun ensurePartitions(n: Int) {
        val props = Properties().apply { put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, CONC_BOOTSTRAP) }
        AdminClient.create(props).use { admin ->
            try { admin.createTopics(listOf(NewTopic(CONC_TOPIC, n, 1))).all().get() }
            catch (e: ExecutionException) { if (e.cause !is TopicExistsException) throw e }
            val have = admin.describeTopics(listOf(CONC_TOPIC)).allTopicNames().get()[CONC_TOPIC]!!.partitions().size
            if (have < n) admin.createPartitions(mapOf(CONC_TOPIC to NewPartitions.increaseTo(n))).all().get()
        }
    }

    /** Sends [calls] requests at once and returns the peak number of handler calls that ran together. */
    private fun peakFor(concurrency: Int, calls: Int): Int {
        ensurePartitions(4)
        ConcStats.reset()
        val app = Kest.create<ConcModule>()
        val server = KafkaServer(CONC_BOOTSTRAP, "kest-conc-" + UUID.randomUUID(), concurrency = concurrency)
        val running = app.microservice(server)
        val client = ClientProxy(KafkaClient(CONC_BOOTSTRAP), { app.get(Codec::class) }, Duration.ofSeconds(60))
        val pool = Executors.newFixedThreadPool(calls)
        try {
            val replies = (1..calls).map { n -> pool.submit<String> { client.send<String>(CONC_TOPIC, "job$n") } }
            for ((i, f) in replies.withIndex()) assertEquals("done job${i + 1}", f.get(), "every request gets its own reply")
            assertEquals(calls, ConcStats.handled.get(), "every record is handled once")
            return ConcStats.peak.get()
        } finally { pool.shutdownNow(); client.close(); running.close(); app.close() }
    }

    @Test fun `concurrency 1 handles one record at a time, as NestJS does`() {
        assumeTrue(up, "kafka is not running (tools/test-infra.sh up brokers)")
        assertEquals(1, peakFor(concurrency = 1, calls = 12), "the default keeps the sequential order")
    }

    @Test fun `concurrency 4 handles records of different partitions side by side`() {
        assumeTrue(up, "kafka is not running (tools/test-infra.sh up brokers)")
        val peak = peakFor(concurrency = 4, calls = 16)
        assertTrue(peak >= 2, "records on different partitions ran together (peak $peak)")
        assertTrue(peak <= 4, "never more than the configured concurrency (peak $peak)")
    }
}
