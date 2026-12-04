package io.kest.http

import io.kest.core.Container
import kotlin.reflect.KClass

/**
 * NestJS `NestModule`: a module that sets up middleware in [configure]. The container calls it once at start-up, for every module that implements it.
 * Middleware is not declared in `@Module`; it is bound here, to routes, so it can name the controllers it applies to:
 * ```
 * @Module(imports = [CatsModule::class])
 * class AppModule : NestModule {
 *     override fun configure(consumer: MiddlewareConsumer) {
 *         consumer.apply(LoggerMiddleware::class).forRoutes("cats")
 *     }
 * }
 * ```
 * A middleware class is resolved from the container (it may be `@Injectable` with dependencies); a function or an instance is used as it is.
 */
interface NestModule {
    fun configure(consumer: MiddlewareConsumer)
}

/** A route for [MiddlewareConsumer]: a path, and optionally the one method it applies to (NestJS `RouteInfo`; `method = null` is every method, `RequestMethod.ALL`). */
data class RouteInfo @JvmOverloads constructor(val path: String, val method: HttpMethod? = null)

/**
 * NestJS `MiddlewareConsumer`: `apply(...)` chooses the middleware, `forRoutes(...)` where it runs, and `exclude(...)` where it does not.
 * Paths are written without the global prefix, as in NestJS. Routes may be given as strings (every method), [RouteInfo]s (one method), or
 * controller classes (every route of that controller). Patterns use the syntax of [compileRoute]: `cats`, `cats/{*splat}`, `*splat`.
 */
class MiddlewareConsumer internal constructor(private val config: HttpConfig, private val container: Container) {

    /** Middleware instances or functions. Use [apply] with classes to have the container create them. */
    fun apply(vararg middleware: Middleware): MiddlewareApplication = MiddlewareApplication(this, middleware.map { it to null })

    /** Middleware classes, resolved from the container (or created when they are not providers). */
    fun apply(vararg types: KClass<out Middleware>): MiddlewareApplication = MiddlewareApplication(this, types.map { null to it })

    internal fun resolve(instance: Middleware?, type: KClass<out Middleware>?): Middleware = instance ?: type!!.let { t ->
        container.getOrNull(t) ?: container.create(t)
    }

    /** The route patterns a controller class serves: its path below its module's path, then every route under it. */
    internal fun controllerPatterns(controller: KClass<*>): List<String> {
        val defs = container.controllerDefs().filter { it.type == controller }
        if (defs.isEmpty()) throw io.kest.core.KestException("forRoutes(${controller.qualifiedName}): not a controller of any module")
        return defs.mapNotNull { def ->
            val http = def.attachments.filterIsInstance<HttpController>().firstOrNull() ?: return@mapNotNull null
            val owner = container.modules.firstOrNull { m -> m.controllers.any { it === def } }?.type
            val modulePath = owner?.let { config.modulePaths[it] } ?: ""
            // the controller's own routes, at any depth below its base path
            joinPaths(modulePath, http.basePath).trimEnd('/') + "{/*splat}"
        }
    }

    internal fun register(middleware: Middleware, forRoutes: List<Pair<String, Set<HttpMethod>?>>, exclude: List<Pair<String, Set<HttpMethod>?>>) {
        config.middleware += middleware to MiddlewareBinding(middleware, bare = true, scoped = forRoutes, excludeScoped = exclude)
    }
}

/** The middleware chosen by [MiddlewareConsumer.apply]. Call [forRoutes] to bind it; [exclude] takes routes to leave out. */
class MiddlewareApplication internal constructor(private val consumer: MiddlewareConsumer, private val items: List<Pair<Middleware?, KClass<out Middleware>?>>) {
    private val excluded = ArrayList<Pair<String, Set<HttpMethod>?>>()

    /** Routes the middleware must not run for. Same forms as [forRoutes]. */
    fun exclude(vararg paths: String): MiddlewareApplication { excluded += paths.map { it to null }; return this }
    fun exclude(vararg routes: RouteInfo): MiddlewareApplication { excluded += routes.map { it.path to it.method?.let(::setOf) }; return this }
    fun exclude(vararg controllers: KClass<*>): MiddlewareApplication { excluded += controllers.flatMap { c -> consumer.controllerPatterns(c).map { it to null } }; return this }

    /** Binds the middleware to paths, routes with a method, or every route of controllers. */
    fun forRoutes(vararg paths: String) = bind(paths.map { it to null })
    fun forRoutes(vararg routes: RouteInfo) = bind(routes.map { it.path to it.method?.let(::setOf) })
    fun forRoutes(vararg controllers: KClass<*>) = bind(controllers.flatMap { c -> consumer.controllerPatterns(c).map { it to null } })

    private fun bind(routes: List<Pair<String, Set<HttpMethod>?>>) {
        val excludeNow = excluded.toList()
        for ((instance, type) in items) consumer.register(consumer.resolve(instance, type), routes, excludeNow)
    }
}
