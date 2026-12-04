package io.kest.microservices.redis

import io.kest.core.Threads

import io.kest.microservices.*
import redis.clients.jedis.Jedis
import redis.clients.jedis.JedisPool
import redis.clients.jedis.JedisPubSub
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Subscribes to [channels] and keeps doing so: when the connection drops (a restart, a failover, a network break) it reconnects with a growing pause and subscribes again.
 * The constructor returns once the first subscription is confirmed; [stop] ends the loop.
 */
internal class ResilientSubscriber(
    private val host: String, private val port: Int, private val password: String?, private val channels: Array<String>,
    private val handler: (String, String) -> Unit, threadName: String,
) {
    @Volatile private var closed = false
    @Volatile private var supervisor: io.kest.core.Supervisor? = null
    @Volatile private var current: Jedis? = null
    @Volatile private var pubsub: JedisPubSub? = null
    private val first = CountDownLatch(1)

    init {
        supervisor = io.kest.core.supervisedThread(threadName, maxRestarts = 50, withinSeconds = 60) {
            var pause = 200L
            while (!closed) {
                val j: Jedis? = try { Jedis(host, port).also { c -> password?.let { c.auth(it) } } } catch (e: Exception) { null }
                if (j == null) { nap(pause); pause = minOf(pause * 2, 3000); continue }
                current = j
                val ps = object : JedisPubSub() {
                    override fun onSubscribe(channel: String, subscribedChannels: Int) { pause = 200L; if (subscribedChannels == channels.size) first.countDown() }
                    override fun onMessage(channel: String, message: String) { handler(channel, message) }
                }
                pubsub = ps
                try { j.subscribe(ps, *channels) } catch (e: Exception) { /* connection lost or closed: go round again */ }
                runCatching { j.close() }
                if (!closed) { nap(pause); pause = minOf(pause * 2, 3000) }
            }
        }
        check(first.await(10, TimeUnit.SECONDS)) { "Redis subscriptions did not become ready" }
    }

    private fun nap(ms: Long) { try { Thread.sleep(ms) } catch (_: InterruptedException) { } }
    fun stop() { closed = true; supervisor?.stop(); runCatching { pubsub?.unsubscribe() }; runCatching { current?.close() } }
}

/** The Redis context of a message: the channel it arrived on and the channel its answer goes to. */
class RedisContext(val channel: String, val replyTo: String?)

/** NestJS `RedisOptions`: `{ host, port, password }`. Redis reconnects by itself, so there are no retry settings. */
class RedisOptions @JvmOverloads constructor(
    val host: String = "localhost", val port: Int = 6379, val password: String? = null,
    override val handlerRetry: io.kest.microservices.HandlerRetry = io.kest.microservices.HandlerRetry.NONE,
) : io.kest.microservices.MicroserviceOptions {
    override fun createServer(): MicroserviceTransport = RedisServer(host, port, password)
    override fun createClient(): io.kest.microservices.ClientTransport = RedisClient(host, port, password)
}

/** One channel per pattern; answers go to the `replyTo` channel the caller names (default `<pattern>.reply`, as in NestJS). Reconnects and resubscribes after a Redis restart. */
class RedisServer @JvmOverloads constructor(private val host: String = "localhost", private val port: Int = 6379, private val password: String? = null) : MicroserviceTransport {
    override val name = "redis"
    private var subscriber: ResilientSubscriber? = null
    private val pool by lazy { JedisPool(host, port) }

    override fun listen(patterns: Set<String>, handler: (String, MessageMeta) -> Sequence<String>?) {
        if (patterns.isEmpty()) return
        subscriber = ResilientSubscriber(host, port, password, patterns.toTypedArray(), { channel, message ->
            Threads.start {
                try {
                    val replyTo = Envelope.parse(message).replyTo ?: "$channel.reply"
                    val meta = MessageMeta(name, RedisContext(channel, replyTo))
                    val resp = handler(message, meta)
                    resp?.forEach { answer -> pool.resource.use { it.publish(replyTo, answer) } }
                    meta.settle()
                } catch (e: Exception) { io.kest.core.Logger("RedisServer").error("Handler error: $e") }
            }
        }, "kest-redis-subscriber")
    }

    override fun close() { runCatching { subscriber?.stop() }; runCatching { pool.close() } }
}

class RedisClient @JvmOverloads constructor(private val host: String = "localhost", private val port: Int = 6379, private val password: String? = null) : io.kest.microservices.ClientTransport {
    override val name = "redis"
    private val pending = PendingRequests()
    private val replyChannel = "kest.reply." + UUID.randomUUID()
    private val pool by lazy { JedisPool(host, port) }
    private var subscriber: ResilientSubscriber? = null

    @Synchronized override fun connect() {
        if (subscriber != null) return
        subscriber = ResilientSubscriber(host, port, password, arrayOf(replyChannel), { _, message -> Envelope.parse(message).let { pending.complete(it.id, message) } }, "kest-redis-replies")
    }

    override fun request(pattern: String, id: String, dataJson: String, timeout: Duration, headers: Map<String, String>): String {
        val f = pending.expect(id)
        pool.resource.use { it.publish(pattern, Envelope.request(pattern, id, dataJson, replyChannel, headers)) }
        return pending.await(id, f, timeout)
    }

    override fun requestStream(pattern: String, id: String, dataJson: String, timeout: Duration, headers: Map<String, String>): Sequence<String> {
        val replies = pending.expectStream(id, timeout)
        pool.resource.use { it.publish(pattern, Envelope.request(pattern, id, dataJson, replyChannel, headers)) }
        return replies
    }

    override fun publish(pattern: String, dataJson: String, headers: Map<String, String>) { pool.resource.use { it.publish(pattern, Envelope.request(pattern, null, dataJson, null, headers)) } }
    override fun close() { runCatching { subscriber?.stop() }; runCatching { pool.close() } }
}
