package io.kest.http

import kotlinx.coroutines.ThreadContextElement
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Values that follow one request through your code without passing them around: the NestJS `AsyncLocalStorage` recipe. A request id, the signed-in tenant, anything.
 * ```
 * app.http(adapter) { useRequestContext { request -> mapOf("requestId" to (request.header("x-request-id") ?: UUID.randomUUID().toString())) } }
 *
 * @Injectable class Audit { fun log(msg: String) = println("[${RequestContext["requestId"]}] $msg") }       // deep in a service, no parameter needed
 * ```
 * The values live as long as the request and are visible to everything running for it, including threads it starts. Different requests never see each other's values.
 * Outside a request (a scheduled job) the context is empty; open one yourself with [RequestContext.run].
 */
object RequestContext {
    private val local = InheritableThreadLocal<MutableMap<String, Any?>?>()

    operator fun get(key: String): Any? = local.get()?.get(key)
    operator fun set(key: String, value: Any?) { (local.get() ?: error("There is no request context here: wrap the code in RequestContext.run { }")).also { if (value == null) it.remove(key) else it[key] = value } }
    /** A copy of everything in the current context (empty outside one). */
    fun snapshot(): Map<String, Any?> = local.get()?.toMap() ?: emptyMap()
    val active: Boolean get() = local.get() != null

    /** Runs [block] with a fresh context holding [initial]; the previous one (if any) is restored afterwards. */
    fun <T> run(initial: Map<String, Any?> = emptyMap(), block: () -> T): T {
        val previous = local.get(); local.set(ConcurrentHashMap<String, Any?>().also { m -> initial.forEach { (k, v) -> if (v != null) m[k] = v } })
        try { return block() } finally { local.set(previous) }
    }
    /** The coroutine version of [run]. The context follows the coroutine onto whatever thread runs it, so `withContext(Dispatchers.IO)` keeps it. */
    suspend fun <T> runSuspending(initial: Map<String, Any?> = emptyMap(), block: suspend () -> T): T {
        val values = ConcurrentHashMap<String, Any?>().also { m -> initial.forEach { (k, v) -> if (v != null) m[k] = v } }
        return withContext(Element(values)) { block() }
    }

    /** Puts the context on each thread the coroutine runs on, and takes it off again when the coroutine leaves that thread. */
    private class Element(private val values: MutableMap<String, Any?>) : ThreadContextElement<MutableMap<String, Any?>?>, AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Element>
        override fun updateThreadContext(context: CoroutineContext): MutableMap<String, Any?>? = local.get().also { local.set(values) }
        override fun restoreThreadContext(context: CoroutineContext, oldState: MutableMap<String, Any?>?) { local.set(oldState) }
    }
}

/** Opens a [RequestContext] for every request, filled by [initial] (which also receives the request). */
fun HttpConfig.useRequestContext(initial: (HttpRequest) -> Map<String, Any?> = { emptyMap() }) {
    useMiddleware(Middleware { request, next -> RequestContext.runSuspending(initial(request)) { next(request) } })
}
