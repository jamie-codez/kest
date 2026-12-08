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
import org.apache.kafka.clients.admin.NewTopic
import org.apache.kafka.clients.admin.OffsetSpec
import org.apache.kafka.common.TopicPartition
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

// The owner of a partition goes away before it handles a record, and a request is sent while nobody owns the partition. The next owner must
// still get that request: the group's start position was committed when the owner was assigned the partition, and the next owner starts there,
// not at the end of the partition (the `latest` reset). Before that commit, the request was skipped and never answered.
// Needs the test broker (tools/test-infra.sh up brokers).

private const val LP_TOPIC = "kest.lost.partition"
private const val LP_BOOTSTRAP = "localhost:59092"

@Handler class LostPartitionService {
    @MessagePattern(LP_TOPIC) fun work(id: String): String = "done $id"
}

@Module(imports = [JacksonJsonModule::class], providers = [LostPartitionService::class]) class LostPartitionModule

class KafkaLostPartitionTest {
    private val up = try { Socket().use { it.connect(InetSocketAddress("localhost", 59092), 500); true } } catch (e: Exception) { false }

    private fun endOffset(admin: AdminClient, tp: TopicPartition): Long =
        admin.listOffsets(mapOf(tp to OffsetSpec.latest())).partitionResult(tp).get().offset()

    @Test fun `a request sent while a partition has no owner is answered by the next owner`() {
        assumeTrue(up, "kafka is not running (tools/test-infra.sh up brokers)")
        val props = Properties().apply { put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, LP_BOOTSTRAP) }
        AdminClient.create(props).use { admin ->
            try { admin.createTopics(listOf(NewTopic(LP_TOPIC, 1, 1))).all().get() }
            catch (e: ExecutionException) { if (e.cause !is TopicExistsException) throw e }
            val tp = TopicPartition(LP_TOPIC, 0)
            val group = "kest-lost-" + UUID.randomUUID()

            // the first owner is assigned the partition, then leaves before it handles anything
            val first = Kest.create<LostPartitionModule>()
            val owner = first.microservice(KafkaServer(LP_BOOTSTRAP, group))
            owner.close(); first.close()

            val clientApp: Container = Kest.create<LostPartitionModule>()
            val client = ClientProxy(KafkaClient(LP_BOOTSTRAP), { clientApp.get(Codec::class) }, Duration.ofSeconds(60))
            val pool = Executors.newSingleThreadExecutor()
            try {
                // the request is appended to the partition while nobody owns it
                val before = endOffset(admin, tp)
                val reply = pool.submit<String> { client.send<String>(LP_TOPIC, "job1") }
                val until = System.currentTimeMillis() + 30_000
                while (endOffset(admin, tp) <= before) { check(System.currentTimeMillis() < until) { "the request was not appended"}; Thread.sleep(50) }

                // the next owner joins and must answer it
                val next = Kest.create<LostPartitionModule>()
                val successor = next.microservice(KafkaServer(LP_BOOTSTRAP, group))
                try {
                    assertEquals("done job1", reply.get(30, TimeUnit.SECONDS), "the next owner reads the request sent while the partition had no owner")
                } finally { successor.close(); next.close() }
            } finally { pool.shutdownNow(); client.close(); clientApp.close() }
        }
    }
}
