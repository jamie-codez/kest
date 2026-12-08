package plat

import io.kest.core.Injectable
import io.kest.core.Scope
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
class CreateOrder(val id: String, val item: String) : ICommand<String>
class NotifyCustomer(val id: String) : ICommand<Unit>
class GetOrder(val id: String) : IQuery<Order?>
class OrderCreated(val id: String) : IEvent
class Order(val id: String, val item: String)
class NoHandler : ICommand<Unit>   // deliberately has no @CommandHandler
class CountHandled : ICommand<Int>

class OrderAggregate(val id: String) : AggregateRoot() { fun place() { apply(OrderCreated(id)) } }

object Orders {
    val store = java.util.concurrent.ConcurrentHashMap<String, Order>()
    val log: MutableList<String> = Collections.synchronizedList(ArrayList())
}

@Injectable @CommandHandler(CreateOrder::class)
class CreateOrderHandler(private val publisher: EventPublisher) : ICommandHandler<CreateOrder, String> {
    override fun execute(command: CreateOrder): String {
        Orders.store[command.id] = Order(command.id, command.item)
        publisher.mergeObjectContext(OrderAggregate(command.id).also { it.place() }).commit()
        return command.id
    }
}

@Injectable @CommandHandler(NotifyCustomer::class)
class NotifyCustomerHandler : ICommandHandler<NotifyCustomer, Unit> {
    override fun execute(command: NotifyCustomer) { Orders.log += "notified:${command.id}" }
}

@Injectable @QueryHandler(GetOrder::class)
class GetOrderHandler : IQueryHandler<GetOrder, Order?> {
    override fun execute(query: GetOrder): Order? = Orders.store[query.id]
}

/** Request-scoped: one instance per AsyncContext, so the count is per context. */
@Injectable(scope = Scope.REQUEST) @CommandHandler(CountHandled::class)
class RequestCounterHandler : ICommandHandler<CountHandled, Int> {
    private val count = java.util.concurrent.atomic.AtomicInteger()
    override fun execute(command: CountHandled): Int = count.incrementAndGet()
}

/** A request-scoped dependency that counts its closes: the tests read the count. */
@Injectable(scope = Scope.REQUEST)
class Draft : AutoCloseable {
    var text = ""
    override fun close() { DraftLog.closed.incrementAndGet() }
}
object DraftLog { val closed = AtomicInteger() }

class SetDraft(val text: String) : ICommand<Unit>
class ReadDraft : IQuery<String>

/** The command and the query share one draft when they share an AsyncContext: that is the point of one registry per container. */
@Injectable(scope = Scope.REQUEST) @CommandHandler(SetDraft::class)
class SetDraftHandler(private val draft: Draft) : ICommandHandler<SetDraft, Unit> {
    override fun execute(command: SetDraft) { draft.text = command.text }
}

@Injectable(scope = Scope.REQUEST) @QueryHandler(ReadDraft::class)
class ReadDraftHandler(private val draft: Draft) : IQueryHandler<ReadDraft, String> {
    override fun execute(query: ReadDraft): String = draft.text
}

@Injectable @EventsHandler(OrderCreated::class)
class OrderCreatedHandler : IEventHandler<OrderCreated> {
    override fun handle(event: OrderCreated) { Orders.log += "event:${event.id}" }
}

@Injectable
class OrderSagas {
    /** Every order created is followed by a notification to the customer. */
    @Saga fun notifyOnCreated(events: Stream<IEvent>): Stream<*> = events.ofType(OrderCreated::class).map { NotifyCustomer(it.id) }
}

// ---------------- stream sagas ----------------
class CartEdited(val cart: String, val n: Int) : IEvent
class Remind(val cart: String) : ICommand<Unit>
class Batch(val carts: List<String>) : ICommand<Unit>
class Ping(val id: Int) : IEvent
class Pong(val id: Int) : ICommand<Unit>
class Explode(val id: Int) : IEvent
class Flaky(val id: Int, val fail: Boolean) : IEvent
class Tick(val id: Int) : ICommand<Unit>
class Boom(val id: Int) : ICommand<Unit>

@Injectable
class StreamSagas {
    // copy-on-write: tests iterate it (count, filter) while saga threads append, which a synchronized list does not allow
    companion object { val log: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList() }

    /** Many edits in a burst become one reminder, sent after the cart has been quiet for 200 ms. */
    @Saga fun reminders(events: Stream<IEvent>): Stream<*> = events.ofType(CartEdited::class).debounce(java.time.Duration.ofMillis(200)).map { Remind(it.cart) }
    /** Carts are grouped three at a time. */
    @Saga fun batches(events: Stream<IEvent>): Stream<*> = events.ofType(CartEdited::class).filter { it.n == 0 }.map { it.cart }.buffer(3).map { Batch(it) }
    /** Delayed and filtered: only even pings are answered, after a short wait. */
    @Saga fun pings(events: Stream<IEvent>): Stream<*> = events.ofType(Ping::class).filter { it.id % 2 == 0 }.delay(java.time.Duration.ofMillis(100)).map { Pong(it.id) }
    /** A saga whose command fails: the failure goes to the UnhandledExceptionBus. */
    @Saga fun explosions(events: Stream<IEvent>): Stream<*> = events.ofType(Explode::class).map { Boom(it.id) }
    /** Fails on a bad event: the saga stops, or is subscribed again, per sagaErrorStrategy. */
    @Saga fun flaky(events: Stream<IEvent>): Stream<*> = events.ofType(Flaky::class).map { if (it.fail) error("flaky ${it.id}") else Tick(it.id) }
}

@Injectable @CommandHandler(Remind::class)
class RemindHandler : ICommandHandler<Remind, Unit> {
    override fun execute(command: Remind) { StreamSagas.log += "remind:${command.cart}" }
}

@Injectable @CommandHandler(Batch::class)
class BatchHandler : ICommandHandler<Batch, Unit> {
    override fun execute(command: Batch) { StreamSagas.log += "batch:${command.carts.sorted().joinToString(",")}" }
}

@Injectable @CommandHandler(Pong::class)
class PongHandler : ICommandHandler<Pong, Unit> {
    override fun execute(command: Pong) { StreamSagas.log += "pong:${command.id}" }
}

@Injectable @CommandHandler(Tick::class)
class TickHandler : ICommandHandler<Tick, Unit> {
    override fun execute(command: Tick) { StreamSagas.log += "tick:${command.id}" }
}

@Injectable @CommandHandler(Boom::class)
class BoomHandler : ICommandHandler<Boom, Unit> {
    override fun execute(command: Boom) { error("boom ${command.id}") }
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
    providers = [EmailProcessor::class, PrioProcessor::class, TickProcessor::class, LimitedProcessor::class, CreateOrderHandler::class, NotifyCustomerHandler::class, GetOrderHandler::class, OrderCreatedHandler::class, OrderSagas::class, StreamSagas::class, RemindHandler::class, BatchHandler::class, PongHandler::class, BoomHandler::class, TickHandler::class, RequestCounterHandler::class, SetDraftHandler::class, ReadDraftHandler::class, Draft::class, QueryTokenGuard::class], controllers = [CartController::class, GraphResolvers::class, ChatGateway::class, SecureGateway::class],
)
class PlatformModule
