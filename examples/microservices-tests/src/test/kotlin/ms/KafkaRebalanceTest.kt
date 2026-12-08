package ms

import io.kest.core.Container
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
import kotlin.test.assertEquals

// Members of one group join and leave again and again while requests are being handled. Every rebalance takes partitions from a member that
// has handlers running and gives them to another. A member that leaves must answer the requests it has taken, not lose them to its own shutdown.
// Before the shutdown ordering fix, a leaving member closed its producer while its handlers were still answering: about one request in 25 got no reply.
// Needs the test broker (tools/test-infra.sh up brokers).

private const val RB_TOPIC = "kest.rebalance.work"
private const val RB_BOOTSTRAP = "localhost:59092"

@Handler class RebalanceService {
    @MessagePattern(RB_TOPIC) fun work(id: String): String { Thread.sleep(400); return "done $id" }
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

    @Test fun `a member that leaves a group during a rebalance answers the requests it has taken`() {
        assumeTrue(up, "kafka is not running (tools/test-infra.sh up brokers)")
        ensurePartitions(6)
        val group = "kest-rebalance-" + UUID.randomUUID()
        val calls = 200

        // each member is a whole application with its own consumer; every join or leave rebalances the partitions
        val members = mutableListOf<Pair<Container, RunningMicroservice>>()
        fun join() {
            val app = Kest.create<RebalanceModule>()
            members += app to app.microservice(KafkaServer(RB_BOOTSTRAP, group, concurrency = 3))
        }
        fun leave() { val (app, running) = members.removeAt(1); running.close(); app.close() }
        val client = ClientProxy(KafkaClient(RB_BOOTSTRAP), { members.first().first.get(Codec::class) }, Duration.ofSeconds(30))
        val pool = Executors.newFixedThreadPool(16)
        try {
            join()
            // requests keep arriving across the whole run, so the partitions that change hands always have work in flight
            val replies = (1..calls).map { n -> Thread.sleep(30); pool.submit<String> { client.send<String>(RB_TOPIC, "job$n") } }
            // sixteen joins and leaves, each member running for about 500 ms, so most leaves happen while batches are in flight
            repeat(16) { join(); Thread.sleep(500); leave(); Thread.sleep(500) }

            for ((i, f) in replies.withIndex()) assertEquals("done job${i + 1}", f.get(60, TimeUnit.SECONDS), "request ${i + 1} gets its reply")
        } finally {
            pool.shutdownNow(); client.close()
            members.forEach { (app, running) -> running.close(); app.close() }
        }
    }
}
