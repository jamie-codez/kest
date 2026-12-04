package io.kest.outbox

import io.kest.core.*
import io.kest.orm.sql.SqlDatastore
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

/** One message waiting to be delivered. [payload] is JSON text. */
class OutboxMessage(val id: String, val topic: String, val payload: String, val headers: Map<String, String>, val attempts: Int, val createdAt: Long) {
    /** The payload as maps, lists and scalars. */
    val data: Any? by lazy { Json.parse(payload) }
    @Suppress("UNCHECKED_CAST") fun asMap(): Map<String, Any?> = data as Map<String, Any?>
}

enum class OutboxStatus { PENDING, CLAIMED, DONE, DEAD }

/** Where the outbox lives. [SqlOutboxStore] puts it in the application's database so `add` joins the caller's transaction. */
interface OutboxStore {
    fun init() {}
    fun add(message: OutboxMessage, availableAt: Long)
    /** Takes up to [limit] due messages for [leaseMillis]; a claimed message nobody finishes becomes due again (the claimer crashed). */
    fun claim(limit: Int, leaseMillis: Long, now: Long): List<OutboxMessage>
    fun done(id: String)
    fun retry(id: String, availableAt: Long, error: String)
    fun dead(id: String, error: String)
    fun count(status: OutboxStatus): Long
    /** Puts a dead message back in the queue. */
    fun revive(id: String)
    fun dead(): List<Pair<OutboxMessage, String>>
}

/** For tests and single-process apps that do not need atomic publishing. */
class InMemoryOutboxStore : OutboxStore {
    private class Row(val msg: OutboxMessage, var status: OutboxStatus, var availableAt: Long, var claimedUntil: Long = 0, var attempts: Int = 0, var error: String = "")
    private val rows = ConcurrentHashMap<String, Row>()
    override fun add(message: OutboxMessage, availableAt: Long) { rows[message.id] = Row(message, OutboxStatus.PENDING, availableAt) }
    @Synchronized override fun claim(limit: Int, leaseMillis: Long, now: Long): List<OutboxMessage> =
        rows.values.filter { (it.status == OutboxStatus.PENDING || it.status == OutboxStatus.CLAIMED) && it.availableAt <= now && it.claimedUntil <= now }
            .sortedWith(compareBy({ it.msg.createdAt }, { it.msg.id })).take(limit).map { r -> r.status = OutboxStatus.CLAIMED; r.claimedUntil = now + leaseMillis; OutboxMessage(r.msg.id, r.msg.topic, r.msg.payload, r.msg.headers, r.attempts, r.msg.createdAt) }
    override fun done(id: String) { rows.remove(id) }
    override fun retry(id: String, availableAt: Long, error: String) { rows[id]?.let { it.status = OutboxStatus.PENDING; it.availableAt = availableAt; it.attempts++; it.claimedUntil = 0; it.error = error } }
    override fun dead(id: String, error: String) { rows[id]?.let { it.status = OutboxStatus.DEAD; it.error = error; it.attempts++ } }
    override fun count(status: OutboxStatus) = rows.values.count { it.status == status }.toLong()
    override fun revive(id: String) { rows[id]?.let { it.status = OutboxStatus.PENDING; it.attempts = 0; it.availableAt = 0; it.claimedUntil = 0 } }
    override fun dead() = rows.values.filter { it.status == OutboxStatus.DEAD }.map { it.msg to it.error }
}

/**
 * The outbox table in a SQL database (PostgreSQL, MySQL). Because [add] runs on the datastore, inside `@Transactional` / `tx.run { }` it is part of
 * the caller's transaction: the message exists if and only if the business change committed. Several instances may run relays at once: a message is claimed
 * with a conditional UPDATE, so only one of them gets it.
 */
class SqlOutboxStore(private val ds: SqlDatastore, private val table: String = "kest_outbox") : OutboxStore {
    override fun init() {
        ds.nativeUpdate("CREATE TABLE IF NOT EXISTS $table (id VARCHAR(64) PRIMARY KEY, topic VARCHAR(255) NOT NULL, payload TEXT NOT NULL, headers TEXT, status VARCHAR(16) NOT NULL, " +
            "attempts INT NOT NULL, created_at BIGINT NOT NULL, available_at BIGINT NOT NULL, claimed_until BIGINT NOT NULL, last_error TEXT)", emptyArray())
        runCatching { ds.nativeUpdate("CREATE INDEX ${table}_due ON $table (status, available_at)", emptyArray()) }       // already there on the second start
    }
    override fun add(message: OutboxMessage, availableAt: Long) {
        ds.nativeUpdate("INSERT INTO $table (id, topic, payload, headers, status, attempts, created_at, available_at, claimed_until) VALUES (?, ?, ?, ?, 'PENDING', 0, ?, ?, 0)",
            arrayOf(message.id, message.topic, message.payload, Json.stringify(message.headers), message.createdAt, availableAt))
    }
    override fun claim(limit: Int, leaseMillis: Long, now: Long): List<OutboxMessage> {
        val due = ds.rows("SELECT id, topic, payload, headers, attempts, created_at FROM $table WHERE status IN ('PENDING','CLAIMED') AND available_at <= ? AND claimed_until <= ? ORDER BY created_at, id LIMIT $limit", arrayOf(now, now))
        return due.filter { r -> ds.nativeUpdate("UPDATE $table SET status='CLAIMED', claimed_until=? WHERE id=? AND status IN ('PENDING','CLAIMED') AND claimed_until<=?", arrayOf(now + leaseMillis, r["id"], now)) == 1L }.map { r ->
            @Suppress("UNCHECKED_CAST") OutboxMessage(r["id"] as String, r["topic"] as String, r["payload"].toString(), (r["headers"]?.toString()?.let { Json.parseObject(it) } ?: emptyMap()).mapValues { it.value.toString() }, (r["attempts"] as Number).toInt(), (r["created_at"] as Number).toLong())
        }
    }
    override fun done(id: String) { ds.nativeUpdate("DELETE FROM $table WHERE id=?", arrayOf(id)) }
    override fun retry(id: String, availableAt: Long, error: String) { ds.nativeUpdate("UPDATE $table SET status='PENDING', attempts=attempts+1, available_at=?, claimed_until=0, last_error=? WHERE id=?", arrayOf(availableAt, error.take(2000), id)) }
    override fun dead(id: String, error: String) { ds.nativeUpdate("UPDATE $table SET status='DEAD', attempts=attempts+1, last_error=? WHERE id=?", arrayOf(error.take(2000), id)) }
    override fun count(status: OutboxStatus) = ds.nativeScalar("SELECT COUNT(*) FROM $table WHERE status='${status.name}'") ?: 0
    override fun revive(id: String) { ds.nativeUpdate("UPDATE $table SET status='PENDING', attempts=0, available_at=0, claimed_until=0 WHERE id=?", arrayOf(id)) }
    override fun dead(): List<Pair<OutboxMessage, String>> = ds.rows("SELECT id, topic, payload, headers, attempts, created_at, last_error FROM $table WHERE status='DEAD' ORDER BY created_at").map { r ->
        OutboxMessage(r["id"] as String, r["topic"] as String, r["payload"].toString(), emptyMap(), (r["attempts"] as Number).toInt(), (r["created_at"] as Number).toLong()) to (r["last_error"]?.toString() ?: "")
    }
}

class OutboxOptions {
    var store: OutboxStore = InMemoryOutboxStore()
    var pollMillis = 200L
    var batchSize = 50
    /** How long a claimed message is reserved while its handler runs. */
    var leaseMillis = 30_000L
    var maxAttempts = 8
    var baseDelayMillis = 500L
    var maxDelayMillis = 5 * 60_000L
    /** Run the relay in this process. Switch it off in processes that only publish. */
    var relay = true
    internal val handlers = LinkedHashMap<String, (OutboxMessage) -> Unit>()
    /** Delivers messages of [topic] to [handler]; a topic ending in `.*` or `*` matches by prefix. Throw to retry. Delivery is at least once, so handlers must tolerate repeats (use [OutboxMessage.id] as an idempotency key). */
    fun on(topic: String, handler: (OutboxMessage) -> Unit) { handlers[topic] = handler }
}

/**
 * The transactional outbox pattern. Write the message in the same transaction as your data, and a relay delivers it to the broker or API afterwards, so a crash between
 * "saved the order" and "told the other service" can no longer lose the message or announce an order that was rolled back.
 * ```
 * tx.run { orders.save(order); outbox.publish("order.created", mapOf("id" to order.id)) }
 * OutboxModule.forRoot { store = SqlOutboxStore(ds); on("order.created") { m -> kafka.emit("orders", m.payload) } }
 * ```
 * Delivery is at least once and ordered by creation within one relay; failures retry with exponential backoff and, after [OutboxOptions.maxAttempts], are parked as DEAD (see [deadLetters], [revive]).
 */
@Provided
class OutboxService(private val options: OutboxOptions) : OnApplicationBootstrap, OnShutdown {
    private val log = Logger("Outbox")
    private val running = AtomicBoolean(false)
    @Volatile private var relay: io.kest.core.Supervisor? = null
    private val store get() = options.store
    private val stamp = java.util.concurrent.atomic.AtomicLong()
    /** Strictly increasing within this process, so messages published one after the other are delivered in that order. */
    private fun nextStamp(now: Long) = stamp.updateAndGet { maxOf(it + 1, now * 1000) }

    init { store.init() }

    /** Records a message. Call it inside the transaction that changes your data. [payload] may be a String (sent as-is when it is JSON), a map, a list or a data class turned into a map by you. */
    @JvmOverloads fun publish(topic: String, payload: Any?, headers: Map<String, String> = emptyMap(), delayMillis: Long = 0): String {
        val id = UUID.randomUUID().toString(); val now = System.currentTimeMillis()
        val json = if (payload is String && (payload.startsWith("{") || payload.startsWith("["))) payload else Json.stringify(payload)
        store.add(OutboxMessage(id, topic, json, headers, 0, nextStamp(now)), now + delayMillis)
        return id
    }

    override fun onApplicationBootstrap() { if (options.relay) start() }
    override fun onShutdown() { stop() }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        // supervised: a relay that fails unexpectedly is started again, so the outbox keeps draining
        relay = io.kest.core.supervisedThread("outbox-relay", maxRestarts = 100, withinSeconds = 60) { ctx ->
            while (running.get()) {
                ctx.heartbeat()
                val n = try { drain() } catch (e: InterruptedException) { throw e } catch (e: Throwable) { log.error("The relay failed: $e", e); 0 }
                if (n == 0) Thread.sleep(options.pollMillis)
            }
        }
    }
    fun stop() { running.set(false); relay?.stop() }

    /** Delivers what is due right now, once, and returns how many messages were handled. The relay calls this in a loop; tests call it directly. */
    fun drain(): Int {
        val batch = store.claim(options.batchSize, options.leaseMillis, System.currentTimeMillis())
        for (m in batch) {
            val handler = handlerFor(m.topic)
            try {
                if (handler == null) throw IllegalStateException("No handler for topic '${m.topic}'")
                handler(m); store.done(m.id)
            } catch (e: Throwable) {
                val reason = "${e.javaClass.simpleName}: ${e.message}"
                if (m.attempts + 1 >= options.maxAttempts) { store.dead(m.id, reason); log.error("Message ${m.id} (${m.topic}) is dead after ${m.attempts + 1} attempts: $reason"); io.kest.core.ErrorHooks.report(e, "outbox", mapOf("topic" to m.topic, "message" to m.id)) }
                else {
                    val delay = min(options.baseDelayMillis * (1L shl min(m.attempts, 20)), options.maxDelayMillis)
                    store.retry(m.id, System.currentTimeMillis() + delay, reason); log.warn("Message ${m.id} (${m.topic}) failed ($reason); retrying in $delay ms")
                }
            }
        }
        return batch.size
    }

    private fun handlerFor(topic: String): ((OutboxMessage) -> Unit)? =
        options.handlers[topic] ?: options.handlers.entries.firstOrNull { (k, _) -> k.endsWith("*") && topic.startsWith(k.removeSuffix("*")) }?.value

    fun pending() = store.count(OutboxStatus.PENDING) + store.count(OutboxStatus.CLAIMED)
    fun deadCount() = store.count(OutboxStatus.DEAD)
    fun deadLetters(): List<Pair<OutboxMessage, String>> = store.dead()
    /** Sends a dead message through the relay again. */
    fun revive(id: String) = store.revive(id)
}

@Module(global = true)
class OutboxModule {
    companion object {
        @JvmStatic fun register(configure: OutboxOptions.() -> Unit): DynamicModule = forRoot(configure)
        @JvmStatic fun registerAsync(configure: OutboxOptions.(io.kest.core.Resolver) -> Unit): DynamicModule = forRootAsync(configure)
        @JvmStatic fun forRoot(configure: OutboxOptions.() -> Unit = {}): DynamicModule {
            val options = OutboxOptions().apply(configure)
            return DynamicModule(OutboxModule::class, listOf(ProviderDef(type = OutboxService::class, factory = { OutboxService(options) })))
        }
        /** Handlers that need other providers: `forRootAsync { r -> store = SqlOutboxStore(r.get(Orm::class).connection("main") as SqlDatastore); on("x") { r.get(Mailer::class)... } }`. */
        @JvmStatic fun forRootAsync(configure: OutboxOptions.(Resolver) -> Unit): DynamicModule =
            DynamicModule.async(OutboxModule::class, listOf(OutboxService::class)) { r -> forRoot { configure(r) } }
    }
}
