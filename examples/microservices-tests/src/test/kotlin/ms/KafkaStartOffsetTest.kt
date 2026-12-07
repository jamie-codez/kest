package ms

import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.*
import io.kest.microservices.*
import io.kest.microservices.kafka.KafkaServer
import org.apache.kafka.clients.admin.AdminClient
import org.apache.kafka.clients.admin.AdminClientConfig
import org.apache.kafka.clients.admin.NewTopic
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.errors.TopicExistsException
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Properties
import java.util.UUID
import java.util.concurrent.ExecutionException
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// A group that has never committed: once its consumer is assigned a partition, the partition has a committed start position. A new owner
// after a loss then starts there, not at the end of the partition (the `latest` reset), so records buffered by the lost owner are not skipped.
// Needs the test broker (tools/test-infra.sh up brokers).

private const val SO_TOPIC = "kest.start.offset"
private const val SO_BOOTSTRAP = "localhost:59092"

@Handler class StartOffsetService {
    @MessagePattern(SO_TOPIC) fun ping(x: String): String = x
}

@Module(imports = [io.kest.json.jackson.JacksonJsonModule::class], providers = [StartOffsetService::class]) class StartOffsetModule

class KafkaStartOffsetTest {
    private val up = try { Socket().use { it.connect(InetSocketAddress("localhost", 59092), 500); true } } catch (e: Exception) { false }

    @Test fun `a newly assigned partition of a group with no commits gets a committed start position`() {
        assumeTrue(up, "kafka is not running (tools/test-infra.sh up brokers)")
        val props = Properties().apply { put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, SO_BOOTSTRAP) }
        AdminClient.create(props).use { admin ->
            try { admin.createTopics(listOf(NewTopic(SO_TOPIC, 2, 1))).all().get() }
            catch (e: ExecutionException) { if (e.cause !is TopicExistsException) throw e }

            val group = "kest-start-" + UUID.randomUUID()
            val app = Kest.create<StartOffsetModule>()
            val running = app.microservice(KafkaServer(SO_BOOTSTRAP, group))
            try {
                // no record has been sent or handled: any committed offset here comes from the assignment alone
                val committed = admin.listConsumerGroupOffsets(group).partitionsToOffsetAndMetadata().get()
                val mine = committed.keys.filter { it.topic() == SO_TOPIC }
                assertEquals(setOf(TopicPartition(SO_TOPIC, 0), TopicPartition(SO_TOPIC, 1)), mine.toSet(),
                    "both assigned partitions have a committed start position, though nothing was handled")
                assertTrue(mine.all { committed[it]!!.offset() >= 0 }, "each start position is a real offset")
            } finally { running.close(); app.close() }
        }
    }
}
