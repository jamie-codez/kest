package io.kest.microservices.kafka

import org.apache.kafka.clients.consumer.ConsumerRebalanceListener
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.clients.consumer.MockConsumer
import org.apache.kafka.clients.consumer.OffsetAndMetadata
import org.apache.kafka.clients.consumer.OffsetResetStrategy
import org.apache.kafka.common.KafkaException
import org.apache.kafka.common.TopicPartition
import java.time.Duration
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.*

private val TP = TopicPartition("kest.faults", 0)

/**
 * A consumer that runs without a broker. Its partition starts at [endOffset]. The first lookup of a committed offset and the first commit can be
 * made to fail, so the consumer thread's start-up fails and the supervisor restarts it. Every commit is recorded.
 */
private class FaultyConsumer(
    private val failFirstLookup: Boolean = false,
    private val failFirstCommit: Boolean = false,
    private val endOffset: Long = 5L,
) : MockConsumer<String, String>(OffsetResetStrategy.LATEST) {
    private var lookups = 0
    private var commitCalls = 0
    private var rebalanceListener: ConsumerRebalanceListener? = null
    val commits = ConcurrentLinkedQueue<Map<TopicPartition, OffsetAndMetadata>>()
    val listener: ConsumerRebalanceListener get() = checkNotNull(rebalanceListener)

    // Assigns TP and fires onPartitionsAssigned, as a real group join does, on the thread that subscribes.
    override fun subscribe(topics: Collection<String>, callback: ConsumerRebalanceListener) {
        super.subscribe(topics, callback)
        rebalanceListener = callback
        updateBeginningOffsets(mapOf(TP to 0L))
        updateEndOffsets(mapOf(TP to endOffset))
        rebalance(listOf(TP))
        seek(TP, endOffset)
        callback.onPartitionsAssigned(listOf(TP))
    }

    override fun committed(partitions: Set<TopicPartition>): MutableMap<TopicPartition, OffsetAndMetadata> {
        if (failFirstLookup && lookups++ == 0) throw KafkaException("lookup failed")
        return super.committed(partitions)
    }

    override fun commitSync(offsets: Map<TopicPartition, OffsetAndMetadata>) {
        if (failFirstCommit && commitCalls++ == 0) throw KafkaException("commit failed")
        commits.add(offsets.toMap())
        super.commitSync(offsets)
    }
}

class KafkaConsumerFaultsTest {
    @Test fun `a failed start-position commit restarts the consumer, and the next one commits the start position`() {
        val made = ConcurrentLinkedQueue<FaultyConsumer>()
        val server = KafkaServer("localhost:1", "faults-start-commit")
        server.consumerFactory = { _, _, _ -> FaultyConsumer(failFirstCommit = made.isEmpty()).also { made.add(it) } }
        server.listen(setOf("kest.faults"), { _, _ -> null })
        try {
            // listen() returns only once a consumer has its partitions assigned, so the restart has happened by now
            assertEquals(2, made.size, "the consumer should have been created again after the failed commit")
            assertEquals(5L, made.last().commits.last()[TP]?.offset(), "the start position is committed by the restarted consumer")
        } finally {
            server.close()
        }
    }

    @Test fun `a failed offset lookup restarts the consumer, and the next one commits the start position`() {
        val made = ConcurrentLinkedQueue<FaultyConsumer>()
        val server = KafkaServer("localhost:1", "faults-start-lookup")
        server.consumerFactory = { _, _, _ -> FaultyConsumer(failFirstLookup = made.isEmpty()).also { made.add(it) } }
        server.listen(setOf("kest.faults"), { _, _ -> null })
        try {
            assertEquals(2, made.size, "the consumer should have been created again after the failed lookup")
            // the failed lookup is not taken for "no commit yet": the first consumer committed nothing
            assertTrue(made.first().commits.isEmpty())
            assertEquals(5L, made.last().commits.last()[TP]?.offset())
        } finally {
            server.close()
        }
    }

    @Test fun `closing a restarted consumer waits for its batch in flight, and commits it`() {
        val made = ConcurrentLinkedQueue<FaultyConsumer>()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val handled = ConcurrentLinkedQueue<String>()
        val server = KafkaServer("localhost:1", "faults-restart-close", concurrency = 2, shutdownTimeout = Duration.ofSeconds(10))
        server.consumerFactory = { _, _, _ -> FaultyConsumer(failFirstLookup = made.isEmpty()).also { made.add(it) } }
        server.listen(setOf("kest.faults"), { payload, _ ->
            started.countDown()
            release.await()
            handled.add(payload)
            null
        })
        val second = made.last()
        assertEquals(2, made.size)
        second.addRecord(ConsumerRecord("kest.faults", 0, 5L, "k", "job1"))
        assertTrue(started.await(10, TimeUnit.SECONDS), "the handler should have started")
        Thread { Thread.sleep(300); release.countDown() }.start()

        server.close()

        assertEquals(listOf("job1"), handled.toList(), "close waits for the handler in flight")
        assertEquals(6L, second.commits.last()[TP]?.offset(), "the batch in flight is committed before the consumer leaves the group")
    }

    @Test fun `records kept for a lost partition are not handled, and the handler in flight is waited for`() {
        val consumer = FaultyConsumer()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val handled = ConcurrentLinkedQueue<String>()
        val server = KafkaServer("localhost:1", "faults-lost", concurrency = 2, shutdownTimeout = Duration.ofSeconds(10))
        server.consumerFactory = { _, _, _ -> consumer }
        server.listen(setOf("kest.faults"), { payload, _ ->
            started.countDown()
            release.await()
            handled.add(payload)
            null
        })
        consumer.addRecord(ConsumerRecord("kest.faults", 0, 5L, "k", "job1"))
        assertTrue(started.await(10, TimeUnit.SECONDS), "the handler should have started")
        // Polled while job1 is in flight: kept for the partition, not yet handled.
        consumer.addRecord(ConsumerRecord("kest.faults", 0, 6L, "k", "job2"))
        Thread.sleep(300)
        // The partition is lost: this consumer no longer owns it, so job2 must not be handled here.
        consumer.schedulePollTask { consumer.listener.onPartitionsLost(listOf(TP)) }
        Thread { Thread.sleep(300); release.countDown() }.start()

        server.close()

        assertEquals(listOf("job1"), handled.toList(), "only the handler in flight runs; the kept record of a lost partition is left to its next owner")
        val committedAfterStart = consumer.commits.drop(1).mapNotNull { it[TP]?.offset() }
        assertTrue(committedAfterStart.isEmpty(), "a lost partition is not committed past its start, but got $committedAfterStart")
    }

    @Test fun `a close that gives up at its deadline returns, and awaitDrained waits for the handler still in flight`() {
        val consumer = FaultyConsumer()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val handled = ConcurrentLinkedQueue<String>()
        val server = KafkaServer("localhost:1", "faults-drain-deadline", concurrency = 2, shutdownTimeout = Duration.ofMillis(200))
        server.consumerFactory = { _, _, _ -> consumer }
        server.listen(setOf("kest.faults"), { payload, _ ->
            started.countDown()
            release.await()
            handled.add(payload)
            null
        })
        consumer.addRecord(ConsumerRecord("kest.faults", 0, 5L, "k", "job1"))
        assertTrue(started.await(10, TimeUnit.SECONDS), "the handler should have started")

        server.close()                                       // returns at its deadline, with the handler still running
        assertTrue(handled.isEmpty(), "close gave up before the handler finished")

        val waiter = Thread { server.awaitDrained() }.apply { start() }
        Thread.sleep(300)
        assertTrue(waiter.isAlive, "awaitDrained must wait for the batch in flight, so the container is not destroyed under it")
        release.countDown()
        waiter.join(10_000)
        assertFalse(waiter.isAlive, "awaitDrained returns once the drain is over")
        assertEquals(listOf("job1"), handled.toList())
    }

    @Test fun `an interrupted close still schedules the release, so awaitDrained returns once the handler finishes`() {
        val consumer = FaultyConsumer()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val handled = ConcurrentLinkedQueue<String>()
        val server = KafkaServer("localhost:1", "faults-interrupt-close", concurrency = 2, shutdownTimeout = Duration.ofSeconds(30))
        server.consumerFactory = { _, _, _ -> consumer }
        server.listen(setOf("kest.faults"), { payload, _ ->
            started.countDown()
            release.await()
            handled.add(payload)
            null
        })
        consumer.addRecord(ConsumerRecord("kest.faults", 0, 5L, "k", "job1"))
        assertTrue(started.await(10, TimeUnit.SECONDS), "the handler should have started")

        val closer = Thread { server.close() }.apply { start() }
        Thread.sleep(200)
        closer.interrupt()                                   // close() is waiting for the drain when it is interrupted
        closer.join(10_000)
        assertFalse(closer.isAlive, "close returns when it is interrupted")

        val waiter = Thread { server.awaitDrained() }.apply { start() }
        Thread.sleep(200)
        assertTrue(waiter.isAlive, "awaitDrained waits for the handler in flight")
        release.countDown()
        waiter.join(10_000)
        assertFalse(waiter.isAlive, "awaitDrained returns once the drain is over")
        assertEquals(listOf("job1"), handled.toList())
    }
}
