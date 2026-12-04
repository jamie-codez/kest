package io.kest.microservices.mqtt

import io.kest.core.Threads

import io.kest.microservices.*
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import java.time.Duration
import java.util.UUID

/**
 * A client that reconnects by itself and, because the session is clean, subscribes again each time the connection comes back (the broker forgot the subscriptions).
 * [subscribe] remembers each topic and listener for that.
 */
private class ResilientMqtt(url: String, user: String?, password: String?, prefix: String) {
    private val subs = java.util.concurrent.CopyOnWriteArrayList<Pair<String, org.eclipse.paho.client.mqttv3.IMqttMessageListener>>()
    val client = MqttClient(url, "$prefix-${UUID.randomUUID()}", MemoryPersistence()).also { c ->
        c.setCallback(object : org.eclipse.paho.client.mqttv3.MqttCallbackExtended {
            override fun connectComplete(reconnect: Boolean, serverURI: String?) {
                if (reconnect) for ((t, l) in subs) runCatching { c.subscribe(t, 1, l) }
            }
            override fun connectionLost(cause: Throwable?) {}
            override fun messageArrived(topic: String?, message: MqttMessage?) {}
            override fun deliveryComplete(token: org.eclipse.paho.client.mqttv3.IMqttDeliveryToken?) {}
        })
        c.connect(MqttConnectOptions().apply { isCleanSession = true; isAutomaticReconnect = true; connectionTimeout = 10; maxReconnectDelay = 4000; user?.let { userName = it }; password?.let { this.password = it.toCharArray() } })
    }
    fun subscribe(topic: String, l: org.eclipse.paho.client.mqttv3.IMqttMessageListener) { subs += topic to l; client.subscribe(topic, 1, l) }
}

private fun connect(url: String, user: String?, password: String?, prefix: String): ResilientMqtt = ResilientMqtt(url, user, password, prefix)

private fun message(text: String) = MqttMessage(text.toByteArray(Charsets.UTF_8)).apply { qos = 1 }

/** The MQTT context of a message: its topic, and whether the broker kept it for later subscribers. */
class MqttContext(val topic: String, val qos: Int, val retained: Boolean)

/** NestJS `MqttOptions`: `{ url, username, password }`. The client reconnects and resubscribes by itself. */
class MqttOptions @JvmOverloads constructor(
    val url: String = "tcp://localhost:1883", val username: String? = null, val password: String? = null,
    val retryAttempts: Int = 0, val retryDelay: Duration = Duration.ofSeconds(1),
    override val handlerRetry: HandlerRetry = HandlerRetry.NONE,
) : MicroserviceOptions {
    override fun createServer(): MicroserviceTransport = MqttServer(url, username, password, retryAttempts, retryDelay)
    override fun createClient(): ClientTransport = MqttClientTransport(url, username, password, retryAttempts, retryDelay)
}

class MqttServer @JvmOverloads constructor(
    private val url: String = "tcp://localhost:1883", private val user: String? = null, private val password: String? = null,
    private val retryAttempts: Int = 0, private val retryDelay: Duration = Duration.ofSeconds(1),
) : MicroserviceTransport {
    override val name = "mqtt"
    private var mqtt: ResilientMqtt? = null
    private val client get() = mqtt?.client

    override fun listen(patterns: Set<String>, handler: (String, MessageMeta) -> Sequence<String>?) {
        val m = withRetries("connecting to MQTT at $url", retryAttempts, retryDelay) { connect(url, user, password, "kest-srv") }; mqtt = m; val c = m.client
        for (p in patterns) m.subscribe(p) { topic, msg ->
            Threads.start {
                try {
                    val text = String(msg.payload, Charsets.UTF_8)
                    val meta = MessageMeta(name, MqttContext(topic, msg.qos, msg.isRetained))
                    val resp = handler(text, meta)
                    val replyTo = Envelope.parse(text).replyTo
                    if (resp != null && replyTo != null) resp.forEach { c.publish(replyTo, message(it)) }
                    meta.settle()
                } catch (e: Exception) { io.kest.core.Logger("MqttServer").error("Handler error: $e") }
            }
        }
    }

    override fun close() { runCatching { client?.disconnect() }; runCatching { client?.close() } }
}

class MqttClientTransport @JvmOverloads constructor(
    private val url: String = "tcp://localhost:1883", private val user: String? = null, private val password: String? = null,
    private val retryAttempts: Int = 0, private val retryDelay: Duration = Duration.ofSeconds(1),
) : ClientTransport {
    override val name = "mqtt"
    private val pending = PendingRequests()
    private val replyTopic = "kest/reply/" + UUID.randomUUID()
    private var mqtt: ResilientMqtt? = null
    private val client get() = mqtt?.client

    @Synchronized override fun connect() {
        if (mqtt != null) return
        val m = withRetries("connecting to MQTT at $url", retryAttempts, retryDelay) { connect(url, user, password, "kest-cli") }; mqtt = m
        m.subscribe(replyTopic) { _, msg -> String(msg.payload, Charsets.UTF_8).let { t -> pending.complete(Envelope.parse(t).id, t) } }
    }

    override fun request(pattern: String, id: String, dataJson: String, timeout: Duration, headers: Map<String, String>): String {
        val f = pending.expect(id)
        client!!.publish(pattern, message(Envelope.request(pattern, id, dataJson, replyTopic, headers)))
        return pending.await(id, f, timeout)
    }

    override fun requestStream(pattern: String, id: String, dataJson: String, timeout: Duration, headers: Map<String, String>): Sequence<String> {
        val replies = pending.expectStream(id, timeout)
        client!!.publish(pattern, message(Envelope.request(pattern, id, dataJson, replyTopic, headers)))
        return replies
    }

    override fun publish(pattern: String, dataJson: String, headers: Map<String, String>) { client!!.publish(pattern, message(Envelope.request(pattern, null, dataJson, null, headers))) }
    override fun close() { runCatching { client?.disconnect() }; runCatching { client?.close() } }
}
