package store.sse

import io.kest.core.*
import io.kest.http.*
import io.kest.json.jackson.JacksonJsonModule
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

// A notifications feed over Server-Sent Events: every open browser tab of a user holds one stream, and a notification
// published for that user is sent to each of them. The examples in website/content/http/server-sent-events.mdx, run as tests.

data class Notification(val id: Long, val user: String, val text: String)
data class PublishRequest(val user: String = "", val text: String = "")

/** Delivers notifications to the open streams of each user, and keeps the recent ones so a reconnecting stream can catch up. */
@Injectable
class NotificationHub {
    /** How often an idle stream sends a keep-alive comment. It also bounds how long a disconnect goes unnoticed. */
    @Volatile var keepAlive: Duration = Duration.ofSeconds(15)

    private val nextId = AtomicLong()
    private val recent = ConcurrentLinkedDeque<Notification>()
    private val open = ConcurrentHashMap.newKeySet<Subscription>()

    class Subscription(val user: String) {
        val queue = LinkedBlockingQueue<Notification>()
    }

    fun subscribe(user: String): Subscription = Subscription(user).also { open += it }
    fun unsubscribe(subscription: Subscription) { open -= subscription }
    fun openStreams(): Int = open.size

    /** The recent notifications of [user] with an id after [lastId]: what a client that reconnects has missed. */
    fun missedBy(user: String, lastId: Long): List<Notification> = recent.filter { it.user == user && it.id > lastId }

    fun publish(user: String, text: String): Notification {
        val notification = Notification(nextId.incrementAndGet(), user, text)
        recent.addLast(notification)
        while (recent.size > 200) recent.pollFirst()
        open.filter { it.user == user }.forEach { it.queue.add(notification) }
        return notification
    }
}

@Controller("/notifications")
class NotificationController(private val hub: NotificationHub) {

    /** One stream per open tab. The browser sends `Last-Event-ID` by itself when it reconnects. */
    @Get("/stream")
    fun stream(@QueryParam user: String, @Header("last-event-id", defaultValue = "0") lastId: Long): ResponseStream = SseStream { out ->
        val subscription = hub.subscribe(user)
        try {
            var sent = lastId
            for (missed in hub.missedBy(user, lastId)) {
                out.send(ServerSentEvent(missed.text, "notification", missed.id.toString()))
                sent = missed.id
            }
            while (true) {
                val next = subscription.queue.poll(hub.keepAlive.toMillis(), TimeUnit.MILLISECONDS)
                when {
                    next == null -> out.comment("keep-alive")        // idle: this write also tells us whether the client is still there
                    next.id > sent -> { out.send(ServerSentEvent(next.text, "notification", next.id.toString())); sent = next.id }
                }
            }
        } finally {
            hub.unsubscribe(subscription)                            // the client went away: the next write threw, and this runs
        }
    }

    @Post("/publish") fun publish(@Body body: PublishRequest): Notification = hub.publish(body.user, body.text)

    @Get("/count") fun count(): Map<String, Int> = mapOf("openStreams" to hub.openStreams())
}

@Module(imports = [JacksonJsonModule::class], controllers = [NotificationController::class], providers = [NotificationHub::class])
class NotificationsModule
