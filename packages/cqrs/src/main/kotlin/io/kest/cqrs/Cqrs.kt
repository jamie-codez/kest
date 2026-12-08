package io.kest.cqrs

import io.kest.core.*
import java.util.WeakHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.reflect.KClass

/** NestJS `ICommand`: a command, typed by what its handler returns. */
interface ICommand<R>

/** NestJS `IQuery`: a query, typed by what its handler returns. */
interface IQuery<R>

/** NestJS `IEvent`: something that happened. Handlers match the event's exact class. */
interface IEvent

/** NestJS `ICommandHandler`: runs one command. Register the class with [CommandHandler]. */
interface ICommandHandler<C : ICommand<R>, R> {
    fun execute(command: C): R
}

/** NestJS `IQueryHandler`: answers one query. Register the class with [QueryHandler]. */
interface IQueryHandler<Q : IQuery<R>, R> {
    fun execute(query: Q): R
}

/** NestJS `IEventHandler`: reacts to events. Register the class with [EventsHandler]; any number of handlers may listen to one event. */
interface IEventHandler<E : IEvent> {
    fun handle(event: E)
}

/**
 * Makes a class the handler of one command, as NestJS `@CommandHandler(CreateOrder)` does:
 * ```
 * @Injectable @CommandHandler(CreateOrder::class)
 * class CreateOrderHandler : ICommandHandler<CreateOrder, String> {
 *     override fun execute(command: CreateOrder): String = ...
 * }
 * ```
 * Exactly one handler per command class. Add `scope = Scope.REQUEST` to `@Injectable` for a handler built per [AsyncContext].
 */
@Discoverable
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class CommandHandler(val command: KClass<out ICommand<*>>)

/** Makes a class the handler of one query class. Exactly one handler per query class. */
@Discoverable
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class QueryHandler(val query: KClass<out IQuery<*>>)

/** Makes a class a handler of one or more event classes. Any number of handlers may listen to the same event. */
@Discoverable
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class EventsHandler(vararg val events: KClass<out IEvent>)

/**
 * NestJS `@Saga()`: a method taking the event stream and returning a stream of commands, as RxJS would:
 * ```
 * @Saga fun shipWhenPaid(events: Stream<IEvent>): Stream<*> =
 *     events.ofType(OrderPaid::class).delay(Duration.ofSeconds(2)).map { ShipOrder(it.orderId) }
 * ```
 * Whatever the returned stream emits is run on the [CommandBus]. Operators are on [Stream].
 */
@Discoverable
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Saga

class CqrsException(message: String) : RuntimeException(message)

/** NestJS `CqrsModuleOptions`, set with `CqrsModule.forRoot { ... }`. */
class CqrsOptions {
    /**
     * What a saga does after its stream fails, when [rethrowUnhandled] is off. [SagaErrorStrategy.COMPLETE] stops the saga.
     * [SagaErrorStrategy.RESUBSCRIBE] subscribes to the stream again after 100 ms, doubling with each error up to 30 s. The delay starts again
     * from 100 ms after a minute without errors. Events published while it waits are missed, and the saga's operators start over (a `buffer` is empty).
     * A command that fails does not fail the stream: it goes to the [UnhandledExceptionBus] and the saga carries on.
     */
    var sagaErrorStrategy: SagaErrorStrategy = SagaErrorStrategy.COMPLETE

    /** Throw failures to whoever published the event or executed the command, instead of publishing them on the [UnhandledExceptionBus]. */
    var rethrowUnhandled: Boolean = false
}

/** What a saga does after its stream fails. See [CqrsOptions.sagaErrorStrategy]. */
enum class SagaErrorStrategy { COMPLETE, RESUBSCRIBE }

/** The class-level annotation of type [A] on a provider, if it has one. */
private inline fun <reified A : Annotation> ProviderDef.classAnnotation(): A? =
    attachments.filterIsInstance<Handlers>().flatMap { it.classAnnotations }.filterIsInstance<A>().firstOrNull()

/**
 * Finds the instance that handles a message: the shared singleton, or for a request-scoped handler one instance per [AsyncContext]
 * (a message without a context gets a new one each time).
 */
internal class HandlerLocator(private val container: Container) {
    private val scopes = WeakHashMap<AsyncContext, RequestScope>()

    @Synchronized fun instance(def: ProviderDef, message: Any): Any {
        if (!container.isRequestScoped(def)) return container.instance(def)
        val context = AsyncContext.of(message)
        val scope = if (context == null) container.newRequestScope() else scopes.getOrPut(context) { container.newRequestScope() }
        return scope.instance(def)
    }
}

/**
 * NestJS `CommandBus`: `commandBus.execute(CreateOrder(...))` runs the handler registered for that exact command class and returns what it returns.
 * [commands] is a stream of every command, as it is executed and before its handler runs.
 */
@Provided
class CommandBus(private val container: Container) : OnApplicationBootstrap {
    private val handlers = HashMap<KClass<*>, ProviderDef>()
    private val locator = HandlerLocator(container)
    private val executed = Stream.source<ICommand<*>>()

    val commands: Stream<ICommand<*>> get() = executed.first

    override fun onApplicationBootstrap() {
        for (def in container.providerDefs()) {
            val registration = def.classAnnotation<CommandHandler>() ?: continue
            if (!ICommandHandler::class.java.isAssignableFrom(def.type.java)) throw CqrsException("${def.type.qualifiedName} is annotated @CommandHandler but does not implement ICommandHandler")
            if (handlers.put(registration.command, def) != null) throw CqrsException("Two @CommandHandler classes for ${registration.command.qualifiedName}")
        }
    }

    fun <R> execute(command: ICommand<R>): R {
        val def = handlers[command::class] ?: throw CqrsException("No @CommandHandler for ${command::class.qualifiedName}")
        executed.second(command)
        @Suppress("UNCHECKED_CAST")
        val handler = locator.instance(def, command) as ICommandHandler<ICommand<R>, R>
        return handler.execute(command)
    }
}

/**
 * NestJS `QueryBus`: `queryBus.execute(GetOrder(...))` runs the handler registered for that exact query class.
 * [queries] is a stream of every query, as it is executed.
 */
@Provided
class QueryBus(private val container: Container) : OnApplicationBootstrap {
    private val handlers = HashMap<KClass<*>, ProviderDef>()
    private val locator = HandlerLocator(container)
    private val executed = Stream.source<IQuery<*>>()

    val queries: Stream<IQuery<*>> get() = executed.first

    override fun onApplicationBootstrap() {
        for (def in container.providerDefs()) {
            val registration = def.classAnnotation<QueryHandler>() ?: continue
            if (!IQueryHandler::class.java.isAssignableFrom(def.type.java)) throw CqrsException("${def.type.qualifiedName} is annotated @QueryHandler but does not implement IQueryHandler")
            if (handlers.put(registration.query, def) != null) throw CqrsException("Two @QueryHandler classes for ${registration.query.qualifiedName}")
        }
    }

    fun <R> execute(query: IQuery<R>): R {
        val def = handlers[query::class] ?: throw CqrsException("No @QueryHandler for ${query::class.qualifiedName}")
        executed.second(query)
        @Suppress("UNCHECKED_CAST")
        val handler = locator.instance(def, query) as IQueryHandler<IQuery<R>, R>
        return handler.execute(query)
    }
}

/**
 * NestJS `EventBus`: `eventBus.publish(OrderPlaced(...))` runs each `@EventsHandler` for that exact event class, then feeds the event to the sagas,
 * whose commands go to the [CommandBus]. [events] is a stream of every published event. A handler that throws does not stop the others:
 * the error goes to the [UnhandledExceptionBus].
 */
@Provided
class EventBus(
    private val container: Container,
    private val commands: CommandBus,
    private val unhandled: UnhandledExceptionBus,
    private val options: CqrsOptions,
) : OnApplicationBootstrap, OnModuleDestroy {
    private val handlers = HashMap<KClass<*>, MutableList<ProviderDef>>()
    private val locator = HandlerLocator(container)
    private val published = Stream.source<IEvent>()
    private val retries = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "kest-cqrs-saga").also { it.isDaemon = true } }

    val events: Stream<IEvent> get() = published.first

    override fun onApplicationBootstrap() {
        for (def in container.providerDefs()) {
            val registration = def.classAnnotation<EventsHandler>() ?: continue
            if (!IEventHandler::class.java.isAssignableFrom(def.type.java)) throw CqrsException("${def.type.qualifiedName} is annotated @EventsHandler but does not implement IEventHandler")
            for (event in registration.events) handlers.getOrPut(event) { ArrayList() } += def
        }
        for (saga in container.methodsWith<Saga>()) bindSaga(saga)
    }

    override fun onModuleDestroy() { retries.shutdownNow() }

    fun publish(event: IEvent) {
        for (def in handlers[event::class].orEmpty()) {
            try {
                @Suppress("UNCHECKED_CAST")
                val handler = locator.instance(def, event) as IEventHandler<IEvent>
                handler.handle(event)
            } catch (e: Throwable) {
                unhandled.publish(UnhandledException(e, event, "event handler ${def.type.simpleName}"))
            }
        }
        published.second(event)
    }

    fun publishAll(batch: Iterable<IEvent>) = batch.forEach(::publish)

    private fun bindSaga(saga: BoundMethod<Saga>) {
        val name = saga.method.name
        if (saga.method.params.firstOrNull()?.type?.classifier != Stream::class) throw CqrsException("Saga $name must take the event stream, a Stream<IEvent>")
        var delayMs = 100L
        var lastErrorAt = 0L

        fun subscribe() {
            @Suppress("UNCHECKED_CAST")
            val out = runSuspend { saga.invoke(events) } as? Stream<Any> ?: throw CqrsException("Saga $name must return a Stream")
            out.connect(
                onValue = { command -> runCommand(name, command) },
                onError = { failure ->
                    unhandled.publish(UnhandledException(failure, null, "saga $name"))   // throws instead when rethrowUnhandled is set
                    if (options.sagaErrorStrategy == SagaErrorStrategy.RESUBSCRIBE) {
                        val wait = synchronized(this@EventBus) {
                            val now = System.nanoTime()
                            delayMs = if (lastErrorAt == 0L || now - lastErrorAt > TimeUnit.MINUTES.toNanos(1)) 100L else minOf(delayMs * 2, 30_000L)
                            lastErrorAt = now
                            delayMs
                        }
                        retries.schedule({
                            try { subscribe() } catch (e: Throwable) { unhandled.publish(UnhandledException(e, null, "saga $name")) }
                        }, wait, TimeUnit.MILLISECONDS)
                    }
                },
            )
        }
        subscribe()
    }

    private fun runCommand(saga: String, command: Any) {
        try {
            @Suppress("UNCHECKED_CAST")
            commands.execute(command as ICommand<Any?>)
        } catch (e: Throwable) {
            unhandled.publish(UnhandledException(e, command, "saga $saga"))
        }
    }
}

@Module(global = true)
class CqrsModule {
    companion object {
        @JvmStatic fun register(): DynamicModule = forRoot()

        /** NestJS `CqrsModule.forRoot(options)`: `CqrsModule.forRoot { sagaErrorStrategy = SagaErrorStrategy.RESUBSCRIBE }`. */
        @JvmStatic @JvmOverloads fun forRoot(configure: CqrsOptions.() -> Unit = {}): DynamicModule {
            val options = CqrsOptions().apply(configure)
            return DynamicModule(CqrsModule::class, listOf(
                ProviderDef(type = UnhandledExceptionBus::class, factory = { _ -> UnhandledExceptionBus(options.rethrowUnhandled) }),
                ProviderDef(type = CommandBus::class, factory = { r -> CommandBus(r.get(Container::class)) }),
                ProviderDef(type = QueryBus::class, factory = { r -> QueryBus(r.get(Container::class)) }),
                ProviderDef(type = EventBus::class, factory = { r -> EventBus(r.get(Container::class), r.get(CommandBus::class), r.get(UnhandledExceptionBus::class), options) }),
                ProviderDef(type = EventPublisher::class, factory = { r -> EventPublisher(r.get(EventBus::class)) }),
            ))
        }
    }
}
