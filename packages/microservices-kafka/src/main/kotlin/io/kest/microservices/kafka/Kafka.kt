package io.kest.microservices.kafka

import io.kest.core.Threads

import io.kest.microservices.*
import org.apache.kafka.clients.consumer.Consumer
import org.apache.kafka.clients.consumer.ConsumerRebalanceListener
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.serialization.StringDeserializer
import org.apache.kafka.common.serialization.StringSerializer
import java.time.Duration
import java.util.Properties
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.apache.kafka.clients.consumer.OffsetAndMetadata
import org.apache.kafka.common.header.Header

private fun producer(bootstrap: String) = KafkaProducer<String, String>(Properties().apply {
    put("bootstrap.servers", bootstrap); put("key.serializer", StringSerializer::class.java.name); put("value.serializer", StringSerializer::class.java.name); put("acks", "1")
})

private fun consumer(bootstrap: String, group: String, offsetReset: String) = KafkaConsumer<String, String>(Properties().apply {
    put("bootstrap.servers", bootstrap); put("group.id", group); put("key.deserializer", StringDeserializer::class.java.name); put("value.deserializer", StringDeserializer::class.java.name)
    put("auto.offset.reset", offsetReset); put("enable.auto.commit", "false"); put("allow.auto.create.topics", "true")
})

/** The Kafka context of a message: where it was read from. */
class KafkaContext(val topic: String, val partition: Int, val offset: Long, val key: String?, val headers: Map<String, String>)

/**
 * NestJS `KafkaOptions`: `{ brokers, groupId, fromBeginning }`. [deadLetterSuffix] names the topic a failed event is copied to (`orders.dlq`).
 * [retryAttempts] covers the first connection to the brokers.
 */
class KafkaOptions @JvmOverloads constructor(
    val brokers: String = "localhost:9092", val groupId: String = "kest-service", val fromBeginning: Boolean = false,
    val deadLetterSuffix: String = ".dlq", val retryAttempts: Int = 0, val retryDelay: Duration = Duration.ofSeconds(1),
    override val handlerRetry: HandlerRetry = HandlerRetry.NONE,
    /** How many partitions of a poll are handled at once (NestJS has no equivalent: one message at a time). 1 keeps the strict sequential order. */
    val concurrency: Int = 1,
    /** How long [KafkaServer.close] waits for the batches in flight. Keep it below the orchestrator's termination grace period, less the time the container's shutdown hooks need. */
    val shutdownTimeout: Duration = Duration.ofSeconds(20),
) : MicroserviceOptions {
    override fun createServer(): MicroserviceTransport = KafkaServer(brokers, groupId, fromBeginning, deadLetterSuffix, concurrency, shutdownTimeout)
    override fun createClient(): ClientTransport = KafkaClient(brokers)
}

/**
 * One topic per pattern, a consumer group per service (instances in a group share the work). Answers go to the caller's reply topic.
 *
 * Delivery is at least once. Offsets are committed by hand, after a message is handled, and records are handled in order on one thread.
 * A failed event is retried (see [HandlerRetry]), then copied to `<topic><deadLetterSuffix>` and committed, so one bad message cannot block
 * the partition. The consumer runs under a supervisor: if it fails, it is closed and created again, and it resumes from the last commit.
 * A group that has never read a topic starts at its END (NestJS `fromBeginning: false`) unless [fromBeginning] is set.
 *
 * With [concurrency] above 1, each poll's records are handled in parallel across partitions on a pool of that many threads. Records of
 * one partition are still handled in order. The consumer's own thread stays in the group while they run (it pauses its partitions and keeps
 * polling), commits each partition as it finishes, and waits for a partition's work before giving it up in a rebalance.
 */
class KafkaServer @JvmOverloads constructor(
    private val bootstrap: String = "localhost:9092", private val group: String = "kest-service",
    private val fromBeginning: Boolean = false, private val deadLetterSuffix: String = ".dlq", private val concurrency: Int = 1,
    private val shutdownTimeout: Duration = Duration.ofSeconds(20),
) : MicroserviceTransport {
    override val name = "kafka"
    private val running = AtomicBoolean(true)
    private val log = io.kest.core.Logger("KafkaServer")
    @Volatile private var producer: KafkaProducer<String, String>? = null
    @Volatile private var supervisor: io.kest.core.Supervisor? = null
    @Volatile private var pool: ExecutorService? = null
    // Counted down when the consumer thread that is current has closed its consumer. There is one per consumer thread: a restarted consumer
    // gets a new latch, so a thread that already exited cannot let close() skip the drain of its replacement.
    @Volatile private var consumerDone: CountDownLatch = CountDownLatch(0)
    // Creates the consumer each time the consumer thread starts (a restart creates a new one). Tests replace it to inject faults.
    internal var consumerFactory: (bootstrap: String, group: String, offsetReset: String) -> Consumer<String, String> = { b, g, r -> consumer(b, g, r) }

    override fun listen(patterns: Set<String>, handler: (String, MessageMeta) -> Sequence<String>?) {
        val p = producer(bootstrap); producer = p
        if (concurrency > 1) pool = Executors.newFixedThreadPool(concurrency) { r -> Thread(r, "kafka-worker-$group").apply { isDaemon = true } }
        val assigned = CountDownLatch(1)
        supervisor = startConsumer("kafka-consumer-$group") { sup ->
            val done = CountDownLatch(1).also { consumerDone = it }
            val c: Consumer<String, String> = consumerFactory(bootstrap, group, if (fromBeginning) "earliest" else "latest")
            try {
                // Used by this thread only. inFlight: the batch of each partition a worker is handling. carried: records a poll returned while
                // a batch ran. A rebalance can assign partitions the batch did not pause, and their records come back: they are kept, not dropped.
                val inFlight = HashMap<TopicPartition, java.util.concurrent.Future<Long>>()
                val carried = LinkedHashMap<TopicPartition, MutableList<ConsumerRecord<String, String>>>()
                c.subscribe(patterns.toList(), object : ConsumerRebalanceListener {
                    override fun onPartitionsRevoked(partitions: Collection<TopicPartition>) {
                        // A partition given up must not be replayed while its records are still being handled: wait for them. This consumer still owns
                        // the partition until this callback returns, so the records kept for it are handled here, in order, before it is given up.
                        // Otherwise they would be lost: nothing committed them, and a new owner with no commit starts at the end of the partition.
                        val commits = HashMap<TopicPartition, OffsetAndMetadata>()
                        for (tp in partitions) {
                            inFlight.remove(tp)?.let { f -> runCatching { f.get() }.getOrDefault(-1L).takeIf { it >= 0 }?.let { commits[tp] = OffsetAndMetadata(it) } }
                            val kept = carried.remove(tp) ?: continue
                            var next = -1L
                            for (r in kept) { deliver(r, handler, p); next = r.offset() + 1 }
                            commits[tp] = OffsetAndMetadata(next)
                        }
                        if (commits.isNotEmpty()) runCatching { c.commitSync(commits) }
                    }
                    // The consumer no longer owns a lost partition, so its kept records are not handled: the new owner reads them from the last
                    // commit. The default of this callback is onPartitionsRevoked, which would run handlers on records another consumer gets too.
                    override fun onPartitionsLost(partitions: Collection<TopicPartition>) {
                        for (tp in partitions) {
                            carried.remove(tp)
                            inFlight.remove(tp)?.let { f -> runCatching { f.get() } }
                        }
                    }
                    override fun onPartitionsAssigned(partitions: Collection<TopicPartition>) {
                        // Fix the start position NOW (it is otherwise worked out lazily at the first poll, after a message sent right after start-up could have gone by).
                        // A partition with no group commit yet is committed at that position: if its owner is lost before any record is handled, the next
                        // owner starts here, not at the end of the partition under the latest reset, and the lost records are read again.
                        // A failed lookup or commit throws out of the poll: the consumer is restarted and the partitions are assigned again. The start-up
                        // is reported ready only after the start positions are committed. A failed lookup is never taken for "no commit yet".
                        val starts = HashMap<TopicPartition, OffsetAndMetadata>()
                        for (tp in partitions) {
                            if (c.committed(setOf(tp))[tp] == null) starts[tp] = OffsetAndMetadata(c.position(tp))
                        }
                        if (starts.isNotEmpty()) c.commitSync(starts)
                        if (partitions.isNotEmpty()) assigned.countDown()
                    }
                })
                // Hands a poll's partitions to the workers and returns once every record of them, and of the records kept meanwhile, is handled.
                // The assigned partitions are paused, so no fetch moves on, while the consumer keeps polling: the group sees a live member, and a
                // rebalance is answered in time. Records a poll returns anyway are kept per partition, in order, and handled as the next batch.
                fun runBatches(first: Map<TopicPartition, List<ConsumerRecord<String, String>>>, workers: ExecutorService) {
                    var batch = first
                    c.pause(c.assignment())
                    try {
                        while (batch.isNotEmpty() && running.get()) {
                            for ((tp, list) in batch) inFlight[tp] = workers.submit(Callable {
                                var next = -1L
                                for (r in list) { deliver(r, handler, p); next = r.offset() + 1 }
                                next
                            })
                            // Runs until the batch is done even when the server is closing: the batch is committed, and only then is the consumer left.
                            while (inFlight.isNotEmpty()) {
                                sup.heartbeat()
                                for (r in c.poll(Duration.ofMillis(100))) carried.getOrPut(TopicPartition(r.topic(), r.partition())) { ArrayList() }.add(r)
                                c.pause(c.assignment())     // including partitions a rebalance has just assigned
                                val commits = HashMap<TopicPartition, OffsetAndMetadata>()
                                for ((tp, f) in inFlight.entries.toList()) if (f.isDone) {
                                    inFlight.remove(tp)
                                    runCatching { f.get() }.getOrDefault(-1L).takeIf { it >= 0 }?.let { commits[tp] = OffsetAndMetadata(it) }
                                }
                                if (commits.isNotEmpty()) c.commitSync(commits)
                            }
                            batch = carried.mapValues { it.value.toList() }
                            carried.clear()
                        }
                    } finally {
                        runCatching { c.resume(c.paused()) }
                    }
                }
                while (running.get()) {
                    sup.heartbeat()
                    val records = c.poll(Duration.ofMillis(200))
                    val workers = pool
                    if (workers == null) {
                        for (r in records) {
                            deliver(r, handler, p)
                            c.commitSync(mapOf(TopicPartition(r.topic(), r.partition()) to OffsetAndMetadata(r.offset() + 1)))
                        }
                    } else if (!records.isEmpty) {
                        runBatches(records.partitions().associateWith { tp -> records.records(tp).toList() }, workers)
                    }
                }
            } finally {
                runCatching { c.close(Duration.ofSeconds(2)) }
                done.countDown()
                // a drain that close() gave up waiting for still answers through this producer: it is closed when the drain is over
                if (!running.get()) runCatching { producer?.close(Duration.ofSeconds(2)) }
            }
        }
        check(assigned.await(60, TimeUnit.SECONDS)) { "Kafka consumer did not get partitions assigned" }
    }

    /** Handles one record: the handler, the answer (if it asked for one), and the dead letter (if it failed for good). Does not commit. */
    private fun deliver(r: ConsumerRecord<String, String>, handler: (String, MessageMeta) -> Sequence<String>?, p: KafkaProducer<String, String>) {
        val headers = r.headers().associate { h: Header -> h.key() to String(h.value() ?: ByteArray(0), Charsets.UTF_8) }
        val meta = MessageMeta(name, KafkaContext(r.topic(), r.partition(), r.offset(), r.key(), headers))
        val resp = try { handler(r.value(), meta) } catch (e: Throwable) { log.error("handler failed: $e"); null }
        // the answer goes out before the offset is committed: a crash in between means the request is handled again, never lost
        val replyTo = if (resp != null) Envelope.parse(r.value()).replyTo else null
        if (resp != null && replyTo != null) resp.forEach { answer -> runCatching { p.send(ProducerRecord(replyTo, r.key(), answer)).get(10, TimeUnit.SECONDS) } }
        if (!meta.succeeded) runCatching { p.send(ProducerRecord(r.topic() + deadLetterSuffix, r.key(), r.value())).get(10, TimeUnit.SECONDS) }
    }

    // A consumer that exits on purpose is not restarted (TRANSIENT): restarting it would join the group again after the close.
    private fun startConsumer(name: String, body: (io.kest.core.ProcessContext) -> Unit): io.kest.core.Supervisor =
        io.kest.core.Supervisor(name, maxRestarts = 20, withinSeconds = 60).add(io.kest.core.ChildSpec(name, io.kest.core.Restart.TRANSIENT, body)).also { it.start() }

    // Counted down once the release after close() is done: awaitDrained waits for it, so a drain that outlived close() is still waited for.
    @Volatile private var released: CountDownLatch = CountDownLatch(0)

    // Waits through interrupts: the container must not be destroyed while the drain still runs, so an interrupt does not end the wait.
    override fun awaitDrained() {
        var interrupted = false
        while (true) {
            try { released.await(); break } catch (e: InterruptedException) { interrupted = true }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }

    /**
     * Stops taking records and gives the consumer thread [shutdownTimeout] to finish: it completes the batches in flight, answers them, commits them
     * and leaves the group. Within that time the workers are shut down (not interrupted) and the producer is closed. When the time runs out, the drain
     * carries on in the background, and nothing is interrupted: a handler is not failed and sent to the dead-letter topic. A record that was not
     * committed is read again by the next owner of its partition. Keep the budget below the orchestrator's termination grace period, less the time its
     * container shutdown hooks need.
     */
    override fun close() {
        val deadline = System.nanoTime() + shutdownTimeout.toNanos()
        fun remaining(): Long = maxOf(0L, deadline - System.nanoTime())
        running.set(false)
        val drained = consumerDone
        val finished = CountDownLatch(1).also { released = it }
        // the supervisor, the worker pool and the producer are released once the drain is over, whether or not close() waited for it: a drain
        // that outlives the deadline must not leave its threads behind. The batches are finished by then, so the pool is shut down, not interrupted.
        fun release(wait: Long) {
            try {
                supervisor?.stop()
                pool?.shutdown()
                if (wait > 0) try { pool?.awaitTermination(wait, TimeUnit.NANOSECONDS) } catch (e: InterruptedException) { Thread.currentThread().interrupt() }
                runCatching { producer?.close(Duration.ofSeconds(2)) }
            } finally { finished.countDown() }
        }
        // an interrupted wait still schedules the release below: without it awaitDrained would never return
        val drainedInTime = try { drained.await(remaining(), TimeUnit.NANOSECONDS) } catch (e: InterruptedException) { Thread.currentThread().interrupt(); false }
        if (drainedInTime) release(remaining())
        else {
            log.error("Kafka consumer '$group' is still draining after $shutdownTimeout; the drain continues in the background")
            Thread({ drained.await(); release(0) }, "kafka-close-$group").apply { isDaemon = true }.start()
        }
    }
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
        Threads.start("kest-kafka-replies") {
            try { while (running.get()) for (r in c.poll(Duration.ofMillis(200))) pending.complete(r.key(), r.value()) } finally { runCatching { c.close() } }
        }
        check(assigned.await(60, TimeUnit.SECONDS)) { "Kafka reply consumer did not get partitions assigned" }
    }

    override fun request(pattern: String, id: String, dataJson: String, timeout: Duration, headers: Map<String, String>): String {
        val f = pending.expect(id)
        producer!!.send(ProducerRecord(pattern, id, Envelope.request(pattern, id, dataJson, replyTopic, headers))).get(10, TimeUnit.SECONDS)
        return pending.await(id, f, timeout)
    }

    override fun requestStream(pattern: String, id: String, dataJson: String, timeout: Duration, headers: Map<String, String>): Sequence<String> {
        val replies = pending.expectStream(id, timeout)
        producer!!.send(ProducerRecord(pattern, id, Envelope.request(pattern, id, dataJson, replyTopic, headers))).get(10, TimeUnit.SECONDS)
        return replies
    }

    override fun publish(pattern: String, dataJson: String, headers: Map<String, String>) { producer!!.send(ProducerRecord(pattern, null, Envelope.request(pattern, null, dataJson, null, headers))).get(10, TimeUnit.SECONDS) }
    override fun close() { running.set(false); runCatching { producer?.close(Duration.ofSeconds(2)) } }
}
