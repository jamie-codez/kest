package io.kest.events

import io.kest.core.*
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.reflect.KClass

/**
 * Runs the method when an event is emitted: `@OnEvent("order.created")`. `*` matches one segment (`order.*`) and `**` any number
 * (`order.**`). The method takes the payload as its only parameter. [async] runs it on its own virtual thread; higher [priority] runs first.
 */
@Discoverable
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class OnEvent(val value: String, val async: Boolean = false, val priority: Int = 0)

/** NestJS `EventEmitter2`. Inject it and call [emit]; listeners are the `@OnEvent` methods plus anything added with [on]. */
@io.kest.core.Provided
class EventEmitter(private val container: Container?) : OnApplicationBootstrap {
    private val log = Logger("EventEmitter")
    private class Listener(val pattern: List<String>, val async: Boolean, val priority: Int, val accepts: KClass<*>?, val call: suspend (Any?) -> Any?)
    private val listeners = CopyOnWriteArrayList<Listener>()

    override fun onApplicationBootstrap() {
        container?.methodsWith<OnEvent>()?.forEach { b ->
            val accepts = b.method.params.firstOrNull()?.type?.classifier as? KClass<*>
            listeners += Listener(b.annotation.value.split('.'), b.annotation.async, b.annotation.priority, accepts) { payload -> if (b.method.params.isEmpty()) b.invoke() else b.invoke(payload) }
        }
        listeners.sortByDescending { it.priority }
    }

    /** Adds a listener at runtime. */
    @JvmOverloads
    fun on(event: String, async: Boolean = false, priority: Int = 0, handler: (Any?) -> Unit) {
        listeners += Listener(event.split('.'), async, priority, null) { handler(it) }
        listeners.sortByDescending { it.priority }
    }

    /**
     * Calls every matching listener in priority order and returns true if there was one. Synchronous listeners run before
     * `emit` returns and their exceptions propagate to the caller; async listeners run on their own thread.
     */
    @JvmOverloads
    fun emit(event: String, payload: Any? = null): Boolean {
        val matching = matching(event, payload)
        for (l in matching) {
            if (l.async) Thread.startVirtualThread { try { runSuspend { l.call(payload) } } catch (e: Throwable) { log.error("Async listener for '$event' failed: ${e.message}", e); io.kest.core.ErrorHooks.report(e, "event", mapOf("event" to event)) } }
            else runSuspend { l.call(payload) }
        }
        return matching.isNotEmpty()
    }

    /** Like [emit] but runs every listener on its own thread and completes with their results. */
    @JvmOverloads
    fun emitAsync(event: String, payload: Any? = null): CompletableFuture<List<Any?>> {
        val futures = matching(event, payload).map { l -> CompletableFuture.supplyAsync({ runSuspend { l.call(payload) } }, java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) }
        return CompletableFuture.allOf(*futures.toTypedArray()).thenApply { futures.map { it.join() } }
    }

    fun listenerCount(event: String): Int = matching(event, null, ignoreType = true).size

    private fun matching(event: String, payload: Any?, ignoreType: Boolean = false): List<Listener> {
        val parts = event.split('.')
        return listeners.filter { l -> matches(l.pattern, parts) && (ignoreType || l.accepts == null || payload == null || l.accepts.isInstance(payload) || l.accepts == Any::class) }
    }

    private fun matches(pattern: List<String>, parts: List<String>, p: Int = 0, i: Int = 0): Boolean {
        if (p == pattern.size) return i == parts.size
        return when (pattern[p]) {
            "**" -> (i..parts.size).any { matches(pattern, parts, p + 1, it) }
            "*" -> i < parts.size && matches(pattern, parts, p + 1, i + 1)
            else -> i < parts.size && pattern[p] == parts[i] && matches(pattern, parts, p + 1, i + 1)
        }
    }
}

/** NestJS `EventEmitterModule.forRoot()`. */
@Module(global = true)
class EventEmitterModule {
    companion object {
        @JvmStatic fun register(): DynamicModule = forRoot()
        @JvmStatic fun forRoot(): DynamicModule = DynamicModule(EventEmitterModule::class, listOf(ProviderDef(type = EventEmitter::class, factory = { r -> EventEmitter(r.get(Container::class)) })))
    }
}
