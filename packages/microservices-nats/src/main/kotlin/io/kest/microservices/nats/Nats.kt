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

/**
 * NestJS `NatsOptions`: `{ servers, queue }`. NATS reconnects by itself; [retryAttempts] covers the first connection.
 * Give [username] and [password] here rather than in [url]: a URL can end up in a log line or an error message, a password in it would too.
 */
class NatsOptions @JvmOverloads constructor(
    val url: String = "nats://localhost:4222", val queue: String? = null,
    val retryAttempts: Int = 0, val retryDelay: Duration = Duration.ofSeconds(1),
    override val handlerRetry: HandlerRetry = HandlerRetry.NONE,
    val username: String? = null, val password: String? = null,
) : MicroserviceOptions {
    override fun createServer(): MicroserviceTransport = NatsServer(url, queue, retryAttempts, retryDelay, username, password)
    override fun createClient(): ClientTransport = NatsClient(url, retryAttempts, retryDelay, username, password)
}

/** The jnats options for [url]. The credentials are set on the options, not in the URL, so no message built from the URL carries them. */
internal fun connectionOptions(url: String, username: String?, password: String?): io.nats.client.Options =
    io.nats.client.Options.Builder().server(url).apply { if (username != null) userInfo(username, password ?: "") }.build()

/** One budget for a whole shutdown: a reconnect in progress, then the drain. The shutdown watchdog halts the JVM after about eight seconds. */
private val CLOSE_BUDGET: Duration = Duration.ofSeconds(5)

/**
 * One subject per pattern; requests use NATS' own request/reply. Give several instances the same [queue] to load-balance requests.
 * Core NATS does not store messages, so a message that arrives while no instance is listening is lost (use JetStream for that).
 */
class NatsServer @JvmOverloads constructor(
    private val url: String = "nats://localhost:4222", private val queue: String? = null,
    private val retryAttempts: Int = 0, private val retryDelay: Duration = Duration.ofSeconds(1),
    private val username: String? = null, private val password: String? = null,
) : MicroserviceTransport {
    override val name = "nats"
    private var conn: Connection? = null
    private val log = io.kest.core.Logger("NatsServer")

    override fun listen(patterns: Set<String>, handler: (String, MessageMeta) -> Sequence<String>?) {
        val options = connectionOptions(url, username, password)
        val c = withRetries("connecting to NATS at $url", retryAttempts, retryDelay) { Nats.connect(options) }; conn = c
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
    private val username: String? = null, private val password: String? = null,
) : ClientTransport {
    override val name = "nats"
    private var conn: Connection? = null
    @Synchronized override fun connect() {
        if (conn == null) {
            val options = connectionOptions(url, username, password)
            conn = withRetries("connecting to NATS at $url", retryAttempts, retryDelay) { Nats.connect(options) }
        }
    }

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
     * Drains the queued publishes, then closes, within one [CLOSE_BUDGET]. A reconnect in progress is waited for first, so the queued
     * events go out on the restored connection. If the broker has not come back by the deadline, there is no drain: the connection is
     * closed, and a broker that stays down cannot hold the shutdown past its budget.
     */
    override fun close() {
        val c = conn ?: return
        val deadline = System.nanoTime() + CLOSE_BUDGET.toNanos()
        runCatching {
            while (c.status != Connection.Status.CONNECTED && System.nanoTime() < deadline) Thread.sleep(50)
            if (c.status == Connection.Status.CONNECTED) {
                val remaining = Duration.ofNanos((deadline - System.nanoTime()).coerceAtLeast(1_000_000L))
                c.drain(remaining).get(remaining.toMillis() + 500, TimeUnit.MILLISECONDS)
            }
        }
        // jnats' close can wait on its I/O threads for up to ten seconds, so it runs off this thread and is only waited for within the budget
        val closer = Thread({ runCatching { c.close() } }, "nats-close").apply { isDaemon = true; start() }
        closer.join(maxOf(100L, (deadline - System.nanoTime()) / 1_000_000L))
    }
}
