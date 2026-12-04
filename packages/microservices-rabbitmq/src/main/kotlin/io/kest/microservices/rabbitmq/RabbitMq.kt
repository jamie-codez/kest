package io.kest.microservices.rabbitmq

import io.kest.core.Threads

import com.rabbitmq.client.AMQP
import com.rabbitmq.client.Channel
import com.rabbitmq.client.Connection
import com.rabbitmq.client.ConnectionFactory
import io.kest.microservices.*
import java.time.Duration

private fun factory(uri: String) = ConnectionFactory().apply { setUri(uri); isAutomaticRecoveryEnabled = true }

/** The RabbitMQ context of a message: its queue and delivery tag, and whether it was delivered before (a redelivery after a crash). */
class RmqContext(val queue: String, val deliveryTag: Long, val redelivered: Boolean, val messageId: String?)

/**
 * NestJS `RmqOptions`: `{ urls, queue, prefetchCount, queueOptions }`. [deadLetterExchange] is set on the queue as `x-dead-letter-exchange`,
 * so messages that could not be handled are routed there; without it they are dropped. [requeueOnFailure] puts them back on the queue instead
 * (use with care: a poison message then loops).
 */
class RmqOptions @JvmOverloads constructor(
    val uri: String = "amqp://guest:guest@localhost:5672", val queue: String, val prefetch: Int = 10,
    val deadLetterExchange: String? = null, val requeueOnFailure: Boolean = false,
    val retryAttempts: Int = 0, val retryDelay: Duration = Duration.ofSeconds(1),
    override val handlerRetry: HandlerRetry = HandlerRetry.NONE,
) : MicroserviceOptions {
    override fun createServer(): MicroserviceTransport = RabbitServer(uri, queue, prefetch, deadLetterExchange, requeueOnFailure, retryAttempts, retryDelay)
    override fun createClient(): ClientTransport = RabbitClient(uri, queue, retryAttempts, retryDelay, deadLetterExchange)
}

/**
 * One queue per service ([queue]); the pattern travels in the message. Several instances on one queue share the work.
 *
 * Messages are acknowledged by hand, after the handler has finished and its answer has been published. A message whose handler failed for
 * good is rejected (to the dead-letter exchange, if one is set). A consumer that dies gets its unacknowledged messages back from the broker,
 * which marks them as redelivered. The connection recovers automatically.
 */
class RabbitServer @JvmOverloads constructor(
    private val uri: String = "amqp://guest:guest@localhost:5672", private val queue: String, private val prefetch: Int = 10,
    private val deadLetterExchange: String? = null, private val requeueOnFailure: Boolean = false,
    private val retryAttempts: Int = 0, private val retryDelay: Duration = Duration.ofSeconds(1),
) : MicroserviceTransport {
    override val name = "rmq"
    private var conn: Connection? = null
    private var channel: Channel? = null
    private val log = io.kest.core.Logger("RabbitServer")

    override fun listen(patterns: Set<String>, handler: (String, MessageMeta) -> Sequence<String>?) {
        val c = withRetries("connecting to RabbitMQ", retryAttempts, retryDelay) { factory(uri).newConnection("kest-server") }; conn = c
        val ch = c.createChannel(); channel = ch
        val args = deadLetterExchange?.let { mapOf<String, Any>("x-dead-letter-exchange" to it) }
        ch.queueDeclare(queue, true, false, false, args)
        ch.basicQos(prefetch)
        ch.basicConsume(queue, false, { _, d ->
            Threads.start {
                try {
                    val meta = MessageMeta(name, RmqContext(queue, d.envelope.deliveryTag, d.envelope.isRedeliver, d.properties.messageId)) { ok ->
                        synchronized(ch) {
                            if (ok) ch.basicAck(d.envelope.deliveryTag, false)
                            else ch.basicReject(d.envelope.deliveryTag, requeueOnFailure)
                        }
                    }
                    val resp = handler(String(d.body, Charsets.UTF_8), meta)
                    val replyTo = d.properties.replyTo
                    if (resp != null && replyTo != null) {
                        val props = AMQP.BasicProperties.Builder().correlationId(d.properties.correlationId).contentType("application/json").build()
                        resp.forEach { answer -> synchronized(ch) { ch.basicPublish("", replyTo, props, answer.toByteArray(Charsets.UTF_8)) } }
                    }
                    meta.settle()
                } catch (e: Exception) {
                    // the handler could not even answer: reject so the broker can redeliver or dead-letter it
                    log.error("Handler error: $e")
                    runCatching { synchronized(ch) { ch.basicReject(d.envelope.deliveryTag, requeueOnFailure) } }
                }
            }
        }, { _ -> })
    }

    override fun close() { runCatching { channel?.close() }; runCatching { conn?.close() } }
}

/** Declares the queue exactly as the server does (the broker refuses a redeclaration with different arguments), so [deadLetterExchange] must match. */
class RabbitClient @JvmOverloads constructor(
    private val uri: String = "amqp://guest:guest@localhost:5672", private val queue: String,
    private val retryAttempts: Int = 0, private val retryDelay: Duration = Duration.ofSeconds(1), private val deadLetterExchange: String? = null,
) : ClientTransport {
    override val name = "rmq"
    private val pending = PendingRequests()
    private var conn: Connection? = null
    private var channel: Channel? = null
    private var replyQueue = ""

    @Synchronized override fun connect() {
        if (conn != null) return
        val c = withRetries("connecting to RabbitMQ", retryAttempts, retryDelay) { factory(uri).newConnection("kest-client") }; conn = c
        val ch = c.createChannel(); channel = ch
        ch.queueDeclare(queue, true, false, false, deadLetterExchange?.let { mapOf<String, Any>("x-dead-letter-exchange" to it) })
        // a name we choose, not one the server picks: after an automatic recovery the queue comes back under the SAME name, so replyTo stays valid
        replyQueue = "kest.reply." + java.util.UUID.randomUUID()
        ch.queueDeclare(replyQueue, false, true, true, null)
        ch.basicConsume(replyQueue, true, { _, d -> pending.complete(d.properties.correlationId, String(d.body, Charsets.UTF_8)) }, { _ -> })
    }

    override fun request(pattern: String, id: String, dataJson: String, timeout: Duration, headers: Map<String, String>): String {
        connect()
        val f = pending.expect(id)
        val props = AMQP.BasicProperties.Builder().correlationId(id).replyTo(replyQueue).contentType("application/json").build()
        synchronized(channel!!) { channel!!.basicPublish("", queue, props, Envelope.request(pattern, id, dataJson, null, headers).toByteArray(Charsets.UTF_8)) }
        return pending.await(id, f, timeout)
    }

    override fun requestStream(pattern: String, id: String, dataJson: String, timeout: Duration, headers: Map<String, String>): Sequence<String> {
        connect()
        val replies = pending.expectStream(id, timeout)
        val props = AMQP.BasicProperties.Builder().correlationId(id).replyTo(replyQueue).contentType("application/json").build()
        synchronized(channel!!) { channel!!.basicPublish("", queue, props, Envelope.request(pattern, id, dataJson, null, headers).toByteArray(Charsets.UTF_8)) }
        return replies
    }

    override fun publish(pattern: String, dataJson: String, headers: Map<String, String>) {
        connect()
        synchronized(channel!!) { channel!!.basicPublish("", queue, AMQP.BasicProperties.Builder().contentType("application/json").build(), Envelope.request(pattern, null, dataJson, null, headers).toByteArray(Charsets.UTF_8)) }
    }

    override fun close() { runCatching { channel?.close() }; runCatching { conn?.close() } }
}
