package io.kest.queue

import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * A topic event bus, the fan-out counterpart of a work queue. Every subscriber of a topic receives every event published to it, so
 * two services that subscribe to `order.placed` both see the order; a work queue would hand it to only one worker.
 *
 * Each subscriber has its own thread and receives its events in publish order, so a slow subscriber never delays the others. A
 * failing delivery is retried [retries] times, [retryDelay] apart; after that the event goes to [deadLetters].
 */
class QueueEventBus @JvmOverloads constructor(
    val retries: Int = 3,
    val retryDelay: Duration = Duration.ofMillis(100),
) : AutoCloseable {

    /** An event that could not be delivered to one subscriber after all its retries. */
    data class DeadLetter(val topic: String, val subscriber: String, val payload: Any?, val error: String)

    /** Cancels one subscription: it receives no more events. */
    inner class Subscription internal constructor(private val subscriber: Subscriber) : AutoCloseable {
        val topic: String get() = subscriber.topic
        val name: String get() = subscriber.name
        override fun close() = unsubscribe(subscriber)
    }

    internal class Subscriber(val topic: String, val name: String, val handler: (Any?) -> Unit) {
        val inbox = LinkedBlockingQueue<Any?>()
        @Volatile var running = true
        lateinit var thread: Thread
    }

    private val topics = ConcurrentHashMap<String, CopyOnWriteArrayList<Subscriber>>()
    private val counter = AtomicInteger()
    private val dead = ConcurrentLinkedQueue<DeadLetter>()

    /** Events that no subscriber could deliver after all its retries. */
    val deadLetters: List<DeadLetter> get() = dead.toList()

    /** Subscribes [handler] to [topic]. [name] identifies the subscriber in dead letters and logs; it defaults to a unique name. */
    @JvmOverloads
    fun subscribe(topic: String, name: String = "subscriber-${counter.incrementAndGet()}", handler: (Any?) -> Unit): Subscription {
        val s = Subscriber(topic, name, handler)
        s.thread = Thread({ deliver(s) }, "eventbus-$topic-$name").apply { isDaemon = true; start() }
        topics.computeIfAbsent(topic) { CopyOnWriteArrayList() } += s
        return Subscription(s)
    }

    /** Hands [payload] to every subscriber of [topic]. Publishing to a topic with no subscribers drops the event, as a topic does. */
    fun publish(topic: String, payload: Any?) {
        topics[topic]?.forEach { it.inbox.put(payload) }
    }

    /** The number of live subscribers of [topic]. */
    fun subscribers(topic: String): Int = topics[topic]?.size ?: 0

    private fun unsubscribe(s: Subscriber) {
        s.running = false
        topics[s.topic]?.remove(s)
        s.inbox.offer(Unit)                 // wake the thread so it can see it has stopped
    }

    private fun deliver(s: Subscriber) {
        while (s.running) {
            val payload = s.inbox.poll(100, TimeUnit.MILLISECONDS) ?: continue
            if (!s.running) break
            var attempt = 0
            while (true) {
                attempt++
                try {
                    s.handler(payload)
                    break
                } catch (e: Throwable) {
                    if (attempt > retries) {
                        dead += DeadLetter(s.topic, s.name, payload, e.message ?: e.toString())
                        break
                    }
                    if (!retryDelay.isZero) Thread.sleep(retryDelay.toMillis())
                }
            }
        }
    }

    /** Stops every subscriber. Events still waiting in an inbox are not delivered. */
    override fun close() {
        topics.values.flatten().forEach { unsubscribe(it) }
        topics.clear()
    }
}
