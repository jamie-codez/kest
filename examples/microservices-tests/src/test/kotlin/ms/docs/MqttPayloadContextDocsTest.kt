package ms.docs

import io.kest.core.Injectable
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.json.jackson.JacksonJsonModule
import io.kest.microservices.*
import io.kest.microservices.mqtt.MqttContext
import org.junit.jupiter.api.Test
import kotlin.test.assertTrue

// The MQTT payload and context example in website/content/microservices/mqtt.mdx, run as a test. The transport is a fake that delivers
// each message with the MqttContext a real MQTT broker would give it. The handler and client bodies are the ones in the docs.

data class NotificationQuery(val userId: String = "", val limit: Int = 20)
data class Notification(val id: String = "", val text: String = "")

// 1. The service
@Handler
class NotificationHandler {
    // the payload is a list of ids; @Ctx gives the MQTT context of the message
    @MessagePattern("getNotifications")
    fun getNotifications(@Payload() ids: List<Int>, @Ctx() context: MqttContext): List<Notification> =
        ids.map { Notification("n$it", "notification $it from ${context.topic} at qos ${context.qos}") }

    // the payload is an object, decoded into the DTO; the context is asked for by its type
    @MessagePattern("searchNotifications")
    fun searchNotifications(@Payload() query: NotificationQuery, context: MqttContext): List<Notification> =
        listOf(Notification(query.userId, "up to ${query.limit} for ${context.topic}"))
}

@Module(imports = [JacksonJsonModule::class], providers = [NotificationHandler::class])
class NotificationsModule

// 2. The caller
@Injectable
class NotificationClient(private val clients: Clients) {
    fun getNotifications(ids: List<Int>): List<Notification>? = clients["NOTIFY"].send<List<Notification>>("getNotifications", ids)
    fun search(query: NotificationQuery): List<Notification>? = clients["NOTIFY"].send<List<Notification>>("searchNotifications", query)
}

/** A transport that hands each message over with the MQTT context of the topic it was published to. */
class FakeMqttTransport : MicroserviceTransport {
    override val name = "mqtt"
    private var handler: ((String, MessageMeta) -> Sequence<String>?)? = null
    override fun listen(patterns: Set<String>, handler: (String, MessageMeta) -> Sequence<String>?) { this.handler = handler }
    fun publish(text: String, topic: String): String =
        handler!!.invoke(text, MessageMeta("mqtt", MqttContext(topic, 1, retained = false)))!!.joinToString("")
    override fun close() {}
}

class MqttPayloadContextDocsTest {
    @Test fun `a list payload and an object payload reach the handler, with the MQTT context of the topic`() {
        val transport = FakeMqttTransport()
        val app = Kest.create<NotificationsModule>()
        val running = app.microservice(transport)
        try {
            val list = transport.publish(Envelope.request("getNotifications", "1", "[1,2]"), "notifications/user-7")
            assertTrue(list.contains("notification 1 from notifications/user-7 at qos 1"), "the list is the ids, with the context: $list")

            val object1 = transport.publish(Envelope.request("searchNotifications", "2", """{"userId":"u7","limit":5}"""), "notifications/user-7")
            assertTrue(object1.contains("up to 5 for notifications/user-7"), "the object is the DTO, and the context comes by type: $object1")
        } finally { running.close(); app.close() }
    }
}
