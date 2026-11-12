package io.kest.microservices.kafka

import io.kest.microservices.*
import org.apache.kafka.clients.consumer.ConsumerRebalanceListener
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.serialization.StringDeserializer
import org.apache.kafka.common.serialization.StringSerializer
import java.time.Duration
import java.util.Properties
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private fun producer(bootstrap: String) = KafkaProducer<String, String>(Properties().apply {
    put("bootstrap.servers", bootstrap); put("key.serializer", StringSerializer::class.java.name); put("value.serializer", StringSerializer::class.java.name); put("acks", "1")
})

private fun consumer(bootstrap: String, group: String, offsetReset: String) = KafkaConsumer<String, String>(Properties().apply {
    put("bootstrap.servers", bootstrap); put("group.id", group); put("key.deserializer", StringDeserializer::class.java.name); put("value.deserializer", StringDeserializer::class.java.name)
    put("auto.offset.reset", offsetReset); put("enable.auto.commit", "true"); put("allow.auto.create.topics", "true")
})

/**
 * One topic per pattern, a consumer [group] per service (instances in a group share the work). Answers go to the caller's reply topic.
 * A group that has never read a topic starts at its END (NestJS `fromBeginning: false`): requests and events sent before the service existed are not replayed.
 * Set [fromBeginning] to read the whole retained topic instead (for event processing that must see history). A group that has committed offsets always resumes where it stopped.
 */
class KafkaServer @JvmOverloads constructor(private val bootstrap: String = "localhost:9092", private val group: String = "kest-service", private val fromBeginning: Boolean = false) : MicroserviceTransport {
    override val name = "kafka"
    private val running = AtomicBoolean(true)
    private var consumer: KafkaConsumer<String, String>? = null
    private var producer: KafkaProducer<String, String>? = null

    override fun listen(patterns: Set<String>, handler: (String) -> String?) {
        if (patterns.isEmpty()) return
        val c = consumer(bootstrap, group, if (fromBeginning) "earliest" else "latest"); consumer = c
        val p = producer(bootstrap); producer = p
        val assigned = CountDownLatch(1)
        c.subscribe(patterns.toList(), object : ConsumerRebalanceListener {
            override fun onPartitionsRevoked(partitions: Collection<TopicPartition>) {}
            override fun onPartitionsAssigned(partitions: Collection<TopicPartition>) {
                // fix the start position NOW (it is otherwise worked out lazily at the first poll, after a message sent right after start-up could have gone by)
                partitions.forEach { runCatching { c.position(it) } }
                if (partitions.isNotEmpty()) assigned.countDown()
            }
        })
        Thread.ofVirtual().name("kest-kafka-consumer").start {
            try {
                while (running.get()) {
                    for (r in c.poll(Duration.ofMillis(200))) Thread.ofVirtual().start {
                        try {
                            val resp = handler(r.value()) ?: return@start
                            val parsed = Envelope.parse(r.value())
                            val replyTo = parsed.replyTo ?: return@start
                            p.send(ProducerRecord(replyTo, parsed.id, resp))
                        } catch (e: Exception) { io.kest.core.Logger("KafkaServer").error("Handler error: $e") }
                    }
                }
            } catch (e: Exception) { if (running.get()) io.kest.core.Logger("KafkaServer").error("Consumer stopped: $e") } finally { runCatching { c.close() } }
        }
        check(assigned.await(60, TimeUnit.SECONDS)) { "Kafka consumer did not get partitions assigned" }
    }

    override fun close() { running.set(false); runCatching { producer?.close(Duration.ofSeconds(2)) } }
}

class KafkaClient @JvmOverloads constructor(private val bootstrap: String = "localhost:9092") : ClientTransport {
    override val name = "kafka"
    private val pending = PendingRequests()
    private val replyTopic = "kest.reply." + UUID.randomUUID()
    private val running = AtomicBoolean(true)
    private var producer: KafkaProducer<String, String>? = null

    @Synchronized override fun connect() {
        if (producer != null) return
        producer = producer(bootstrap)
        val c = consumer(bootstrap, "kest-client-" + UUID.randomUUID(), "earliest")
        val assigned = CountDownLatch(1)
        c.subscribe(listOf(replyTopic), object : ConsumerRebalanceListener {
            override fun onPartitionsRevoked(partitions: Collection<TopicPartition>) {}
            override fun onPartitionsAssigned(partitions: Collection<TopicPartition>) { if (partitions.isNotEmpty()) assigned.countDown() }
        })
        Thread.ofVirtual().name("kest-kafka-replies").start {
            try { while (running.get()) for (r in c.poll(Duration.ofMillis(200))) pending.complete(r.key(), r.value()) } finally { runCatching { c.close() } }
        }
        check(assigned.await(60, TimeUnit.SECONDS)) { "Kafka reply consumer did not get partitions assigned" }
    }

    override fun request(pattern: String, id: String, dataJson: String, timeout: Duration, headers: Map<String, String>): String {
        val f = pending.expect(id)
        producer!!.send(ProducerRecord(pattern, id, Envelope.request(pattern, id, dataJson, replyTopic, headers))).get(10, TimeUnit.SECONDS)
        return pending.await(id, f, timeout)
    }

    override fun publish(pattern: String, dataJson: String, headers: Map<String, String>) { producer!!.send(ProducerRecord(pattern, null, Envelope.request(pattern, null, dataJson, null, headers))).get(10, TimeUnit.SECONDS) }
    override fun close() { running.set(false); runCatching { producer?.close(Duration.ofSeconds(2)) } }
}
