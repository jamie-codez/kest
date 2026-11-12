package io.kest.cqrs

import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.reflect.KClass

/**
 * A push stream of values, the Kotlin counterpart of the RxJS `Observable` a NestJS saga receives and returns:
 * ```
 * @Saga fun shipWhenPaid(events: Stream<Any>): Stream<*> =
 *     events.ofType(OrderPaid::class).delay(Duration.ofSeconds(2)).map { ShipOrder(it.orderId) }
 *
 * @Saga fun reminders(events: Stream<Any>): Stream<*> =
 *     events.ofType(CartUpdated::class).debounce(Duration.ofMinutes(30)).map { RemindCustomer(it.cartId) }
 * ```
 * Whatever the returned stream emits (a command, or a collection of commands) is run on the command bus.
 * Streams are hot: they see events published after the saga is registered. Operators that wait ([delay], [debounce], [bufferTime]) use a shared timer thread
 * and hand values on from it; stateful operators are synchronised, so events published from many threads at once are safe.
 */
class Stream<T : Any> internal constructor(internal val attach: (Sink<T>) -> Unit) {
    internal fun interface Sink<in T> { fun emit(value: T) }

    @Suppress("UNCHECKED_CAST")
    fun <R : Any> ofType(type: KClass<R>): Stream<R> = Stream { out -> attach { v -> if (type.isInstance(v)) out.emit(v as R) } }
    inline fun <reified R : Any> ofType(): Stream<R> = ofType(R::class)

    fun filter(test: (T) -> Boolean): Stream<T> = Stream { out -> attach { v -> if (test(v)) out.emit(v) } }
    fun <R : Any> map(f: (T) -> R?): Stream<R> = Stream { out -> attach { v -> f(v)?.let(out::emit) } }
    /** One value in, any number out (a command per line item, say). */
    fun <R : Any> flatMap(f: (T) -> Iterable<R>): Stream<R> = Stream { out -> attach { v -> f(v).forEach(out::emit) } }
    /** Looks at each value without changing it (logging, metrics). */
    fun tap(f: (T) -> Unit): Stream<T> = Stream { out -> attach { v -> f(v); out.emit(v) } }
    fun take(n: Int): Stream<T> = Stream { out -> val seen = java.util.concurrent.atomic.AtomicInteger(); attach { v -> if (seen.incrementAndGet() <= n) out.emit(v) } }
    fun distinctUntilChanged(): Stream<T> = Stream { out -> var last: Any? = null; var first = true; attach { v -> val emit = synchronized(this) { (first || v != last).also { first = false; last = v } }; if (emit) out.emit(v) } }

    /** Passes every value on after [by], keeping their order. */
    fun delay(by: Duration): Stream<T> = Stream { out -> attach { v -> timer.schedule({ runCatching { out.emit(v) } }, by.toMillis(), TimeUnit.MILLISECONDS) } }

    /** Emits a value only once [quiet] has passed with no newer one (a burst of cart edits becomes one reminder). */
    fun debounce(quiet: Duration): Stream<T> = Stream { out ->
        var pending: ScheduledFuture<*>? = null
        attach { v -> synchronized(this) { pending?.cancel(false); pending = timer.schedule({ runCatching { out.emit(v) } }, quiet.toMillis(), TimeUnit.MILLISECONDS) } }
    }

    /** Emits the first value of each [window] and drops the rest of that window. */
    fun throttleFirst(window: Duration): Stream<T> = Stream { out ->
        var until = 0L
        attach { v -> val go = synchronized(this) { val now = System.nanoTime(); if (now >= until) { until = now + window.toNanos(); true } else false }; if (go) out.emit(v) }
    }

    /** Groups [size] values into a list. */
    fun buffer(size: Int): Stream<List<T>> = Stream { out ->
        val items = ArrayList<T>()
        attach { v -> val full = synchronized(this) { items += v; if (items.size >= size) items.toList().also { items.clear() } else null }; full?.let(out::emit) }
    }

    /** Collects values for [window] and emits them as a list (nothing is emitted for an empty window). */
    fun bufferTime(window: Duration): Stream<List<T>> = Stream { out ->
        val items = ArrayList<T>()
        timer.scheduleAtFixedRate({ val batch = synchronized(items) { items.toList().also { items.clear() } }; if (batch.isNotEmpty()) runCatching { out.emit(batch) } }, window.toMillis(), window.toMillis(), TimeUnit.MILLISECONDS)
        attach { v -> synchronized(items) { items += v } }
    }

    /** Values of this stream and of [other], as they come. */
    fun merge(other: Stream<T>): Stream<T> = Stream { out -> attach(out); other.attach(out) }

    internal fun subscribe(sink: (T) -> Unit) = attach(Sink { sink(it) })

    companion object {
        private val timer = Executors.newScheduledThreadPool(1) { r -> Thread(r, "kest-cqrs-stream").also { it.isDaemon = true } }
        /** A stream you push into, for the event bus and for tests. */
        internal fun <T : Any> source(): Pair<Stream<T>, (T) -> Unit> {
            val listeners = CopyOnWriteArrayList<Sink<T>>()
            return Stream<T> { listeners += it } to { v -> listeners.forEach { l -> runCatching { l.emit(v) } } }
        }
    }
}
