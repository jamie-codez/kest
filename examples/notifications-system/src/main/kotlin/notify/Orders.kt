package notify

import io.kest.core.*
import io.kest.http.*
import io.kest.json.jackson.JacksonJsonModule
import io.kest.microservices.Clients
import java.util.UUID

// The orders service. It does not know who is subscribed to what: it publishes the event, and the notifications service decides who gets it.

@Injectable
class EventPublisher(private val clients: Clients) {
    fun publish(topic: String, payload: String, userId: String? = null, eventId: String = UUID.randomUUID().toString()) {
        val signature = EventSignature.sign(eventId, topic, userId, payload)
        clients["NOTIFICATIONS"].emit("notifications.events", DomainEvent(eventId, topic, payload, userId, signature))
    }
}

data class MessageRequest(val text: String)

@Controller("/orders")
class OrdersController(private val events: EventPublisher) {

    /** Every subscriber of `orders.shipped` is told. */
    @Post("/{id}/ship")
    fun ship(@PathParam id: String): Map<String, String> {
        events.publish(topic = "orders.shipped", payload = "Order $id has shipped")
        return mapOf("orderId" to id, "status" to "shipped")
    }

    /** A targeted message: it goes to that user only, whether or not they subscribed to anything. */
    @Post("/users/{userId}/messages")
    fun message(@PathParam userId: String, @Body body: MessageRequest): Map<String, String> {
        events.publish(topic = "messages", payload = body.text, userId = userId)
        return mapOf("to" to userId, "status" to "sent")
    }
}

@Module(imports = [JacksonJsonModule::class], controllers = [OrdersController::class], providers = [EventPublisher::class, ServiceTokenGuard::class])
class OrdersModule
