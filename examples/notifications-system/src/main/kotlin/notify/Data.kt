package notify

import io.kest.orm.*
import java.time.Instant

// ---- the events that cross the broker ----

/**
 * What a service publishes to the notifications service. With [userId] set it is a message for that one user, whether or not
 * they subscribed to anything. Without it, the event goes to every subscriber of [topic]. [eventId] makes a repeat harmless.
 * [signature] is made by the publisher with the service token (see [EventSignature]): the broker itself does not check who sent an event.
 */
data class DomainEvent(
    val eventId: String, val topic: String, val payload: String, val userId: String? = null,
    val signature: String = "",
)

// ---- PostgreSQL ("main"): subscriptions and the notifications that were sent ----

@Entity("subscriptions")
data class Subscription(
    @Id @Generated val id: Long = 0,
    val userId: String,
    val topic: String,
    @Unique val key: String,                 // "userId|topic": one subscription per user and topic
    val createdAt: Instant = Instant.now(),
)

@Entity("notifications")
data class Notification(
    @Id @Generated val id: Long = 0,
    val userId: String,
    val topic: String,
    val payload: String,
    val eventId: String,                     // the event this came from: its recipients are the notifications with this eventId
    @Unique val dedupeKey: String,           // "eventId|userId": the same event reaches a user once, however many instances see it
    val createdAt: Instant = Instant.now(),
)

/** An event that has been handled: the first copy of it to reach the database. Later copies reuse its recipients. */
@Entity("processed_events")
data class ProcessedEvent(
    @Id @Generated val id: Long = 0,
    @Unique val eventId: String,
    val createdAt: Instant = Instant.now(),
)

@Repository("main")
interface SubscriptionRepository : CrudRepository<Subscription, Long> {
    fun findByKey(key: String): Subscription?
    fun findByTopic(topic: String): List<Subscription>
    fun findByUserId(userId: String): List<Subscription>
    fun deleteByKey(key: String)
}

@Repository("main")
interface NotificationRepository : CrudRepository<Notification, Long> {
    fun findByDedupeKey(key: String): Notification?
    fun findByEventId(eventId: String): List<Notification>
    fun findFirstByUserIdOrderByIdDesc(userId: String): Notification?
    fun findByUserIdAndIdGreaterThanOrderByIdAsc(userId: String, id: Long): List<Notification>
}

@Repository("main")
interface ProcessedEventRepository : CrudRepository<ProcessedEvent, Long> {
    fun findByEventId(eventId: String): ProcessedEvent?
}

/**
 * The broker of this example, and the development account of the README's container. The account is public, because it is in this
 * source: it stops a connection that supplies no credentials, but not one that knows the account. Set NATS_USER and NATS_PASSWORD to a
 * real account in production. The password is never part of the URL, so no log line built from the URL shows it.
 */
const val DEV_NATS_URL = "nats://localhost:54240"
const val DEV_NATS_USER = "notify"
const val DEV_NATS_PASSWORD = "notify"

/** The database for this example. Defaults match the container used by the tests; set PG_URL, PG_USER and PG_PASSWORD to change them. */
fun ormModule(url: String, user: String, password: String) = OrmModule.forRoot {
    synchronize = true
    postgres("main", url, user, password)
}

// A system property wins over the environment: the tests set the tokens that way, before the containers start.
fun env(name: String, default: String) = System.getProperty(name) ?: System.getenv(name) ?: default
