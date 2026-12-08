package io.kest.cqrs

import io.kest.core.ErrorHooks
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.reflect.KClass

/**
 * A push stream of values, the Kotlin counterpart of the RxJS `Observable` a NestJS saga receives and returns:
 * ```
 * @Saga fun shipWhenPaid(events: Stream<IEvent>): Stream<*> =
 *     events.ofType(OrderPaid::class).delay(Duration.ofSeconds(2)).map { ShipOrder(it.orderId) }
 *
 * @Saga fun reminders(events: Stream<IEvent>): Stream<*> =
 *     events.ofType(CartUpdated::class).debounce(Duration.ofMinutes(30)).map { RemindCustomer(it.cartId) }
 * ```
 * Whatever the returned stream emits (a command) is run on the command bus.
 * Streams are hot: they see events published after the saga is registered. Operators that wait ([delay], [debounce], [bufferTime]) use a shared timer thread
 * and hand values on from it; stateful operators are synchronised, so events published from many threads at once are safe.
 *
 * A failure is an error in one of the stream's operators (a lambda that throws, say). It ends the stream: a saga's error goes to the
 * [UnhandledExceptionBus], and [EventBus] then either stops the saga or subscribes to it again, per `sagaErrorStrategy`. Once a subscription has
 * ended, its operators do not run again and it stops receiving from the source.
 */
class Stream<T : Any> internal constructor(internal val attach: (Sink<T>) -> Unit) {

    /**
     * Receives what a stream emits, and the failure that ends it. [open] turns false once the subscription the sink belongs to has ended:
     * from then on nothing runs for it.
     */
    internal class Sink<T>(val emit: (T) -> Unit, val fail: (Throwable) -> Unit, val open: () -> Boolean = { true })

    @Suppress("UNCHECKED_CAST")
    fun <R : Any> ofType(type: KClass<R>): Stream<R> = Stream { out -> attach(out.step { v: T -> if (type.isInstance(v)) out.emit(v as R) }) }
    inline fun <reified R : Any> ofType(): Stream<R> = ofType(R::class)

    fun filter(test: (T) -> Boolean): Stream<T> = Stream { out -> attach(out.step { v: T -> if (test(v)) out.emit(v) }) }
    fun <R : Any> map(f: (T) -> R?): Stream<R> = Stream { out -> attach(out.step { v: T -> f(v)?.let { out.emit(it) } }) }
    /** One value in, any number out (a command per line item, say). */
    fun <R : Any> flatMap(f: (T) -> Iterable<R>): Stream<R> = Stream { out -> attach(out.step { v: T -> f(v).forEach { out.emit(it) } }) }
    /** Looks at each value without changing it (logging, metrics). */
    fun tap(f: (T) -> Unit): Stream<T> = Stream { out -> attach(out.step { v: T -> f(v); out.emit(v) }) }
    fun take(n: Int): Stream<T> = Stream { out -> val seen = AtomicInteger(); attach(out.step { v: T -> if (seen.incrementAndGet() <= n) out.emit(v) }) }
    fun distinctUntilChanged(): Stream<T> = Stream { out ->
        val lock = Any()
        var last: Any? = null
        var first = true
        attach(out.step { v: T ->
            val changed = synchronized(lock) { (first || v != last).also { first = false; last = v } }
            if (changed) out.emit(v)
        })
    }

    /** Passes every value on after [by], keeping their order. */
    fun delay(by: Duration): Stream<T> = Stream { out -> attach(out.step { v: T -> timer.schedule(Runnable { out.deliverLater(v) }, by.toMillis(), TimeUnit.MILLISECONDS) }) }

    /** Emits a value only once [quiet] has passed with no newer one (a burst of cart edits becomes one reminder). */
    fun debounce(quiet: Duration): Stream<T> = Stream { out ->
        val lock = Any()
        var pending: ScheduledFuture<*>? = null
        attach(out.step { v: T ->
            synchronized(lock) { pending?.cancel(false); pending = timer.schedule(Runnable { out.deliverLater(v) }, quiet.toMillis(), TimeUnit.MILLISECONDS) }
        })
    }

    /** Emits the first value of each [window] and drops the rest of that window. */
    fun throttleFirst(window: Duration): Stream<T> = Stream { out ->
        val lock = Any()
        var until = 0L
        attach(out.step { v: T ->
            val go = synchronized(lock) { val now = System.nanoTime(); if (now >= until) { until = now + window.toNanos(); true } else false }
            if (go) out.emit(v)
        })
    }

    /** Groups [size] values into a list. */
    fun buffer(size: Int): Stream<List<T>> = Stream { out ->
        val lock = Any()
        val items = ArrayList<T>()
        attach(out.step { v: T ->
            val full = synchronized(lock) { items += v; if (items.size >= size) items.toList().also { items.clear() } else null }
            full?.let { out.emit(it) }
        })
    }

    /** Collects values for [window] and emits them as a list (nothing is emitted for an empty window). */
    fun bufferTime(window: Duration): Stream<List<T>> = Stream { out ->
        val items = ArrayList<T>()
        lateinit var flush: ScheduledFuture<*>
        flush = timer.scheduleAtFixedRate(Runnable {
            // once the subscription has ended, its timer stops with its next tick
            if (!out.open()) { flush.cancel(false); return@Runnable }
            val batch = synchronized(items) { items.toList().also { items.clear() } }
            if (batch.isNotEmpty()) out.deliverLater(batch)
        }, window.toMillis(), window.toMillis(), TimeUnit.MILLISECONDS)
        attach(out.step { v: T -> synchronized(items) { items += v } })
    }

    /** Values of this stream and of [other], as they come. */
    fun merge(other: Stream<T>): Stream<T> = Stream { out -> attach(out); other.attach(out) }

    /** Calls [sink] with each value, from the thread that emits it. A failure of the stream is reported to ErrorHooks and ends the subscription. */
    fun subscribe(sink: (T) -> Unit) = connect(sink) { e -> ErrorHooks.report(e, "cqrs", mapOf("stream" to "subscribe")) }

    /**
     * Calls [onValue] for each value, and [onError] once if the stream fails. After a failure the subscription ignores everything else, and its
     * operators stop running. If [onError] throws, the throw goes to whoever published the value that failed the stream.
     */
    internal fun connect(onValue: (T) -> Unit, onError: (Throwable) -> Unit) {
        val closed = AtomicBoolean(false)
        attach(Sink(
            emit = { v -> if (!closed.get()) onValue(v) },
            fail = { e ->
                if (closed.compareAndSet(false, true)) {
                    try { onError(e) } catch (thrown: Throwable) { throw Escaped(thrown) }
                }
            },
            open = { !closed.get() },
        ))
    }

    companion object {
        private val timer = Executors.newScheduledThreadPool(1) { r -> Thread(r, "kest-cqrs-stream").also { it.isDaemon = true } }

        /**
         * A stream you push into, for the event bus and for tests. A push delivers to every subscription that is still open, and drops the others.
         * A subscriber's rethrown failure does not stop the other subscribers: the push throws the first one after all have received the value.
         */
        internal fun <T : Any> source(): Pair<Stream<T>, (T) -> Unit> {
            val listeners = CopyOnWriteArrayList<Sink<T>>()
            return Stream<T> { listeners += it } to { v ->
                listeners.removeIf { !it.open() }
                var escaped: Escaped? = null
                for (listener in listeners) {
                    try { listener.deliver(v) } catch (e: Escaped) { if (escaped == null) escaped = e }
                }
                escaped?.let { throw it.failure }
            }
        }
    }
}

/**
 * A failure thrown out of a stream's error callback, the way [CqrsOptions.rethrowUnhandled] rethrows. Operators pass it on untouched, so it is
 * not taken for a second failure of the stream, and the publisher receives [failure] itself.
 */
internal class Escaped(val failure: Throwable) : RuntimeException(failure)

/**
 * The sink an operator hands upstream: [onValue] runs for each value while the subscription is open, and anything it throws fails the stream
 * downstream of [this] instead of being lost. A rethrow from downstream is not caught here.
 */
private fun <R, V> Stream.Sink<R>.step(onValue: (V) -> Unit): Stream.Sink<V> =
    Stream.Sink({ v ->
        if (open()) {
            try { onValue(v) } catch (e: Escaped) { throw e } catch (e: Throwable) { fail(e) }
        }
    }, fail, open)

/** Pushes one value on, if the subscription is still open. A failure downstream fails the stream, except a rethrow, which goes to the publisher. */
private fun <R> Stream.Sink<R>.deliver(value: R) {
    if (!open()) return
    try { emit(value) } catch (e: Escaped) { throw e } catch (e: Throwable) { fail(e) }
}

/**
 * [deliver] from a timer thread: a timed stage has no publisher on the stack to throw to, so a rethrown failure is reported to ErrorHooks.
 */
private fun <R> Stream.Sink<R>.deliverLater(value: R) {
    try { deliver(value) } catch (e: Escaped) { ErrorHooks.report(e.failure, "cqrs", mapOf("stream" to "timed")) }
}
