package io.kest.cqrs

import io.kest.core.*
import kotlin.reflect.KClass

/** Handles one command type, taken from the method's parameter: `@CommandHandler fun handle(cmd: CreateOrder): String`. Exactly one handler per command. */
@Discoverable
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class CommandHandler

/** Answers one query type: `@QueryHandler fun handle(q: FindOrder): Order?`. Exactly one handler per query. */
@Discoverable
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class QueryHandler

/** Reacts to one event type (and its subtypes). Any number of handlers may listen to the same event. */
@Discoverable
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class EventsHandler

/**
 * A saga turns events into further commands, in one of two forms:
 *  - a function: `@Saga fun onPaid(e: OrderPaid): Any? = ShipOrder(e.orderId)`, returning a command, a list of commands, or null; run right after the event handlers;
 *  - a stream, like NestJS: `@Saga fun ship(events: Stream<Any>): Stream<*> = events.ofType(OrderPaid::class).delay(Duration.ofSeconds(1)).map { ShipOrder(it.orderId) }`,
 *    with `ofType`, `filter`, `map`, `flatMap`, `delay`, `debounce`, `throttleFirst`, `buffer`, `bufferTime`, `merge`, `take` and `distinctUntilChanged`.
 */
@Discoverable
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Saga

class CqrsException(message: String) : RuntimeException(message)

private fun handlerKey(m: MethodRef): KClass<*> = (m.params.firstOrNull()?.type?.classifier as? KClass<*>)
    ?: throw CqrsException("Handler ${m.name} needs a parameter naming the command, query or event class")

/** `commandBus.execute(CreateOrder(...))`: runs the command's handler and returns its result. */
@Provided
class CommandBus(private val container: Container) : OnApplicationBootstrap {
    private val handlers = HashMap<KClass<*>, BoundMethod<CommandHandler>>()
    override fun onApplicationBootstrap() {
        for (b in container.methodsWith<CommandHandler>()) { val k = handlerKey(b.method); require(handlers.put(k, b) == null) { "Two @CommandHandler methods for ${k.simpleName}" } }
    }
    @Suppress("UNCHECKED_CAST")
    fun <R> execute(command: Any): R? = runSuspend { (handlers[command::class] ?: handlers.entries.firstOrNull { it.key.isInstance(command) }?.value
        ?: throw CqrsException("No @CommandHandler for ${command::class.qualifiedName}")).invoke(command) } as R?
}

@Provided
class QueryBus(private val container: Container) : OnApplicationBootstrap {
    private val handlers = HashMap<KClass<*>, BoundMethod<QueryHandler>>()
    override fun onApplicationBootstrap() {
        for (b in container.methodsWith<QueryHandler>()) { val k = handlerKey(b.method); require(handlers.put(k, b) == null) { "Two @QueryHandler methods for ${k.simpleName}" } }
    }
    @Suppress("UNCHECKED_CAST")
    fun <R> execute(query: Any): R? = runSuspend { (handlers[query::class] ?: handlers.entries.firstOrNull { it.key.isInstance(query) }?.value
        ?: throw CqrsException("No @QueryHandler for ${query::class.qualifiedName}")).invoke(query) } as R?
}

/** `eventBus.publish(OrderPlaced(...))`: runs every matching @EventsHandler, then sagas (whose commands go to the [CommandBus]). */
@Provided
class EventBus(private val container: Container, private val commands: CommandBus) : OnApplicationBootstrap {
    private val handlers = ArrayList<Pair<KClass<*>, BoundMethod<EventsHandler>>>()
    private val sagas = ArrayList<Pair<KClass<*>, BoundMethod<Saga>>>()
    private val events = Stream.source<Any>()
    private val log = Logger("Cqrs")

    override fun onApplicationBootstrap() {
        container.methodsWith<EventsHandler>().forEach { handlers += handlerKey(it.method) to it }
        for (s in container.methodsWith<Saga>()) {
            if (s.method.params.firstOrNull()?.type?.classifier == Stream::class) {
                // a stream saga: hand it the event stream and run whatever the stream it returns emits
                @Suppress("UNCHECKED_CAST")
                val out = runSuspend { s.invoke(events.first) } as? Stream<Any> ?: throw CqrsException("Saga ${s.method.name} must return a Stream")
                out.subscribe { item ->
                    try { when (item) { is Iterable<*> -> item.filterNotNull().forEach { commands.execute<Any>(it) }; else -> commands.execute<Any>(item) } }
                    catch (e: Throwable) { log.error("A command from saga ${s.method.name} failed: ${e.message}"); io.kest.core.ErrorHooks.report(e, "cqrs", mapOf("saga" to s.method.name)) }
                }
            } else sagas += handlerKey(s.method) to s
        }
    }

    fun publish(event: Any) {
        events.second(event)
        for ((k, h) in handlers) if (k.isInstance(event)) runSuspend { h.invoke(event) }
        for ((k, s) in sagas) if (k.isInstance(event)) {
            when (val out = runSuspend { s.invoke(event) }) { null -> {}; is Iterable<*> -> out.filterNotNull().forEach { commands.execute<Any>(it) }; else -> commands.execute<Any>(out) }
        }
    }
    fun publishAll(events: Iterable<Any>) = events.forEach(::publish)
}

/**
 * Base class for aggregates. Call [apply] to record an event (and run its `on<Event>` method if you define one with [applyWith]);
 * after saving, `publisher.mergeObjectContext(aggregate).commit()` publishes what was recorded.
 */
abstract class AggregateRoot {
    private val pending = ArrayList<Any>()
    private var bus: EventBus? = null
    val uncommittedEvents: List<Any> get() = pending.toList()
    protected fun apply(event: Any) { pending += event }
    internal fun attach(bus: EventBus) { this.bus = bus }
    /** Publishes the recorded events (if attached to a bus through [EventPublisher]) and clears them. */
    fun commit() { val events = pending.toList(); pending.clear(); bus?.publishAll(events) }
}

/** NestJS `EventPublisher.mergeObjectContext`. */
@Provided
class EventPublisher(private val bus: EventBus) {
    fun <T : AggregateRoot> mergeObjectContext(aggregate: T): T = aggregate.also { it.attach(bus) }
}

@Module(global = true)
class CqrsModule {
    companion object {
        @JvmStatic fun register(): DynamicModule = forRoot()
        @JvmStatic fun forRoot(): DynamicModule = DynamicModule(CqrsModule::class, listOf(
            ProviderDef(type = CommandBus::class, factory = { r -> CommandBus(r.get(Container::class)) }),
            ProviderDef(type = QueryBus::class, factory = { r -> QueryBus(r.get(Container::class)) }),
            ProviderDef(type = EventBus::class, factory = { r -> EventBus(r.get(Container::class), r.get(CommandBus::class)) }),
            ProviderDef(type = EventPublisher::class, factory = { r -> EventPublisher(r.get(EventBus::class)) }),
        ))
    }
}
