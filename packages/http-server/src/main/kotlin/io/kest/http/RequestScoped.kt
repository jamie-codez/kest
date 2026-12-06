package io.kest.http

import io.kest.core.Container
import io.kest.core.KestException
import kotlin.reflect.KClass

// NestJS request-scoped guards, interceptors and filters: `@Injectable(scope = Scope.REQUEST)` on a class that is given to
// `@UseGuards`, `@UseInterceptors` or `@UseFilters` makes a new instance for every request, built from that request's scope. Such
// a class is resolved when the request arrives, not at start-up; the wrappers below pick the right instance on each call.

/** Resolves a request-scoped guard, interceptor or filter for the request that is running. */
private fun <T : Any> ExecutionContext.scoped(type: KClass<T>): T {
    @Suppress("UNCHECKED_CAST")
    return http.scope.get(type as KClass<Any>) as T
}

internal class ScopedGuard(private val type: KClass<out Guard>) : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean = ctx.scoped(type).canActivate(ctx)
}

internal class ScopedInterceptor(private val type: KClass<out Interceptor>) : Interceptor {
    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? = ctx.scoped(type).intercept(ctx, next)
}

/**
 * A request-scoped exception filter. It cannot say which exceptions it catches before it is built, so it claims all of them and,
 * once built, answers `null` (not handled) for the ones its own `@Catch` does not name, so the next filter is tried.
 */
internal class ScopedFilter(private val type: KClass<out ExceptionFilter>) : ExceptionFilter {
    override suspend fun catch(exception: Throwable, ctx: ExecutionContext): HttpResponse? {
        val filter = ctx.scoped(type)
        if (filter.catches.isNotEmpty() && filter.catches.none { it.isInstance(exception) }) return null
        return filter.catch(exception, ctx)
    }
}

/** True when [type] is provided request-scoped, so the item must be resolved per request rather than at start-up. */
internal fun Container.isRequestScopedClass(type: KClass<*>): Boolean = isRequestScopedType(type)

/**
 * The item to put in a route, guard, interceptor or filter list for [type]: a wrapper when it is request-scoped, otherwise the instance
 * from the container (or a built-in one). [what] names the kind for the error message ("Guard", "Interceptor", "Filter").
 */
internal fun Container.pipelineItem(type: KClass<*>, what: String): Any {
    if (isRequestScopedClass(type)) return when (what) {
        "Guard" -> ScopedGuard(type as KClass<out Guard>)
        "Interceptor" -> ScopedInterceptor(type as KClass<out Interceptor>)
        "Filter" -> ScopedFilter(type as KClass<out ExceptionFilter>)
        else -> throw KestException("$what ${type.qualifiedName} cannot be request-scoped")
    }
    @Suppress("UNCHECKED_CAST")
    return getOrNull(type as KClass<Any>) ?: builtinFor(type, this)
        ?: throw KestException("$what ${type.qualifiedName} is not a provider. Annotate it @Injectable and list it in a module's providers.")
}
