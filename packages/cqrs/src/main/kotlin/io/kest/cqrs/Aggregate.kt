package io.kest.cqrs

import io.kest.core.*
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/**
 * NestJS `AggregateRoot`. [apply] runs the aggregate's `on<EventName>` method for the event (`onAccountOpened` for `AccountOpened`), then
 * records the event for [commit], so new events and events replayed by [loadFromHistory] change state the same way.
 * ```
 * class Account : AggregateRoot() {
 *     fun open(owner: String) = apply(AccountOpened(owner))
 *     private fun onAccountOpened(e: AccountOpened) { this.owner = e.owner }
 * }
 * eventPublisher.mergeObjectContext(Account()).also { it.open("Ann") }.commit()
 * ```
 */
abstract class AggregateRoot {
    private val recorded = ArrayList<IEvent>()
    private var publish: ((IEvent) -> Unit)? = null

    /** When true, [apply] publishes each event at once instead of recording it for [commit]. */
    protected var autoCommit: Boolean = false

    /** The events applied since the last [commit] or [uncommit]. */
    val uncommittedEvents: List<IEvent> get() = recorded.toList()

    protected fun apply(event: IEvent, isFromHistory: Boolean = false) {
        onHandler(event)?.let { invoke(it, event) }
        if (isFromHistory) return
        if (autoCommit) (publish ?: unbound()).invoke(event) else recorded += event
    }

    /** Applies events that already happened: state changes, nothing is recorded or published. */
    fun loadFromHistory(history: Iterable<IEvent>) = history.forEach { apply(it, isFromHistory = true) }

    /** Publishes the recorded events, in the order they were applied, on the bus this aggregate was merged with. */
    fun commit() {
        val bus = publish ?: unbound()
        val events = recorded.toList()
        recorded.clear()
        events.forEach(bus)
    }

    /** Forgets the recorded events without publishing them. */
    fun uncommit() = recorded.clear()

    internal fun bind(publish: (IEvent) -> Unit) { this.publish = publish }

    private fun unbound(): Nothing =
        throw CqrsException("${javaClass.simpleName} is not merged with an EventPublisher: pass it to mergeObjectContext first")

    private fun onHandler(event: IEvent): Method? {
        val name = "on${event::class.simpleName}"
        return generateSequence<Class<*>>(javaClass) { it.superclass }
            .takeWhile { it != AggregateRoot::class.java }
            .flatMap { it.declaredMethods.asSequence() }
            .firstOrNull { it.name == name && it.parameterCount == 1 && it.parameterTypes[0].isInstance(event) }
    }

    private fun invoke(handler: Method, event: IEvent) {
        handler.trySetAccessible()
        try { handler.invoke(this, event) } catch (e: InvocationTargetException) { throw e.targetException }
    }
}

/**
 * NestJS `EventPublisher`: merges an aggregate with the [EventBus], so its events are published when it commits.
 */
@Provided
class EventPublisher(private val bus: EventBus) {
    /** NestJS `mergeObjectContext`. */
    fun <T : AggregateRoot> mergeObjectContext(aggregate: T): T = aggregate.also { it.bind(bus::publish) }

    /** NestJS `mergeClassContext`, as a factory: every aggregate it creates is already merged. */
    fun <T : AggregateRoot> mergeClassContext(create: () -> T): () -> T = { mergeObjectContext(create()) }
}
