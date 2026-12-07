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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals

// A second consumer joins a group while the first is handling records of several partitions. The rebalance takes partitions from the
// first consumer mid-batch: every request must still get its reply. A record kept for a revoked partition and dropped would time out.
// Needs the test broker (tools/test-infra.sh up brokers).

private const val RB_TOPIC = "kest.rebalance.work"
private const val RB_BOOTSTRAP = "localhost:59092"

object RebalanceStats { val handled = AtomicInteger() }

@Handler class RebalanceService {
    @MessagePattern(RB_TOPIC) fun work(id: String): String {
        Thread.sleep(150)
        RebalanceStats.handled.incrementAndGet()
        return "done $id"
    }
}

@Module(imports = [JacksonJsonModule::class], providers = [RebalanceService::class]) class RebalanceModule

class KafkaRebalanceTest {
    private val up = try { Socket().use { it.connect(InetSocketAddress("localhost", 59092), 500); true } } catch (e: Exception) { false }

    private fun ensurePartitions(n: Int) {
        val props = Properties().apply { put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, RB_BOOTSTRAP) }
        AdminClient.create(props).use { admin ->
            try { admin.createTopics(listOf(NewTopic(RB_TOPIC, n, 1))).all().get() }
            catch (e: ExecutionException) { if (e.cause !is TopicExistsException) throw e }
            val have = admin.describeTopics(listOf(RB_TOPIC)).allTopicNames().get()[RB_TOPIC]!!.partitions().size
            if (have < n) admin.createPartitions(mapOf(RB_TOPIC to NewPartitions.increaseTo(n))).all().get()
        }
    }

    @Test fun `members that join and leave the group mid-batch do not lose the records of the partitions they take`() {
        assumeTrue(up, "kafka is not running (tools/test-infra.sh up brokers)")
        ensurePartitions(6)
        RebalanceStats.handled.set(0)
        val group = "kest-rebalance-" + UUID.randomUUID()
        val calls = 120

        // each member is a whole application with its own consumer; every join or leave rebalances the partitions
        val members = mutableListOf<Pair<io.kest.core.Container, RunningMicroservice>>()
        fun join() {
            val app = Kest.create<RebalanceModule>()
            members += app to app.microservice(KafkaServer(RB_BOOTSTRAP, group, concurrency = 3))
        }
        fun leave() { val (app, running) = members.removeAt(1); running.close(); app.close() }
        val client = ClientProxy(KafkaClient(RB_BOOTSTRAP), { members.first().first.get(Codec::class) }, Duration.ofSeconds(60))
        val pool = Executors.newFixedThreadPool(12)
        try {
            join()
            // requests keep arriving across the joins and leave, so partitions that change hands still have records to hand over
            val replies = (1..calls).map { n -> Thread.sleep(25); pool.submit<String> { client.send<String>(RB_TOPIC, "job$n") } }

            // joins and a leave, spread over the run: several rebalances land while batches are in flight
            for ((threshold, step) in listOf<Pair<Int, () -> Unit>>(20 to ::join, 40 to ::join, 60 to ::join, 80 to ::leave)) {
                val until = System.currentTimeMillis() + 60_000
                while (RebalanceStats.handled.get() < threshold && System.currentTimeMillis() < until) Thread.sleep(20)
                step()
            }

            for ((i, f) in replies.withIndex()) assertEquals("done job${i + 1}", f.get(60, TimeUnit.SECONDS), "request ${i + 1} gets its reply: no record was lost in a rebalance")
        } finally {
            pool.shutdownNow(); client.close()
            members.forEach { (app, running) -> running.close(); app.close() }
        }
    }
}
