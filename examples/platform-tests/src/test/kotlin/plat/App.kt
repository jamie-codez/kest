package plat

import io.kest.core.Injectable
import io.kest.core.Module
import io.kest.cqrs.*
import io.kest.core.Controller
import io.kest.http.*
import io.kest.json.jackson.JacksonJsonModule
import io.kest.queue.*
import io.kest.websocket.*
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

// ---------------- websocket ----------------
class ChatMessage(val room: String = "", val text: String = "")

@WebSocketGateway("/chat")
class ChatGateway(private val server: WsServer) : OnGatewayConnection, OnGatewayDisconnect {
    companion object { val events: MutableList<String> = Collections.synchronizedList(ArrayList()) }
    override fun handleConnection(client: WsClient) {
        val name = client.request.query["name"]?.firstOrNull()
        if (name == null) { client.close(4401, "name required"); return }
        client.attributes["name"] = name; events += "connect:$name"
    }
    override fun handleDisconnect(client: WsClient) { events += "disconnect:${client.attributes["name"]}" }

    @SubscribeMessage("echo") fun echo(text: String): String = text.uppercase()
    @SubscribeMessage("join") fun join(client: WsClient, room: String) { client.join(room); server.to(room).emit("joined", client.attributes["name"]) }
    @SubscribeMessage("say") fun say(client: WsClient, msg: ChatMessage) { server.to(msg.room).emit("message", mapOf("from" to client.attributes["name"], "text" to msg.text), except = client) }
    @SubscribeMessage("boom") fun boom() { throw ForbiddenException("nope") }
}

/** Reads the token from the handshake query string: `ws://host/secure?token=admin-token`. */
@Injectable class QueryTokenGuard : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        val token = ctx.request.query["token"]?.firstOrNull() ?: throw UnauthorizedException("token required")
        ctx.principal = SimplePrincipal(token, if (token == "admin-token") setOf("ADMIN") else setOf("USER"))
        return true
    }
}

@WebSocketGateway("/secure") @UseGuards(QueryTokenGuard::class)
class SecureGateway {
    @SubscribeMessage("whoami") fun whoami(ctx: HttpContext): String = "hello"
    @Role("ADMIN") @SubscribeMessage("admin") fun admin(): String = "admin ok"
    @SubscribeMessage("shout") fun shout(text: String): String = text.uppercase()
}

// ---------------- queue ----------------
class EmailJob(val to: String = "", val n: Int = 0)

@Injectable @Processor("emails", concurrency = 2)
class EmailProcessor {
    companion object {
        val sent: MutableList<String> = Collections.synchronizedList(ArrayList())
        val flakyTries = AtomicInteger()
    }
    @Process("send") fun send(job: EmailJob) { sent += "${job.to}#${job.n}" }
    @Process("flaky") fun flaky(job: EmailJob) { if (flakyTries.incrementAndGet() < 3) error("try ${flakyTries.get()} fails") else sent += "flaky-ok" }
    @Process("always-fails") fun alwaysFails(job: EmailJob) { error("never works") }
    @Process("*") fun other(job: EmailJob, record: JobRecord) { sent += "other:${record.name}" }
}

@Injectable @Processor("prio", concurrency = 1)
class PrioProcessor {
    companion object { val order: MutableList<String> = Collections.synchronizedList(ArrayList()); @Volatile var gate = CountDownLatch(1) }
    @Process("job") fun run(name: String) { if (name == "first") gate.await(); order += name }
}

@Injectable @Processor("ticks", concurrency = 1)
class TickProcessor {
    companion object { val times: MutableList<Long> = Collections.synchronizedList(ArrayList()) }
    @Process("tick") fun tick() { times += System.currentTimeMillis() }
}

@Injectable @Processor("limited", concurrency = 4, limitMax = 3, limitPerMillis = 500)
class LimitedProcessor {
    companion object { val times: MutableList<Long> = Collections.synchronizedList(ArrayList()) }
    @Process("w") fun w(n: Int) { times += System.currentTimeMillis() }
}

// ---------------- cqrs ----------------
class CreateOrder(val id: String, val item: String)
class NotifyCustomer(val id: String)
class GetOrder(val id: String)
class OrderCreated(val id: String)
class Order(val id: String, val item: String)

class OrderAggregate(val id: String) : AggregateRoot() { fun place() { apply(OrderCreated(id)) } }

@Injectable
class OrderHandlers(private val publisher: EventPublisher) {
    companion object { val store = java.util.concurrent.ConcurrentHashMap<String, Order>(); val log: MutableList<String> = Collections.synchronizedList(ArrayList()) }
    @CommandHandler fun create(c: CreateOrder): String {
        store[c.id] = Order(c.id, c.item)
        publisher.mergeObjectContext(OrderAggregate(c.id).also { it.place() }).commit()
        return c.id
    }
    @CommandHandler fun notify(c: NotifyCustomer) { log += "notified:${c.id}" }
    @QueryHandler fun get(q: GetOrder): Order? = store[q.id]
    @EventsHandler fun onCreated(e: OrderCreated) { log += "event:${e.id}" }
    @Saga fun saga(e: OrderCreated): Any? = NotifyCustomer(e.id)
}

// ---------------- stream sagas ----------------
class CartEdited(val cart: String, val n: Int)
class Remind(val cart: String)
class Batch(val carts: List<String>)
class Ping(val id: Int)
class Pong(val id: Int)

@Injectable
class StreamSagas {
    // copy-on-write: tests iterate it (count, filter) while saga threads append, which a synchronized list does not allow
    companion object { val log: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList() }
    @CommandHandler fun remind(c: Remind) { log += "remind:${c.cart}" }
    @CommandHandler fun batch(c: Batch) { log += "batch:${c.carts.sorted().joinToString(",")}" }
    @CommandHandler fun pong(c: Pong) { log += "pong:${c.id}" }

    /** Many edits in a burst become one reminder, sent after the cart has been quiet for 200 ms. */
    @Saga fun reminders(events: Stream<Any>): Stream<*> = events.ofType(CartEdited::class).debounce(java.time.Duration.ofMillis(200)).map { Remind(it.cart) }
    /** Carts are grouped three at a time. */
    @Saga fun batches(events: Stream<Any>): Stream<*> = events.ofType(CartEdited::class).filter { it.n == 0 }.map { it.cart }.buffer(3).map { Batch(it) }
    /** Delayed and filtered: only even pings are answered, after a short wait. */
    @Saga fun pings(events: Stream<Any>): Stream<*> = events.ofType(Ping::class).filter { it.id % 2 == 0 }.delay(java.time.Duration.ofMillis(100)).map { Pong(it.id) }
}

// ---------------- http extras ----------------
@Controller("/cart")
class CartController {
    @Post("/add") fun add(@QueryParam item: String, session: Session): List<String> {
        @Suppress("UNCHECKED_CAST") val items = (session["items"] as? List<String> ?: emptyList()) + item
        session["items"] = items; return items
    }
    @Get fun view(session: Session): Map<String, Any?> = mapOf("items" to (session["items"] ?: emptyList<String>()), "isNew" to session.isNew)
    @Post("/clear") fun clear(session: Session) { session.destroy() }
    @Post("/pay") fun pay() = "paid"
}

@Module(
    imports = [JacksonJsonModule::class, io.kest.websocket.WebSocketModule::class, io.kest.queue.QueueModule::class, io.kest.cqrs.CqrsModule::class],
    providers = [EmailProcessor::class, PrioProcessor::class, TickProcessor::class, LimitedProcessor::class, OrderHandlers::class, StreamSagas::class, QueryTokenGuard::class], controllers = [CartController::class, GraphResolvers::class, ChatGateway::class, SecureGateway::class],
)
class PlatformModule
