package io.kest.cqrs

import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * NestJS `AsyncContext`: the identity of one asynchronous operation, such as one request. Attach it to a command, query or event and
 * a request-scoped handler (`@Injectable(scope = Scope.REQUEST)`) is built once for that context and shared by every message in it.
 * A message without a context gets a fresh request-scoped handler for each call.
 * ```
 * val context = AsyncContext()
 * context.attachTo(command)                    // or AsyncContext.merge(event, command) inside a saga
 * commandBus.execute(command)
 * ```
 * Attaching a context to a message keeps the message identity, not its value: two equal commands are two messages.
 */
class AsyncContext : AutoCloseable {
    val id: String = UUID.randomUUID().toString()
    private val closers = CopyOnWriteArrayList<() -> Unit>()

    /** Attaches this context to [target], a command, query or event. Attaching again replaces the earlier context. */
    fun attachTo(target: Any) = AttachedContexts.put(target, this)

    /** Runs [action] when this context is closed. The request-scoped handlers built for the context are closed that way. */
    internal fun onClose(action: () -> Unit) { closers += action }

    /**
     * Ends the operation: the request-scoped handlers built for this context are closed now. Without it they close when the context is
     * garbage collected, or when the container shuts down.
     */
    override fun close() {
        val actions = closers.toList()
        closers.clear()
        actions.forEach { runCatching { it() } }
    }

    companion object {
        /** True when [target] carries a context. */
        fun isAttached(target: Any): Boolean = AttachedContexts.get(target) != null

        /** The context attached to [target], or null. */
        fun of(target: Any): AsyncContext? = AttachedContexts.get(target)

        /**
         * Copies the context of [from] (a message, or an [AsyncContext]) onto [to]. Does nothing when [from] has no context, which is
         * how a saga passes an event's context on to the commands it sends.
         */
        fun merge(from: Any?, to: Any) {
            val context = when (from) {
                null -> null
                is AsyncContext -> from
                else -> AttachedContexts.get(from)
            }
            context?.attachTo(to)
        }
    }
}

/**
 * Attachments by identity. The message keeps no field for it, and an entry goes away when its message is garbage collected.
 */
internal object AttachedContexts {
    private class Entry(target: Any, val context: AsyncContext, queue: ReferenceQueue<Any>) : WeakReference<Any>(target, queue) {
        val hash: Int = System.identityHashCode(target)
    }

    private val gone = ReferenceQueue<Any>()
    private val byHash = HashMap<Int, MutableList<Entry>>()

    @Synchronized fun put(target: Any, context: AsyncContext) {
        purge()
        val entries = byHash.getOrPut(System.identityHashCode(target)) { ArrayList(1) }
        entries.removeAll { it.get() === target }
        entries += Entry(target, context, gone)
    }

    @Synchronized fun get(target: Any): AsyncContext? {
        purge()
        return byHash[System.identityHashCode(target)]?.firstOrNull { it.get() === target }?.context
    }

    private fun purge() {
        while (true) {
            val dead = gone.poll() as? Entry ?: return
            val entries = byHash[dead.hash] ?: continue
            entries.remove(dead)
            if (entries.isEmpty()) byHash.remove(dead.hash)
        }
    }
}
