package io.kest.http

import io.kest.core.BoundMethod
import io.kest.core.Container
import io.kest.core.KestException
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.KClass

/** Global guards, interceptors, filters and pipes for handlers that are not HTTP routes (microservice messages, WebSocket events). */
class PipelineConfig {
    internal val guards = ArrayList<Any>()
    internal val interceptors = ArrayList<Any>()
    internal val filters = ArrayList<Any>()
    internal val pipes = ArrayList<Any>()

    fun useGuards(vararg types: KClass<out Guard>) { guards.addAll(types) }
    fun useGuards(vararg instances: Guard) { guards.addAll(instances) }
    fun useGuards(vararg types: Class<out Guard>) { guards.addAll(types.map { it.kotlin }) }
    fun useInterceptors(vararg types: KClass<out Interceptor>) { interceptors.addAll(types) }
    fun useInterceptors(vararg instances: Interceptor) { interceptors.addAll(instances) }
    fun useInterceptors(vararg types: Class<out Interceptor>) { interceptors.addAll(types.map { it.kotlin }) }
    fun useFilters(vararg types: KClass<out ExceptionFilter>) { filters.addAll(types) }
    fun useFilters(vararg instances: ExceptionFilter) { filters.addAll(instances) }
    fun useFilters(vararg types: Class<out ExceptionFilter>) { filters.addAll(types.map { it.kotlin }) }
    fun usePipes(vararg types: KClass<out Pipe>) { pipes.addAll(types) }
    fun usePipes(vararg instances: Pipe) { pipes.addAll(instances) }
    fun usePipes(vararg types: Class<out Pipe>) { pipes.addAll(types.map { it.kotlin }) }
}

/**
 * Runs the same guards, interceptors, filters and pipes as HTTP routes around a handler that did not arrive over HTTP. The handler sees an
 * [ExecutionContext] built from a stand-in request (for a message: its headers; for a WebSocket event: the handshake), so guards such as
 * `JwtAuthGuard`, `@Role` or the throttler work unchanged.
 */
class HandlerPipeline(private val container: Container, config: PipelineConfig = PipelineConfig()) {
    private class Prepared(val guards: List<Guard>, val interceptors: List<Interceptor>, val filters: List<ExceptionFilter>, val pipes: List<Pipe>)

    private val globalGuards = resolveAll<Guard>(config.guards, "Guard")
    private val globalInterceptors = resolveAll<Interceptor>(config.interceptors, "Interceptor")
    private val globalFilters = resolveAll<ExceptionFilter>(config.filters, "Filter")
    private val globalPipes = resolveAll<Pipe>(config.pipes, "Pipe")
    private val prepared = ConcurrentHashMap<Any, Prepared>()

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> resolveAll(items: List<Any>, what: String): List<T> = items.map {
        if (it is KClass<*>) resolve(it as KClass<T>, what) else it as T
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> resolve(type: KClass<*>, what: String): T =
        container.getOrNull(type as KClass<Any>) as T? ?: (builtinFor(type, container) as T?)
            ?: throw KestException("$what ${type.qualifiedName} is not a provider. Annotate it @Injectable and list it in a module's providers.")

    private fun prepare(b: BoundMethod<*>): Prepared = prepared.getOrPut(b.method) {
        val h = b.handlers
        Prepared(
            (globalGuards + (h.guards + b.method.guards).map { resolve<Guard>(it, "Guard") }).distinct(),
            (globalInterceptors + (h.interceptors + b.method.interceptors).map { resolve<Interceptor>(it, "Interceptor") }).distinct(),
            ((b.method.filters + h.filters).map { resolve<ExceptionFilter>(it, "Filter") } + globalFilters).distinct(),
            (globalPipes + (h.pipes + b.method.pipes).map { resolve<Pipe>(it, "Pipe") }).distinct(),
        )
    }

    /** A filter produced an error response: surfaced to the caller as this exception, carrying the response status and text. */
    class FilteredFailure(status: Int, message: String) : HttpException(status, message)

    /**
     * Runs [handle] (which should decode its arguments and call the method, passing them through `ctx.piped(...)`) inside the pipeline.
     * Throws [HttpException] for guard/pipe/filter outcomes; other exceptions go to filters first.
     */
    suspend fun run(b: BoundMethod<*>, request: HttpRequest, codec: Codec, handle: suspend (HttpContext) -> Any?): Any? {
        val p = prepare(b)
        val ctx = HttpContext(request, emptyMap(), codec, p.pipes)
        val exec = ExecutionContext(ctx, b.owner, b.method.name, b.method.metadata + b.method.annotations, b.handlers.metadata + b.handlers.classAnnotations)
        try {
            for (g in p.guards) if (!g.canActivate(exec)) throw ForbiddenException("Forbidden resource")
            return intercept(p.interceptors, exec, 0) { handle(ctx) }
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Throwable) {
            for (f in p.filters) {
                if (f.catches.isNotEmpty() && f.catches.none { it.isInstance(e) }) continue
                val r = f.catch(e, exec) ?: continue
                throw FilteredFailure(r.status, String(r.body).ifBlank { reasonPhrase(r.status) })
            }
            throw e
        }
    }

    private suspend fun intercept(list: List<Interceptor>, exec: ExecutionContext, i: Int, terminal: suspend () -> Any?): Any? =
        if (i == list.size) terminal() else list[i].intercept(exec, CallHandler { intercept(list, exec, i + 1, terminal) })
}
