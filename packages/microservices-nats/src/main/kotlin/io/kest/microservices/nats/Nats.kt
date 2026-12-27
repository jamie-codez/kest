package io.kest.microservices.nats

import io.kest.core.Threads

import io.kest.microservices.*
import io.nats.client.Connection
import io.nats.client.Nats
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** The NATS context of a message: the subject it was published on and the queue group it was delivered through (if any). */
class NatsContext(val subject: String, val queue: String?)

/** NestJS `NatsOptions`: `{ servers, queue }`. NATS reconnects by itself; [retryAttempts] covers the first connection. */
class NatsOptions @JvmOverloads constructor(
    val url: String = "nats://localhost:4222", val queue: String? = null,
    val retryAttempts: Int = 0, val retryDelay: Duration = Duration.ofSeconds(1),
    override val handlerRetry: HandlerRetry = HandlerRetry.NONE,
) : MicroserviceOptions {
    override fun createServer(): MicroserviceTransport = NatsServer(url, queue, retryAttempts, retryDelay)
    override fun createClient(): ClientTransport = NatsClient(url, retryAttempts, retryDelay)
}

/**
 * One subject per pattern; requests use NATS' own request/reply. Give several instances the same [queue] to load-balance requests.
 * Core NATS does not store messages, so a message that arrives while no instance is listening is lost (use JetStream for that).
 */
class NatsServer @JvmOverloads constructor(
    private val url: String = "nats://localhost:4222", private val queue: String? = null,
    private val retryAttempts: Int = 0, private val retryDelay: Duration = Duration.ofSeconds(1),
) : MicroserviceTransport {
    override val name = "nats"
    private var conn: Connection? = null
    private val log = io.kest.core.Logger("NatsServer")

    override fun listen(patterns: Set<String>, handler: (String, MessageMeta) -> Sequence<String>?) {
        val c = withRetries("connecting to NATS at $url", retryAttempts, retryDelay) { Nats.connect(url) }; conn = c
        val d = c.createDispatcher()
        for (p in patterns) {
            val h = io.nats.client.MessageHandler { msg ->
                Threads.start {
                    try {
                        val meta = MessageMeta(name, NatsContext(msg.subject, queue))
                        val resp = handler(String(msg.data, Charsets.UTF_8), meta)
                        val replyTo = msg.replyTo
                        if (resp != null && replyTo != null) resp.forEach { c.publish(replyTo, it.toByteArray(Charsets.UTF_8)) }
                        meta.settle()
                    } catch (e: Exception) { log.error("Handler error: $e") }
                }
            }
            if (queue != null) d.subscribe(p, queue, h) else d.subscribe(p, h)
        }
        c.flush(Duration.ofSeconds(5))
    }

    override fun close() { runCatching { conn?.close() } }
}

class NatsClient @JvmOverloads constructor(
    private val url: String = "nats://localhost:4222",
    private val retryAttempts: Int = 0, private val retryDelay: Duration = Duration.ofSeconds(1),
) : ClientTransport {
    override val name = "nats"
    private var conn: Connection? = null
    @Synchronized override fun connect() { if (conn == null) conn = withRetries("connecting to NATS at $url", retryAttempts, retryDelay) { Nats.connect(url) } }

    override fun request(pattern: String, id: String, dataJson: String, timeout: Duration, headers: Map<String, String>): String {
        connect()
        val reply = conn!!.request(pattern, Envelope.request(pattern, id, dataJson, null, headers).toByteArray(Charsets.UTF_8), timeout) ?: throw TimeoutException()
        return String(reply.data, Charsets.UTF_8)
    }

    /** NATS answers a request with a subscription on a private inbox, so a streamed reply is read chunk by chunk from it. */
    override fun requestStream(pattern: String, id: String, dataJson: String, timeout: Duration, headers: Map<String, String>): Sequence<String> {
        connect()
        val c = conn!!
        val inbox = c.createInbox()
        val sub = c.subscribe(inbox)
        c.publish(pattern, inbox, Envelope.request(pattern, id, dataJson, null, headers).toByteArray(Charsets.UTF_8))
        return sequence {
            try {
                while (true) {
                    val msg = sub.nextMessage(timeout) ?: throw TimeoutException()
                    val text = String(msg.data, Charsets.UTF_8)
                    yield(text)
                    if (Envelope.parse(text).disposed) break
                }
            } finally { runCatching { sub.unsubscribe() } }
        }
    }

    /**
     * Returns once the message is queued, not once the broker has it: no flush here, because a flush per publish sends a PING each
     * time, and with several publishers at once more than jnats' default of 2 outstanding PINGs makes it reconnect and fail the other
     * flushes. [close] drains what is still queued, so a graceful shutdown does not drop events.
     */
    override fun publish(pattern: String, dataJson: String, headers: Map<String, String>) {
        connect()
        conn!!.publish(pattern, Envelope.request(pattern, null, dataJson, null, headers).toByteArray(Charsets.UTF_8))
    }

    /**
     * Drains the queued publishes, then closes. A reconnect in progress is waited for first (bounded), so the queued events go out on
     * the restored connection rather than being dropped with it. Drain unsubscribes, flushes and closes, all within a bound: a dead
     * broker must not block shutdown.
     */
    override fun close() {
        val c = conn ?: return
        runCatching {
            val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
            while (c.status != Connection.Status.CONNECTED && System.nanoTime() < deadline) Thread.sleep(50)
            c.drain(Duration.ofSeconds(5)).get(10, TimeUnit.SECONDS)
        }
        runCatching { c.close() }
    }
}
