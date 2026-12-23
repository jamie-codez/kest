package io.kest.http

import io.kest.core.Discoverable
import io.kest.core.Injectable
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import kotlin.reflect.KClass

// The request pipeline, in NestJS order:
//   middleware -> guards -> interceptors (before) -> pipes + handler -> interceptors (after) -> exception filters

// ---- Middleware ----

/**
 * Wraps the whole request, before routing (so it also sees 404s and CORS preflights). Call [next] to continue, or return a
 * response to stop. Register with `useMiddleware(...)`, optionally only for some paths (see `useMiddleware`).
 */
fun interface Middleware {
    suspend fun handle(request: HttpRequest, next: suspend (HttpRequest) -> HttpResponse): HttpResponse
}

/**
 * Where a middleware runs. [forRoutes] and [exclude] are route patterns (see [compileRoute]); [scoped] and [excludeScoped] are the same with a method
 * per pattern (NestJS `forRoutes({ path, method })`, null = every method). [bare] means the patterns are declared without the global prefix, as
 * NestJS's `consumer.apply(...).forRoutes(...)` declares them, so they are matched against the path without it.
 */
class MiddlewareBinding(
    val middleware: Middleware,
    private val forRoutes: List<String> = emptyList(),
    private val exclude: List<String> = emptyList(),
    val methods: Set<HttpMethod>? = null,
    val nonBlocking: Boolean = false,
    val bare: Boolean = false,
    private val scoped: List<Pair<String, Set<HttpMethod>?>> = emptyList(),
    private val excludeScoped: List<Pair<String, Set<HttpMethod>?>> = emptyList(),
) {
    private val include: List<Pair<Regex, Set<HttpMethod>?>> = forRoutes.map { compileRoute(it) to null } + scoped.map { compileRoute(it.first) to it.second }
    private val skip: List<Pair<Regex, Set<HttpMethod>?>> = exclude.map { compileRoute(it) to null } + excludeScoped.map { compileRoute(it.first) to it.second }

    /** The same path settings with a (resolved) middleware instance. */
    fun with(m: Middleware) = MiddlewareBinding(m, forRoutes, exclude, methods, nonBlocking, bare, scoped, excludeScoped)

    /** Whether the middleware runs for [r]. [path] is the path to match: the request path, or the path without the global prefix when [bare]. */
    fun applies(r: HttpRequest, path: String = r.path): Boolean {
        if (methods != null && r.method !in methods) return false
        fun hit(entry: Pair<Regex, Set<HttpMethod>?>) = entry.first.matches(path) && (entry.second == null || r.method in entry.second!!)
        if (skip.any(::hit)) return false
        return include.isEmpty() || include.any(::hit)
    }
}

/**
 * Compiles a route pattern. Kest's own patterns still work: `*` is one path segment and `**` any depth. The NestJS forms are accepted too:
 * `*name` (a named wildcard, any depth: `*splat`), `:name` (one segment) and `{...}` (an optional part, so `abcd/{*splat}` also matches `abcd`).
 * A trailing slash is optional. A plain path matches only itself, so add a wildcard such as `cats/{*splat}` to include the routes below it.
 */
internal fun compileRoute(pattern: String): Regex {
    val p = pattern.trim('/')          // written with or without the leading slash, as NestJS allows
    val sb = StringBuilder()
    var i = 0
    fun identifierEnd(from: Int): Int { var j = from; while (j < p.length && (p[j].isLetterOrDigit() || p[j] == '_')) j++; return j }
    while (i < p.length) {
        val c = p[i]
        when {
            c == '*' && i + 1 < p.length && p[i + 1] == '*' -> { sb.append(".*"); i += 2; continue }
            c == '*' && i + 1 < p.length && p[i + 1].isLetter() -> { sb.append(".+"); i = identifierEnd(i + 1); continue }
            c == '*' -> sb.append("[^/]*")
            c == ':' && i + 1 < p.length && p[i + 1].isLetter() -> { sb.append("[^/]+"); i = identifierEnd(i + 1); continue }
            c == '{' -> sb.append("(?:")
            c == '}' -> sb.append(")?")
            else -> sb.append(Regex.escape(c.toString()))
        }
        i++
    }
    return Regex("/?${sb}/?")
}

// ---- Interceptors ----

/** The rest of the chain, as seen by an interceptor. */
fun interface CallHandler { suspend fun handle(): Any? }

/**
 * Wraps a handler call: run code before, call `next.handle()` (or skip it, e.g. to serve from a cache), then transform the
 * result or the failure. Like a NestJS `NestInterceptor` with RxJS `map`/`tap`/`catchError`, in plain code.
 */
fun interface Interceptor {
    suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any?
}

/** `@UseInterceptors(LoggingInterceptor::class)` on a controller or handler. */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.ANNOTATION_CLASS) @Retention(AnnotationRetention.RUNTIME)
@Repeatable
annotation class UseInterceptors(vararg val value: KClass<out Interceptor>)

/** Turns your own annotation into a decorator that applies an interceptor: `@Intercepted(CacheInterceptor::class) annotation class Cached(val ttl: Int)`. */
@Target(AnnotationTarget.ANNOTATION_CLASS) @Retention(AnnotationRetention.RUNTIME)
@Repeatable
annotation class Intercepted(val interceptor: KClass<out Interceptor>)

// ---- Exception filters ----

/** The JSON error every built-in handler writes: `{"statusCode":404,"message":"...","error":"Not Found"}` (`message` is a list when [details] has several entries). */
internal fun jsonError(status: Int, message: String, extra: Map<String, String> = emptyMap(), error: String = reasonPhrase(status), details: List<String> = emptyList(), errorCode: String? = null): HttpResponse {
    val msg = if (details.isEmpty()) jsonQuote(message) else details.joinToString(",", "[", "]") { jsonQuote(it) }
    val code = errorCode?.let { ",\"errorCode\":${jsonQuote(it)}" }.orEmpty()
    val body = """{"statusCode":$status,"message":$msg,"error":${jsonQuote(error)}$code}"""
    return HttpResponse(status, mapOf("content-type" to "application/json") + extra, body.toByteArray())
}

/** A JSON string literal. */
internal fun jsonQuote(s: String): String = buildString {
    append('"')
    for (c in s) when { c == '"' -> append("\\\""); c == '\\' -> append("\\\\"); c < ' ' -> append("\\u%04x".format(c.code)); else -> append(c) }
    append('"')
}

/** Serializes the body an [HttpException] was built with (`HttpException.withBody`). Maps, lists, strings, numbers, booleans and nulls. */
internal fun jsonValue(v: Any?): String = when (v) {
    null -> "null"
    is String -> jsonQuote(v)
    is Boolean, is Int, is Long, is Short, is Byte -> v.toString()
    is Double, is Float -> if (v.toDouble().isFinite()) v.toString() else "null"
    is Number -> v.toString()
    is Map<*, *> -> v.entries.joinToString(",", "{", "}") { (k, x) -> "${jsonQuote(k.toString())}:${jsonValue(x)}" }
    is Iterable<*> -> v.joinToString(",", "[", "]") { jsonValue(it) }
    is Array<*> -> v.joinToString(",", "[", "]") { jsonValue(it) }
    else -> jsonQuote(v.toString())
}

/**
 * The framework's own handler for exceptions nobody else handled: NestJS `BaseExceptionFilter`. It is what answers when no filter or advice does:
 *  - an [HttpException] (`NotFoundException`, `ForbiddenException`, validation errors...) becomes its status with the standard body;
 *  - an invalid paging request becomes a `400`;
 *  - anything else is **logged**, reported to every `ErrorReporter` (Sentry...), and answered with `500 Internal server error`, never leaking the message.
 *
 * Extend it to add your own behaviour and still get the standard answers: handle what you care about, and delegate the rest with `super.catch(...)`:
 * ```
 * @Catch(global = true)
 * class AuditingFilter(private val audit: Audit) : BaseExceptionFilter() {
 *     override suspend fun catch(exception: Throwable, ctx: ExecutionContext): HttpResponse? {
 *         audit.record(ctx.request.path, exception)
 *         return super.catch(exception, ctx)               // the standard JSON error
 *     }
 * }
 * ```
 */
open class BaseExceptionFilter : ExceptionFilter {
    @Volatile internal var reporters: List<ErrorReporter> = emptyList()

    override suspend fun catch(exception: Throwable, ctx: ExecutionContext): HttpResponse? = respond(exception, ctx.request)

    /** The standard answer for [exception]. [extraHeaders] are added to it (for example `allow` on a 405). */
    open fun respond(exception: Throwable, request: HttpRequest?, extraHeaders: Map<String, String> = emptyMap()): HttpResponse = when (exception) {
        is HttpException -> exception.body?.let { body ->
            // NestJS: a whole body was given (`HttpException.withBody`); it is sent as it is, and the cause is only for logging
            HttpResponse(exception.status, mapOf("content-type" to "application/json") + extraHeaders, jsonValue(body).toByteArray())
        } ?: jsonError(exception.status, exception.message ?: reasonPhrase(exception.status), extraHeaders, exception.error, exception.details, exception.errorCode)
        is io.kest.core.InvalidPagingException -> jsonError(400, exception.message ?: "Invalid paging", extraHeaders)
        else -> {
            io.kest.core.Logger("ExceptionsHandler").error("Unhandled exception${request?.let { " on ${logSafe("${it.method}")} ${logSafe(it.path)}" } ?: ""}:${exception.message ?: exception.javaClass.simpleName}", exception)
            reporters.forEach { r -> try { r.report(exception, request) } catch (_: Throwable) { /* a failing reporter must not change the answer */ } }
            jsonError(500, "Internal server error", extraHeaders)
        }
    }
}

/**
 * Turns an exception into a response. List the exception types in [catches] (empty = everything). Return null to decline and
 * let the next filter, or the default handler, deal with it. Handler filters run first, then the controller's, then global ones.
 */
interface ExceptionFilter {
    /** The exception types this filter handles. By default the ones named in [Catch] on the class; none means every exception. */
    val catches: List<KClass<out Throwable>> get() = javaClass.getAnnotation(Catch::class.java)?.value?.toList() ?: emptyList()
    suspend fun catch(exception: Throwable, ctx: ExecutionContext): HttpResponse?
}

/**
 * NestJS `@Catch(HttpException)`: names the exceptions an [ExceptionFilter] handles, and makes the class a provider (no `@Injectable` needed; list it in a module's `providers`).
 * With `global = true` the filter applies to every route without being registered in `useFilters` (NestJS `APP_FILTER`).
 * ```
 * @Catch(PaymentFailed::class) class PaymentFilter : ExceptionFilter {
 *     override suspend fun catch(exception: Throwable, ctx: ExecutionContext) = HttpResponse(402, mapOf("content-type" to "application/json"), """{"error":"payment"}""".toByteArray())
 * }
 * @Get("/pay") @UseFilters(PaymentFilter::class) fun pay() = ...      // or @Catch(PaymentFailed::class, global = true)
 * ```
 * Order: filters on the handler, then on the controller, then global ones (`useFilters`, then `@Catch(global = true)`), then [ControllerAdvice], then the default error.
 * A filter that returns `null` declines, and the next one is tried.
 */
@Injectable
@Discoverable
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class Catch(vararg val value: KClass<out Throwable> = [], val global: Boolean = false)

@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.ANNOTATION_CLASS) @Retention(AnnotationRetention.RUNTIME)
@Repeatable
annotation class UseFilters(vararg val value: KClass<out ExceptionFilter>)

/** Pipes for every parameter of a controller or handler (global ones come from `usePipes`). */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.ANNOTATION_CLASS) @Retention(AnnotationRetention.RUNTIME)
@Repeatable
annotation class UsePipes(vararg val value: KClass<out Pipe>)

// ---- Response decorators ----

/**
 * Promises that this handler (and everything on its route: guards, interceptors, pipes) never blocks the thread: no JDBC, no remote call, no sleeping,
 * no waiting on a lock. The Netty engine then runs it directly on the I/O thread, skipping the hand-off to a virtual thread, which about halves the CPU
 * cost of a request (docs/benchmarks.md). A handler that blocks anyway stalls every connection on that I/O thread, so only mark what you are sure of.
 * Routes without it keep running on virtual threads, where blocking is fine.
 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class NonBlocking

/** Status code for the success response: `@HttpCode(202)`. */
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class HttpCode(val value: Int)

/** Adds a response header: `@SetHeader("Cache-Control", "no-store")`. Repeat for several. (`@Header` binds a request header.) */
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME) @Repeatable
annotation class SetHeader(val name: String, val value: String)

/** Redirects instead of running a body: `@Redirect("/docs", 301)`. A handler may also return [RedirectTo] to choose at runtime. */
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Redirect(val url: String, val status: Int = 302)

class RedirectTo(val url: String, val status: Int = 302)

/** API version(s) a controller or handler serves, see `enableVersioning`. No @Version means every version. */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.ANNOTATION_CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class Version(vararg val value: String)

enum class VersioningType { URI, HEADER, MEDIA_TYPE }

class Versioning @JvmOverloads constructor(
    val type: VersioningType = VersioningType.URI,
    /** URI: `/v1/users` uses prefix "v". */
    val prefix: String = "v",
    val header: String = "x-api-version",
    /** MEDIA_TYPE: `Accept: application/json;v=2` uses key "v". */
    val key: String = "v",
    /** Used when the client states no version (HEADER / MEDIA_TYPE). */
    val defaultVersion: String? = null,
)

/** Everything `HttpConfig` collects that the application needs at request time. */
class HttpOptions(
    val interceptors: List<Interceptor> = emptyList(),
    val filters: List<ExceptionFilter> = emptyList(),
    val middleware: List<MiddlewareBinding> = emptyList(),
    val globalPrefix: String = "",
    val prefixExclude: List<String> = emptyList(),
    val versioning: Versioning? = null,
    /** Told about every unhandled exception (the 500s). Providers that implement [ErrorReporter] are picked up automatically. */
    val reporters: List<ErrorReporter> = emptyList(),
    /** Modules served below a path, see `HttpConfig.routeModule`. */
    val modulePaths: Map<KClass<*>, String> = emptyMap(),
    /** Answers requests no route matches (a reverse proxy to a front end, for instance). Returning null keeps the normal 404. */
    val notFound: (suspend (HttpRequest) -> HttpResponse?)? = null,
)

/**
 * Receives exceptions nobody handled, with the request they happened on, so they can be sent to an error tracker. Implement it as a provider (or use the `sentry` package) and it is called for
 * every response that becomes a 500. It must not throw and should not block (queue the work); a reporter that fails is ignored and never changes the response.
 */
fun interface ErrorReporter {
    fun report(error: Throwable, request: HttpRequest?)
}

// ---- Built-in middleware ----

class CorsOptions @JvmOverloads constructor(
    /** "*" allows any origin. */
    val origins: List<String> = listOf("*"),
    val methods: List<String> = listOf("GET", "HEAD", "PUT", "PATCH", "POST", "DELETE"),
    /** Empty: reflect the headers the browser asks for. */
    val allowedHeaders: List<String> = emptyList(),
    val exposedHeaders: List<String> = emptyList(),
    val credentials: Boolean = false,
    val maxAgeSeconds: Long = 86_400,
)

/** NestJS `app.enableCors()`. Answers preflight requests itself and decorates the rest. */
class CorsMiddleware(private val o: CorsOptions) : Middleware {
    override suspend fun handle(request: HttpRequest, next: suspend (HttpRequest) -> HttpResponse): HttpResponse {
        val origin = request.header("origin") ?: return next(request)
        val allowed = when {
            "*" in o.origins -> if (o.credentials) origin else "*"      // credentials forbid the literal wildcard
            origin in o.origins -> origin
            else -> return next(request)
        }
        val h = LinkedHashMap<String, String>()
        h["access-control-allow-origin"] = allowed
        if (allowed != "*") h["vary"] = "Origin"
        if (o.credentials) h["access-control-allow-credentials"] = "true"
        if (request.method == HttpMethod.OPTIONS && request.header("access-control-request-method") != null) {
            h["access-control-allow-methods"] = o.methods.joinToString(", ")
            h["access-control-allow-headers"] = o.allowedHeaders.joinToString(", ").ifEmpty { request.header("access-control-request-headers") ?: "" }
            h["access-control-max-age"] = o.maxAgeSeconds.toString()
            h["content-length"] = "0"
            return HttpResponse(204, h)
        }
        if (o.exposedHeaders.isNotEmpty()) h["access-control-expose-headers"] = o.exposedHeaders.joinToString(", ")
        return next(request).withHeaders(h)
    }
}

/** gzip for compressible responses larger than [minBytes] when the client accepts it. */
class CompressionMiddleware(private val minBytes: Int = 1024) : Middleware {
    private val compressible = Regex("^(text/|application/(json|javascript|xml|.*\\+json|.*\\+xml))")
    override suspend fun handle(request: HttpRequest, next: suspend (HttpRequest) -> HttpResponse): HttpResponse {
        val res = next(request)
        val type = res.headers.entries.firstOrNull { it.key.equals("content-type", true) }?.value ?: return res
        if (res.stream != null || res.body.size < minBytes || !compressible.containsMatchIn(type.lowercase())) return res
        if (res.headers.keys.any { it.equals("content-encoding", true) }) return res
        if (request.header("accept-encoding")?.contains("gzip", ignoreCase = true) != true) return res
        val out = ByteArrayOutputStream(res.body.size / 2)
        GZIPOutputStream(out).use { it.write(res.body) }
        return HttpResponse(res.status, res.headers + mapOf("content-encoding" to "gzip", "vary" to "Accept-Encoding"), out.toByteArray(), res.setCookies)
    }
}

/** The headers NestJS apps get from `helmet()`. Set [contentSecurityPolicy] to enable CSP (off by default so inline scripts keep working). */
class SecurityHeaders {
    var contentSecurityPolicy: String? = null
    var hsts: Boolean = true
    var frameOptions: String? = "SAMEORIGIN"
    var referrerPolicy: String? = "no-referrer"

    internal fun middleware() = Middleware { request, next ->
        val h = LinkedHashMap<String, String>()
        h["x-content-type-options"] = "nosniff"
        h["x-dns-prefetch-control"] = "off"
        h["x-download-options"] = "noopen"
        h["x-permitted-cross-domain-policies"] = "none"
        h["cross-origin-opener-policy"] = "same-origin"
        h["cross-origin-resource-policy"] = "same-origin"
        if (hsts) h["strict-transport-security"] = "max-age=15552000; includeSubDomains"
        frameOptions?.let { h["x-frame-options"] = it }
        referrerPolicy?.let { h["referrer-policy"] = it }
        contentSecurityPolicy?.let { h["content-security-policy"] = it }
        next(request).let { res -> HttpResponse(res.status, h + res.headers, res.body, res.setCookies, res.stream) }
    }
}

// ---- Built-in interceptors ----

/**
 * Makes request text safe to write into a log line: control characters (line breaks, tabs, escape codes) are written as escapes,
 * so a path such as `/a%0AFAKE` cannot start a new log entry. The path is decoded before routing, so it can contain them.
 */
internal fun logSafe(text: String): String = buildString(text.length) {
    for (c in text) when {
        c == '\n' -> append("\\n")
        c == '\r' -> append("\\r")
        c == '\t' -> append("\\t")
        // C0 and C1 controls, and the Unicode line and paragraph separators, which some log collectors split records on
        c.code < 0x20 || c.code in 0x7f..0x9f || c == '\u2028' || c == '\u2029' -> append("\\u%04x".format(c.code))
        else -> append(c)
    }
}

/** Logs method, path, controller and handler, and duration of every handler call. Registered with `useInterceptors(LoggingInterceptor::class)`. */
class LoggingInterceptor : Interceptor {
    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? {
        val start = System.nanoTime()
        try { return next.handle() } finally {
            io.kest.core.Logger("LoggingInterceptor").log("${logSafe("${ctx.request.method}")} ${logSafe(ctx.request.path)} -> ${ctx.controller.simpleName}.${ctx.handler} (${(System.nanoTime() - start) / 1_000_000} ms)")
        }
    }
}

/** NestJS `TimeoutInterceptor`: answers 408 when the handler takes longer than [millis]. The handler's thread is interrupted. */
class TimeoutInterceptor(private val millis: Long) : Interceptor {
    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? {
        val caller = Thread.currentThread()
        val fired = java.util.concurrent.atomic.AtomicBoolean(false)
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        // one shared timer thread for every request; the entry is removed again as soon as the request finishes
        val timer = TIMER.schedule({ if (!done.get() && fired.compareAndSet(false, true)) caller.interrupt() }, millis, java.util.concurrent.TimeUnit.MILLISECONDS)
        try { return next.handle() } catch (e: InterruptedException) {
            throw HttpException(HttpStatus.REQUEST_TIMEOUT, "Request timed out after $millis ms")
        } finally {
            done.set(true); timer.cancel(false)
            if (fired.get()) Thread.interrupted()
        }
    }
    private companion object {
        val TIMER = java.util.concurrent.ScheduledThreadPoolExecutor(1) { r -> Thread(r, "kest-timeout").apply { isDaemon = true } }.apply { removeOnCancelPolicy = true }
    }
}

/**
 * NestJS `{ provide: APP_INTERCEPTOR, useClass: LoggingInterceptor }`: an interceptor class that wraps every route of the application. List it in a
 * module's `providers` with this annotation; it is resolved from the container.
 */
@io.kest.core.Injectable
@io.kest.core.Discoverable
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class AppInterceptor
