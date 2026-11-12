package io.kest.microservices.nats

import io.kest.microservices.*
import io.nats.client.Connection
import io.nats.client.Nats
import java.time.Duration
import java.util.concurrent.TimeoutException

/** One subject per pattern; requests use NATS' own request/reply. Give several instances the same [queue] to load-balance requests. */
class NatsServer @JvmOverloads constructor(private val url: String = "nats://localhost:4222", private val queue: String? = null) : MicroserviceTransport {
    override val name = "nats"
    private var conn: Connection? = null

    override fun listen(patterns: Set<String>, handler: (String) -> String?) {
        val c = Nats.connect(url); conn = c
        val d = c.createDispatcher()
        for (p in patterns) {
            val h = io.nats.client.MessageHandler { msg ->
                Thread.ofVirtual().start {
                    try {
                        val resp = handler(String(msg.data, Charsets.UTF_8))
                        if (resp != null && msg.replyTo != null) c.publish(msg.replyTo, resp.toByteArray(Charsets.UTF_8))
                    } catch (e: Exception) { io.kest.core.Logger("NatsServer").error("Handler error: $e") }
                }
            }
            if (queue != null) d.subscribe(p, queue, h) else d.subscribe(p, h)
        }
        c.flush(Duration.ofSeconds(5))
    }

    override fun close() { runCatching { conn?.close() } }
}

class NatsClient @JvmOverloads constructor(private val url: String = "nats://localhost:4222") : ClientTransport {
    override val name = "nats"
    private var conn: Connection? = null
    @Synchronized override fun connect() { if (conn == null) conn = Nats.connect(url) }

    override fun request(pattern: String, id: String, dataJson: String, timeout: Duration, headers: Map<String, String>): String {
        val reply = conn!!.request(pattern, Envelope.request(pattern, id, dataJson, null, headers).toByteArray(Charsets.UTF_8), timeout) ?: throw TimeoutException()
        return String(reply.data, Charsets.UTF_8)
    }

    override fun publish(pattern: String, dataJson: String, headers: Map<String, String>) { conn!!.publish(pattern, Envelope.request(pattern, null, dataJson, null, headers).toByteArray(Charsets.UTF_8)); conn!!.flush(Duration.ofSeconds(2)) }
    override fun close() { runCatching { conn?.close() } }
}
