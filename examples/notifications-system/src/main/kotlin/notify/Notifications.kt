package notify

import io.kest.core.*
import io.kest.http.*
import io.kest.json.jackson.JacksonJsonModule
import io.kest.microservices.EventPattern
import io.kest.orm.Orm
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

// The notifications service. Every instance runs the same code and keeps its own SSE streams. Every instance also receives every
// event (the NATS subscription has no queue group), so each one can wake the streams connected to it. The database is the source
// of truth: a stream reads the notifications after its cursor, in id order, and never trusts what the broker delivered.

/** The open SSE streams of this instance. A stream waits on its [Stream.wake]: a permit means "read the database again". */
@Injectable
class LiveStreams {
    /** How often an idle stream sends a keep-alive comment. It also bounds how long a disconnect goes unnoticed. */
    @Volatile var keepAlive: Duration = Duration.ofSeconds(15)

    class Stream(val userId: String) { val wake = Semaphore(0) }

    private val open = ConcurrentHashMap.newKeySet<Stream>()

    fun open(userId: String): Stream = Stream(userId).also { open += it }
    fun close(stream: Stream) { open -= stream }
    fun wake(userId: String) { open.filter { it.userId == userId }.forEach { it.wake.release() } }
    fun openStreams(): Int = open.size
}

@Injectable
class NotificationService(
    private val orm: Orm,
    private val subscriptions: SubscriptionRepository,
    private val notifications: NotificationRepository,
    private val live: LiveStreams,
) {
    fun subscribe(userId: String, topic: String) {
        val key = "$userId|$topic"
        if (subscriptions.findByKey(key) != null) return
        try {
            subscriptions.save(Subscription(userId = userId, topic = topic, key = key))
        } catch (e: io.kest.orm.DuplicateKeyException) {
            // another request subscribed the same user first: the subscription exists, which is what was asked for
        }
    }

    fun unsubscribe(userId: String, topic: String) = subscriptions.deleteByKey("$userId|$topic")

    fun topicsOf(userId: String): List<String> = subscriptions.findByUserId(userId).map { it.topic }

    /** Every notification of [userId] after [lastId], in id order. */
    fun since(userId: String, lastId: Long): List<Notification> = notifications.findByUserIdAndIdGreaterThanOrderByIdAsc(userId, lastId)

    fun history(userId: String): List<Notification> = since(userId, 0)

    /** The newest notification of [userId], or 0. */
    fun latestId(userId: String): Long = notifications.findFirstByUserIdOrderByIdDesc(userId)?.id ?: 0

    /**
     * Handles one event on this instance. A targeted event goes to its user, subscribed or not. A topic event goes to the subscribers of
     * its topic. Nothing checks that a user exists: a user who is not connected simply has the notification stored, and gets it on connect.
     */
    fun handle(event: DomainEvent) {
        val recipients = event.userId?.let { listOf(it) } ?: subscriptions.findByTopic(event.topic).map { it.userId }.distinct()
        if (recipients.isEmpty()) return
        store(event, recipients)
        recipients.forEach { live.wake(it) }                         // after the commit: a woken stream reads what is stored
    }

    /**
     * Stores the event for each user, once. Every instance does this for the same event, so the dedupe key makes the second
     * and later writes no-ops. The transaction takes a PostgreSQL advisory lock first: one writer at a time, so the ids are handed
     * out in commit order and a stream that has read id 10 can never miss a lower id that commits later.
     */
    private fun store(event: DomainEvent, users: List<String>) {
        val runner = orm.queryRunner("main")
        try {
            runner.startTransaction()
            runner.query("select pg_advisory_xact_lock(?)::text", listOf(NOTIFY_LOCK))
            runner.onConnection {
                for (user in users) {
                    val key = "${event.eventId}|$user"
                    if (notifications.findByDedupeKey(key) == null) {
                        notifications.save(Notification(userId = user, topic = event.topic, payload = event.payload, dedupeKey = key))
                    }
                }
            }
            runner.commitTransaction()
        } finally { runner.release() }
    }

    companion object {
        /** The key of the advisory lock that serializes notification writes across instances. */
        const val NOTIFY_LOCK = 7001L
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
     * One stream per open browser tab. The first event is `connected`, and its id is the point the browser resumes from. A reconnect
     * sends `Last-Event-ID` and resumes after it. A new tab (no header) starts from the newest notification it has, so it does not
     * get old history. The stream then reads the database after its cursor, in id order, each time a notification is stored for its user.
     */
    @Get("/stream")
    fun stream(@Header("x-user-id") userId: String, @Header("last-event-id", defaultValue = "-1") lastId: Long): ResponseStream = SseStream { out ->
        val baseline = if (lastId >= 0) lastId else service.latestId(userId)
        val stream = live.open(userId)                              // open before the first read: a notification stored from now on wakes it
        try {
            out.send(ServerSentEvent(data = "{}", event = "connected", id = baseline.toString()))   // the browser keeps this id, even if nothing else is sent
            var cursor = baseline
            while (true) {
                stream.wake.drainPermits()                          // a store after this point wakes us again, so nothing is missed
                for (n in service.since(userId, cursor)) {
                    out.send(ServerSentEvent(data = n.payload, event = n.topic, id = n.id.toString()))
                    cursor = n.id
                }
                if (!stream.wake.tryAcquire(live.keepAlive.toMillis(), TimeUnit.MILLISECONDS)) {
                    out.comment("keep-alive")                       // idle: this write also tells us whether the browser is still there
                }
            }
        } finally {
            live.close(stream)                                      // the browser went away: the next write failed, and this runs
        }
    }

    @Get("/count") fun count(): Map<String, Int> = mapOf("openStreams" to live.openStreams())
}

@Module(
    imports = [JacksonJsonModule::class],
    controllers = [NotificationController::class],
    providers = [
        SubscriptionRepository::class, NotificationRepository::class,
        LiveStreams::class, NotificationService::class, EventConsumer::class, ServiceTokenGuard::class,
    ],
)
class NotificationsModule
