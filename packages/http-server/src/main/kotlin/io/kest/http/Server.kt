package io.kest.http

import io.kest.core.Container
import io.kest.core.ProviderDef
import io.kest.core.classesWith
import kotlin.reflect.KClass

interface RunningServer {
    val port: Int
    fun stop()
}

/**
 * Engine SPI: Netty, JDK HttpServer, Vert.x... An adapter only translates its native request into
 * [HttpRequest], calls [HttpApplication.handle], and writes the [HttpResponse] back.
 */
interface HttpAdapter {
    fun start(app: HttpApplication): RunningServer
}

/** A route added by a package rather than a controller (API docs, health checks, metrics...). */
class MountedRoute(
    val method: HttpMethod,
    val path: String,
    /** When false (default) the app's global guards do NOT run, so e.g. the docs stay reachable without a token. */
    val applyGlobalGuards: Boolean,
    val handler: suspend (HttpContext) -> HttpResponse,
)

/** Application-wide HTTP settings, mirroring NestJS's `app.useGlobalPipes(...)`. */
class HttpConfig(val container: Container) {
    internal val mounted = ArrayList<MountedRoute>()
    internal val webSockets = LinkedHashMap<String, WebSocketHandler>()

    /** Accepts WebSocket upgrades on [path]. Needs an engine that supports it (Netty). */
    fun mountWebSocket(path: String, handler: WebSocketHandler) { webSockets["/" + path.trim('/')] = handler }

    /** For packages that serve their own endpoints: `config.mount(HttpMethod.GET, "/docs") { ctx -> ... }`. */
    fun mount(method: HttpMethod, path: String, applyGlobalGuards: Boolean = false, handler: suspend (HttpContext) -> HttpResponse) {
        mounted += MountedRoute(method, path, applyGlobalGuards, handler)
    }

    internal val guards = ArrayList<Any>()
    internal val interceptors = ArrayList<Any>()
    internal val filters = ArrayList<Any>()
    internal val middleware = ArrayList<Pair<Any, MiddlewareBinding?>>()
    internal var prefix = ""
    internal var prefixExclude: List<String> = emptyList()
    internal var versioning: Versioning? = null
    internal var notFound: (suspend (HttpRequest) -> HttpResponse?)? = null
    /** Called for a request no route matches; answer it, or return null for the usual 404. See [useReverseProxy]. */
    fun fallback(handler: suspend (HttpRequest) -> HttpResponse?) { notFound = handler }

    // Java-friendly forms taking `Class` instead of `KClass`.
    fun useGuards(vararg types: Class<out Guard>) { guards.addAll(types.map { it.kotlin }) }
    fun useInterceptors(vararg types: Class<out Interceptor>) { interceptors.addAll(types.map { it.kotlin }) }
    fun useFilters(vararg types: Class<out ExceptionFilter>) { filters.addAll(types.map { it.kotlin }) }
    fun usePipes(vararg types: Class<out Pipe>) { pipes.addAll(types.map { it.kotlin }) }

    fun useInterceptors(vararg types: KClass<out Interceptor>) { interceptors.addAll(types) }
    fun useInterceptors(vararg instances: Interceptor) { interceptors.addAll(instances) }
    fun useFilters(vararg types: KClass<out ExceptionFilter>) { filters.addAll(types) }
    fun useFilters(vararg instances: ExceptionFilter) { filters.addAll(instances) }

    /**
     * Adds middleware, optionally only for some paths (`*` = one segment, `**` = anything): NestJS `consumer.apply(mw).forRoutes(...)`.
     * Middleware runs in the order added.
     */
    @JvmOverloads
    fun useMiddleware(middleware: Middleware, forRoutes: List<String> = emptyList(), exclude: List<String> = emptyList(), methods: Set<HttpMethod>? = null, nonBlocking: Boolean = false) {
        this.middleware += middleware to MiddlewareBinding(middleware, forRoutes, exclude, methods, nonBlocking)
    }
    fun useMiddleware(type: KClass<out Middleware>, forRoutes: List<String> = emptyList(), exclude: List<String> = emptyList(), methods: Set<HttpMethod>? = null) {
        this.middleware += type to MiddlewareBinding(Middleware { _, _ -> error("unresolved") }, forRoutes, exclude, methods)
    }

    /** `app.enableCors()` */
    @JvmOverloads fun enableCors(options: CorsOptions = CorsOptions()) { useMiddleware(CorsMiddleware(options), nonBlocking = true) }
    /** gzip responses larger than [minBytes] */
    @JvmOverloads fun useCompression(minBytes: Int = 1024) { useMiddleware(CompressionMiddleware(minBytes), nonBlocking = true) }
    /** `app.use(helmet())` */
    fun useSecurityHeaders(configure: SecurityHeaders.() -> Unit = {}) { useMiddleware(SecurityHeaders().apply(configure).middleware(), nonBlocking = true) }
    /** `express-session`: `ctx.session["cart"] = ...`, or a `Session` handler parameter. */
    fun useSession(configure: SessionOptions.() -> Unit = {}) { useMiddleware(SessionMiddleware(SessionOptions().apply(configure))) }
    /** Double-submit-cookie CSRF protection. */
    fun useCsrf(configure: CsrfOptions.() -> Unit = {}) { useMiddleware(CsrfMiddleware(CsrfOptions().apply(configure)), nonBlocking = true) }
    /** `ServeStaticModule`: files under [directory] at [prefix]. */
    @JvmOverloads fun serveStatic(prefix: String, directory: String, index: String? = "index.html", maxAgeSeconds: Long = 0) {
        useMiddleware(StaticFilesMiddleware(prefix, java.nio.file.Path.of(directory), index, maxAgeSeconds))
    }

    /** `app.setGlobalPrefix("api")`. Paths in [exclude] (and below) keep no prefix. */
    @JvmOverloads fun setGlobalPrefix(prefix: String, exclude: List<String> = emptyList()) { this.prefix = prefix; this.prefixExclude = exclude }
    internal val modulePaths = LinkedHashMap<KClass<*>, String>()

    /** A group of modules under a path: `routeModule(AdminModule::class, "/admin") { routeModule(UsersModule::class, "/users") }` (NestJS `RouterModule.register`). */
    inner class RouteTree internal constructor(private val parent: String) {
        fun routeModule(module: KClass<*>, path: String, children: (RouteTree.() -> Unit)? = null) {
            val full = joinPaths(parent, path); modulePaths[module] = full
            children?.let { RouteTree(full).it() }
        }
    }
    /**
     * Every controller of [module] is served below [path]: `GET /users` of `UsersModule` becomes `GET /admin/users` after `routeModule(UsersModule::class, "/admin")`.
     * The block nests modules, adding the paths together. The global prefix still comes first.
     */
    fun routeModule(module: KClass<*>, path: String, children: (RouteTree.() -> Unit)? = null) = RouteTree("").routeModule(module, path, children)

    /** The URL path of a route as served: global prefix, module path, then the controller's own path. For packages that describe routes (the API reference). */
    fun servedPath(def: ProviderDef, relative: String): String {
        val owner = container.modules.firstOrNull { m -> m.controllers.any { it === def } }?.type
        val withModule = joinPaths(owner?.let { modulePaths[it] } ?: "", relative)
        return if (prefix.isEmpty() || prefixExclude.any { ex -> withModule == ex || withModule.startsWith("$ex/") }) withModule else joinPaths("/${prefix.trim('/')}", withModule)
    }

    /** `app.enableVersioning(...)`; mark controllers and handlers with `@Version("1")`. */
    fun enableVersioning(versioning: Versioning) { this.versioning = versioning }
    internal val pipes = ArrayList<Any>()

    /** Guards that run on every route before the controller's and handler's own, like `app.useGlobalGuards(...)`. */
    fun useGuards(vararg types: KClass<out Guard>) { guards.addAll(types) }
    fun useGuards(vararg instances: Guard) { guards.addAll(instances) }   // Pipe instances or KClass<out Pipe> to resolve from the container

    /** Pipes are resolved from the container, so they may be @Injectable and have dependencies. */
    fun usePipes(vararg types: KClass<out Pipe>) { pipes.addAll(types) }
    fun usePipes(vararg instances: Pipe) { pipes.addAll(instances) }
}

/** Starts an HTTP server for this container's controllers. */
fun Container.http(adapter: HttpAdapter, codec: Codec? = null, configure: HttpConfig.() -> Unit = {}): RunningServer {
    val config = HttpConfig(this).apply(configure)
    // NestJS `NestModule.configure(consumer)`: every module that implements it binds its middleware here
    modules.forEach { m ->
        if (io.kest.http.NestModule::class.java.isAssignableFrom(m.type.java)) {
            val module = (getOrNull(m.type as KClass<Any>) ?: create(m.type as KClass<Any>)) as io.kest.http.NestModule
            module.configure(MiddlewareConsumer(config, this))
        }
    }
    val pipes = config.pipes.map { if (it is KClass<*>) @Suppress("UNCHECKED_CAST") get(it as KClass<Any>) as Pipe else it as Pipe } + classesWith(AppPipe::class).mapNotNull { it.first as? Pipe }
    // @AppGuard / @AppInterceptor classes are providers that apply to every route (NestJS APP_GUARD / APP_INTERCEPTOR)
    val appGuards = classesWith(AppGuard::class).mapNotNull { it.first as? Guard }
    val appInterceptors = classesWith(AppInterceptor::class).mapNotNull { it.first as? Interceptor }
    val guards = config.guards.map { if (it is KClass<*>) @Suppress("UNCHECKED_CAST") (it as KClass<Guard>).let { t -> getOrNull(t) ?: (builtinFor(t, this) as Guard?) ?: throw io.kest.core.KestException("Guard ${t.qualifiedName} is not a provider") } else it as Guard } + appGuards
    fun <T : Any> resolveAll(items: List<Any>, what: String): List<T> = items.map {
        @Suppress("UNCHECKED_CAST")
        if (it is KClass<*>) ((it as KClass<T>).let { t -> getOrNull(t) ?: (builtinFor(t, this) as T?) ?: throw io.kest.core.KestException("$what ${t.qualifiedName} is not a provider") }) else it as T
    }
    val middleware = config.middleware.map { (m, binding) ->
        if (m is KClass<*>) {
            @Suppress("UNCHECKED_CAST")
            binding!!.with(getOrNull(m as KClass<Middleware>) ?: throw io.kest.core.KestException("Middleware ${m.qualifiedName} is not a provider"))
        } else binding!!
    }
    // @Catch(global = true) filters: after the filters given to useFilters, before controller advice
    val catchAll = classesWith(Catch::class).filter { it.second.global }.mapNotNull { it.first as? ExceptionFilter }
    val advice = AdviceFilter(this).takeIf { !it.isEmpty }       // @ControllerAdvice: after the explicit filters, before the default error
    val options = HttpOptions(resolveAll<Interceptor>(config.interceptors, "Interceptor") + appInterceptors,(resolveAll<ExceptionFilter>(config.filters, "Filter") + catchAll).distinct() + listOfNotNull(advice), middleware, config.prefix, config.prefixExclude, config.versioning, providers().map { it.second }.filterIsInstance<ErrorReporter>(), config.modulePaths.toMap(), config.notFound)
    val app = HttpApplication(this, codec, pipes, guards, config.mounted, options, config.webSockets)
    val resolver = io.kest.core.Logger("RoutesResolver"); val explorer = io.kest.core.Logger("RouterExplorer")
    // like NestJS: the controller, then each route as {path, METHOD}
    controllerDefs().forEach { c -> c.attachments.filterIsInstance<HttpController>().firstOrNull()?.let { resolver.log("${c.type.simpleName} {${it.basePath.ifEmpty { "/" }}}:") } }
    app.routes.forEach { r -> val (method, path) = r.split(' ', limit = 2).let { it[0] to it.getOrElse(1) { "/" } }; explorer.log("Mapped {$path, $method} route") }
    return adapter.start(app).also { io.kest.core.Logger("KestApplication").log("HTTP server listening on port ${it.port}") }
}
