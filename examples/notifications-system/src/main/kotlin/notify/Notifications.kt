package notify

import io.kest.core.*
import io.kest.http.*
import io.kest.json.jackson.JacksonJsonModule
import io.kest.microservices.EventPattern
import io.kest.orm.DuplicateKeyException
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

// The notifications service. Every instance runs the same code and keeps its own SSE streams. Every instance also receives every
// event (the NATS subscription has no queue group), so each one can push to the users connected to it. The database makes
// storage idempotent, so an event is stored once per user however many instances see it.

/** The open SSE streams of this instance. A stream holds a queue of the notifications for its user. */
@Injectable
class LiveStreams {
    /** How often an idle stream sends a keep-alive comment. It also bounds how long a disconnect goes unnoticed. */
    @Volatile var keepAlive: Duration = Duration.ofSeconds(15)

    class Stream(val userId: String) { val queue = LinkedBlockingQueue<Notification>() }

    private val open = ConcurrentHashMap.newKeySet<Stream>()

    fun open(userId: String): Stream = Stream(userId).also { open += it }
    fun close(stream: Stream) { open -= stream }
    fun deliver(userId: String, notification: Notification) { open.filter { it.userId == userId }.forEach { it.queue.add(notification) } }
    fun openStreams(): Int = open.size
}

@Injectable
class NotificationService(
    private val subscriptions: SubscriptionRepository,
    private val notifications: NotificationRepository,
    private val live: LiveStreams,
) {
    fun subscribe(userId: String, topic: String) {
        val key = "$userId|$topic"
        if (subscriptions.findByKey(key) != null) return
        try {
            subscriptions.save(Subscription(userId = userId, topic = topic, key = key))
        } catch (e: DuplicateKeyException) {
            // another request subscribed the same user first: the subscription exists, which is what was asked for
        }
    }

    fun unsubscribe(userId: String, topic: String) = subscriptions.deleteByKey("$userId|$topic")

    fun topicsOf(userId: String): List<String> = subscriptions.findByUserId(userId).map { it.topic }

    /** Every notification of [userId] after [lastId]: what a client that reconnects has missed. */
    fun since(userId: String, lastId: Long): List<Notification> = notifications.findByUserIdAndIdGreaterThanOrderByIdAsc(userId, lastId)

    fun history(userId: String): List<Notification> = notifications.findByUserIdAndIdGreaterThanOrderByIdAsc(userId, 0)

    /** The newest notification of [userId], or 0: a new stream starts after it, so old notifications are not sent again. */
    fun latestId(userId: String): Long = notifications.findFirstByUserIdOrderByIdDesc(userId)?.id ?: 0

    /**
     * Handles one event on this instance. A targeted event goes to its user, subscribed or not. A topic event goes to the subscribers of
     * its topic. Nothing checks that a user exists: a user who is not connected simply has the notification stored, and gets it on connect.
     */
    fun handle(event: DomainEvent) {
        val recipients = event.userId?.let { listOf(it) } ?: subscriptions.findByTopic(event.topic).map { it.userId }.distinct()
        for (user in recipients) live.deliver(user, store(event, user))
    }

    private fun store(event: DomainEvent, user: String): Notification {
        val key = "${event.eventId}|$user"
        return try {
            notifications.save(Notification(userId = user, topic = event.topic, payload = event.payload, dedupeKey = key))
        } catch (e: DuplicateKeyException) {
            // another instance stored it first: use that row, so the stream sends the same id everywhere
            notifications.findByDedupeKey(key) ?: throw e
        }
    }
}

/** Receives every event from the broker. Each instance gets its own copy, so this is where the fan-out starts. */
@Injectable
class EventConsumer(private val service: NotificationService) {
    @EventPattern("notifications.events")
    fun on(event: DomainEvent) = service.handle(event)
}

data class TopicRequest(val topic: String)

@Controller("/notifications")
class NotificationController(private val service: NotificationService, private val live: LiveStreams) {

    /** The gateway authenticates the caller and sets `X-User-Id`. Clients must not be able to set it themselves. */
    @Post("/subscriptions")
    fun subscribe(@Header("x-user-id") userId: String, @Body body: TopicRequest): Map<String, List<String>> {
        service.subscribe(userId, body.topic)
        return mapOf("topics" to service.topicsOf(userId))
    }

    @Delete("/subscriptions/{topic}")
    fun unsubscribe(@Header("x-user-id") userId: String, @PathParam topic: String): Map<String, List<String>> {
        service.unsubscribe(userId, topic)
        return mapOf("topics" to service.topicsOf(userId))
    }

    @Get("/subscriptions")
    fun subscriptions(@Header("x-user-id") userId: String): Map<String, List<String>> = mapOf("topics" to service.topicsOf(userId))

    @Get("/history")
    fun history(@Header("x-user-id") userId: String): List<Notification> = service.history(userId)

    /**
     * One stream per open browser tab. A reconnecting browser sends `Last-Event-ID`, and the stream resumes after it. A new tab sends none
     * (`-1`): it gets only what happens from now on, not the whole history. The stream subscribes before it reads the missed
     * notifications, so nothing sent in between is lost. Duplicates are skipped by id.
     */
    @Get("/stream")
    fun stream(@Header("x-user-id") userId: String, @Header("last-event-id", defaultValue = "-1") lastId: Long): ResponseStream = SseStream { out ->
        val stream = live.open(userId)
        try {
            var sent = if (lastId >= 0) lastId else service.latestId(userId)
            for (missed in service.since(userId, sent)) {
                out.send(ServerSentEvent(data = missed.payload, event = missed.topic, id = missed.id.toString()))
                sent = missed.id
            }
            while (true) {
                val next = stream.queue.poll(live.keepAlive.toMillis(), TimeUnit.MILLISECONDS)
                when {
                    next == null -> out.comment("keep-alive")          // idle: this write also tells us whether the browser is still there
                    next.id > sent -> {
                        out.send(ServerSentEvent(data = next.payload, event = next.topic, id = next.id.toString()))
                        sent = next.id
                    }
                }
            }
        } finally {
            live.close(stream)                                          // the browser went away: the next write failed, and this runs
        }
    }

    @Get("/count") fun count(): Map<String, Int> = mapOf("openStreams" to live.openStreams())
}

@Module(
    imports = [JacksonJsonModule::class],
    controllers = [NotificationController::class],
    providers = [
        SubscriptionRepository::class, NotificationRepository::class,
        LiveStreams::class, NotificationService::class, EventConsumer::class,
    ],
)
class NotificationsModule
