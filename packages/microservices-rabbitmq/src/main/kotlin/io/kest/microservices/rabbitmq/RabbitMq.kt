package io.kest.microservices.rabbitmq

import com.rabbitmq.client.AMQP
import com.rabbitmq.client.Channel
import com.rabbitmq.client.Connection
import com.rabbitmq.client.ConnectionFactory
import io.kest.microservices.*
import java.time.Duration

private fun factory(uri: String) = ConnectionFactory().apply { setUri(uri); isAutomaticRecoveryEnabled = true }

/** One queue per service ([queue]); the pattern travels in the message. Several instances on one queue share the work. */
class RabbitServer @JvmOverloads constructor(private val uri: String = "amqp://guest:guest@localhost:5672", private val queue: String, private val prefetch: Int = 10) : MicroserviceTransport {
    override val name = "rmq"
    private var conn: Connection? = null
    private var channel: Channel? = null

    override fun listen(patterns: Set<String>, handler: (String) -> String?) {
        val c = factory(uri).newConnection("kest-server"); conn = c
        val ch = c.createChannel(); channel = ch
        ch.queueDeclare(queue, true, false, false, null)
        ch.basicQos(prefetch)
        ch.basicConsume(queue, true, { _, d ->
            Thread.ofVirtual().start {
                try {
                    val resp = handler(String(d.body, Charsets.UTF_8))
                    val replyTo = d.properties.replyTo
                    if (resp != null && replyTo != null) {
                        val props = AMQP.BasicProperties.Builder().correlationId(d.properties.correlationId).contentType("application/json").build()
                        synchronized(ch) { ch.basicPublish("", replyTo, props, resp.toByteArray(Charsets.UTF_8)) }
                    }
                } catch (e: Exception) { io.kest.core.Logger("RabbitServer").error("Handler error: $e") }
            }
        }, { _ -> })
    }

    override fun close() { runCatching { channel?.close() }; runCatching { conn?.close() } }
}

class RabbitClient @JvmOverloads constructor(private val uri: String = "amqp://guest:guest@localhost:5672", private val queue: String) : ClientTransport {
    override val name = "rmq"
    private val pending = PendingRequests()
    private var conn: Connection? = null
    private var channel: Channel? = null
    private var replyQueue = ""

    @Synchronized override fun connect() {
        if (conn != null) return
        val c = factory(uri).newConnection("kest-client"); conn = c
        val ch = c.createChannel(); channel = ch
        ch.queueDeclare(queue, true, false, false, null)
        // a name we choose, not one the server picks: after an automatic recovery the queue comes back under the SAME name, so replyTo stays valid
        replyQueue = "kest.reply." + java.util.UUID.randomUUID()
        ch.queueDeclare(replyQueue, false, true, true, null)
        ch.basicConsume(replyQueue, true, { _, d -> pending.complete(d.properties.correlationId, String(d.body, Charsets.UTF_8)) }, { _ -> })
    }

    override fun request(pattern: String, id: String, dataJson: String, timeout: Duration, headers: Map<String, String>): String {
        val f = pending.expect(id)
        val props = AMQP.BasicProperties.Builder().correlationId(id).replyTo(replyQueue).contentType("application/json").build()
        synchronized(channel!!) { channel!!.basicPublish("", queue, props, Envelope.request(pattern, id, dataJson, null, headers).toByteArray(Charsets.UTF_8)) }
        return pending.await(id, f, timeout)
    }

    override fun publish(pattern: String, dataJson: String, headers: Map<String, String>) {
        synchronized(channel!!) { channel!!.basicPublish("", queue, AMQP.BasicProperties.Builder().contentType("application/json").build(), Envelope.request(pattern, null, dataJson, null, headers).toByteArray(Charsets.UTF_8)) }
    }

    override fun close() { runCatching { channel?.close() }; runCatching { conn?.close() } }
}
