package io.kest.http

import io.kest.core.Container
import io.kest.core.KestException
import io.kest.core.ProviderDef
import io.kest.core.RequestScope
import java.math.BigDecimal
import java.util.UUID
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.typeOf

/** What the processor attaches to a controller's ProviderDef: its base path and routes. */
class HttpController(
    val basePath: String,
    val routes: List<RouteDef>,
    val guards: List<KClass<out Guard>> = emptyList(),
    val metadata: List<Annotation> = emptyList(),
    val interceptors: List<KClass<out Interceptor>> = emptyList(),
    val filters: List<KClass<out ExceptionFilter>> = emptyList(),
    val pipes: List<KClass<out Pipe>> = emptyList(),
    val versions: List<String> = emptyList(),
    val nonBlocking: Boolean = false,
    /** `:tenant.example.com`: serve only requests to a matching host (see `@Controller(host = ...)`). Empty: any host. */
    val host: String = "",
)

/** One route, emitted by the processor. [handler] receives the controller instance and the request context. */
class RouteDef(
    val method: HttpMethod,
    val path: String,
    val returnType: KType? = null,
    val name: String = "",
    val guards: List<KClass<out Guard>> = emptyList(),
    val metadata: List<Annotation> = emptyList(),
    val interceptors: List<KClass<out Interceptor>> = emptyList(),
    val filters: List<KClass<out ExceptionFilter>> = emptyList(),
    val pipes: List<KClass<out Pipe>> = emptyList(),
    val versions: List<String> = emptyList(),
    /** 0 = the default (200, or 201 for POST). */
    val httpCode: Int = 0,
    val responseHeaders: List<Pair<String, String>> = emptyList(),
    val redirectUrl: String? = null,
    val redirectStatus: Int = 302,
    val nonBlocking: Boolean = false,
    val handler: suspend (Any, HttpContext) -> Any?,
) {
    /** `@Sse`: the result is streamed as server-sent events, see [Sse]. Set by the constructor below. */
    var sse: Boolean = false
        private set

    /**
     * The same route, with `@Sse` ([sse]). It is a second constructor rather than a parameter of the one above: that keeps the JVM signature
     * precompiled modules were generated against, which a new parameter would break at start-up with NoSuchMethodError.
     */
    constructor(
        method: HttpMethod, path: String, returnType: KType? = null, name: String = "", guards: List<KClass<out Guard>> = emptyList(),
        metadata: List<Annotation> = emptyList(), interceptors: List<KClass<out Interceptor>> = emptyList(),
        filters: List<KClass<out ExceptionFilter>> = emptyList(), pipes: List<KClass<out Pipe>> = emptyList(), versions: List<String> = emptyList(),
        httpCode: Int = 0, responseHeaders: List<Pair<String, String>> = emptyList(), redirectUrl: String? = null, redirectStatus: Int = 302,
        nonBlocking: Boolean = false, sse: Boolean, handler: suspend (Any, HttpContext) -> Any?,
    ) : this(
        method, path, returnType, name, guards, metadata, interceptors, filters, pipes, versions,
        httpCode, responseHeaders, redirectUrl, redirectStatus, nonBlocking, handler,
    ) {
        this.sse = sse
    }
}

/** String -> typed value conversion for @PathParam/@QueryParam/@Header. Failures become 400s. */
object Converters {
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> convert(raw: String, type: KClass<T>, name: String): T {
        try {
            val value: Any = when (type) {
                String::class -> raw
                Int::class -> raw.toInt()
                Long::class -> raw.toLong()
                Short::class -> raw.toShort()
                Byte::class -> raw.toByte()
                Double::class -> raw.toDouble()
                Float::class -> raw.toFloat()
                Boolean::class -> when (raw.lowercase()) {
                    "true" -> true
                    "false" -> false
                    else -> throw IllegalArgumentException("not a boolean")
                }
                UUID::class -> UUID.fromString(raw)
                BigDecimal::class -> BigDecimal(raw)
                java.math.BigInteger::class -> java.math.BigInteger(raw)
                java.time.Instant::class -> java.time.Instant.parse(raw)
                java.time.LocalDate::class -> java.time.LocalDate.parse(raw)
                java.time.LocalDateTime::class -> java.time.LocalDateTime.parse(raw)
                else -> {
                    if (!type.java.isEnum) throw KestException("No converter for ${type.qualifiedName} (parameter '$name')")
                    type.java.enumConstants.firstOrNull { (it as Enum<*>).name.equals(raw, ignoreCase = true) }
                        ?: throw IllegalArgumentException("not one of ${type.java.enumConstants.joinToString { (it as Enum<*>).name }}")
                }
            }
            return value as T
        } catch (e: java.time.format.DateTimeParseException) {
            throw BadRequestException("Invalid value for '$name': expected ${type.simpleName}")
        } catch (e: IllegalArgumentException) { // includes NumberFormatException
            throw BadRequestException("Invalid value for '$name': expected ${type.simpleName}")
        }
    }
}

/** What generated handlers use to read the request. All binding errors are 400s. */
@io.kest.core.Provided
class HttpContext(
    val request: HttpRequest,
    val pathParams: Map<String, String>,
    val codec: Codec,
    val pipes: List<Pipe> = emptyList(),
    private val scopeFactory: (() -> RequestScope)? = null,
) {
    private var scopeInstance: RequestScope? = null

    /** Providers for this request: request-scoped ones are created here on first use and shared by everything in the request. */
    val scope: RequestScope get() = scopeInstance ?: (scopeFactory ?: throw KestException("This context has no request scope")).invoke()
        .also { it.provide(HttpContext::class, this); it.provide(HttpRequest::class, request); scopeInstance = it }
    /** Closes the request scope, if one was made: the request (or GraphQL subscription) is over. */
    fun disposeScope() { scopeInstance?.close(); scopeInstance = null }

    private var validationGroups: List<Class<*>> = emptyList()
    /** Used by generated code for `@Validated(Group::class) @Body dto`: the body pipes see these groups. */
    fun withValidationGroups(groups: List<Class<*>>): HttpContext { validationGroups = groups; return this }

    internal var raw: RawResponse? = null
    /** The raw response for `@Response res: RawResponse`. */
    fun rawResponse(passthrough: Boolean): RawResponse = RawResponse(this, passthrough).also { raw = it }

    /** Set by an authentication guard; read by authorization guards and handlers. */
    var principal: Principal? = null

    /** Per-request scratch space for middleware, guards and interceptors to share values. */
    val attributes: MutableMap<String, Any?> = HashMap()

    // ---- what the handler can add to the response ----
    internal val responseHeaders = LinkedHashMap<String, String>()
    internal val responseCookies = ArrayList<ResponseCookie>()
    internal var statusOverride: Int? = null
    fun setHeader(name: String, value: String) { responseHeaders[name.lowercase()] = value }
    fun setCookie(cookie: ResponseCookie) { responseCookies += cookie }
    fun status(code: Int) { statusOverride = code }

    /** The caller's address: the first `X-Forwarded-For` entry if a proxy set one, else the socket peer. */
    val ip: String? get() = request.header("x-forwarded-for")?.substringBefore(',')?.trim()?.ifEmpty { null } ?: request.remoteAddress

    fun cookie(name: String): String? = request.cookie(name)

    /** The session of this request. Needs `useSession()` when starting the HTTP server. */
    val session: Session
        get() = request.attributes[SESSION_ATTRIBUTE] as? Session ?: throw io.kest.core.KestException("No session: call useSession() when starting the HTTP server")

    /** Parsed `multipart/form-data` (null for other content types). */
    val multipart: MultipartData? by lazy {
        MultipartParser.boundary(request.header("content-type"))?.let { MultipartParser.parse(request.body, it) }
    }

    /** Text fields of a multipart or url-encoded form. */
    val formFields: Map<String, List<String>>? by lazy {
        multipart?.fields ?: if (request.header("content-type")?.lowercase()?.startsWith("application/x-www-form-urlencoded") == true) parseUrlEncoded(request.body) else null
    }

    fun file(name: String): UploadedFile? = multipart?.files?.get(name)?.firstOrNull()
    fun files(name: String): List<UploadedFile> = multipart?.files?.get(name) ?: emptyList()

    private fun sized(f: UploadedFile, maxSize: Long): UploadedFile {
        if (maxSize >= 0 && f.size > maxSize) throw FileSizeExceededException(f.field, f.filename, f.size.toLong(), maxSize)
        return f
    }
    fun requiredFile(name: String, maxSize: Long = DEFAULT_MAX_FILE_SIZE): UploadedFile =
        piped(sized(file(name) ?: throw BadRequestException("File '$name' is required"), maxSize), ParamKind.FILE, name, typeOf<UploadedFile>()) as UploadedFile
    fun optionalFile(name: String, maxSize: Long = DEFAULT_MAX_FILE_SIZE): UploadedFile? = file(name)?.let { piped(sized(it, maxSize), ParamKind.FILE, name, typeOf<UploadedFile>()) as UploadedFile }
    @Suppress("UNCHECKED_CAST")
    fun fileList(name: String, maxSize: Long = DEFAULT_MAX_FILE_SIZE): List<UploadedFile> = piped(files(name).onEach { sized(it, maxSize) }, ParamKind.FILE, name, typeOf<List<UploadedFile>>()) as List<UploadedFile>

    /** Reads an `@QueryParam` list: `?ids=1&ids=2` and `?ids=1,2` both give [1, 2]. */
    @Suppress("UNCHECKED_CAST")
    inline fun <reified T : Any> queryList(name: String, default: String? = null): List<T> {
        val raw = request.query[name]?.flatMap { it.split(',') }?.filter { it.isNotEmpty() }
            ?: default?.split(',')?.filter { it.isNotEmpty() } ?: emptyList()
        return piped(raw.map { Converters.convert(it, T::class, name) }, ParamKind.QUERY, name, typeOf<List<T>>()) as List<T>
    }

    private fun jsonOfMap(f: Map<String, List<String>>): ByteArray {
        fun q(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") + "\""
        return f.entries.joinToString(",", "{", "}") { (k, v) -> q(k) + ":" + if (v.size == 1) q(v[0]) else v.joinToString(",", "[", "]") { q(it) } }.toByteArray()
    }

    /** `@QueryParam dto: SearchDto`: the whole query string as one object, like NestJS `@Query() dto`. Validated by the global pipes. */
    inline fun <reified T : Any> queryObject(): T = decodeObject(request.query, ParamKind.QUERY, "query", typeOf<T>()) as T

    /** `@PathParam dto: Ids`: all path variables as one object. */
    inline fun <reified T : Any> paramObject(): T = decodeObject(pathParams.mapValues { listOf(it.value) }, ParamKind.PARAM, "param", typeOf<T>()) as T

    @PublishedApi internal fun decodeObject(values: Map<String, List<String>>, kind: ParamKind, name: String, type: KType): Any? {
        val decoded = try { codec.decode(jsonOfMap(values), type) } catch (e: HttpException) { throw e } catch (e: Exception) { throw BadRequestException("Invalid $name: ${e.message?.lineSequence()?.first()}") }
        return piped(decoded, kind, name, type)
    }

    /**
     * `@Body("email") email: String` takes one part of the JSON body: a property, a nested path such as `user.address` or `items.0.name`,
     * or a whole object (`@Body("address") address: Address`). See [BodySelection]. The codec reads the body as a map, so use Jackson.
     */
    @Suppress("UNCHECKED_CAST")
    inline fun <reified T> bodyField(field: String): T {
        val map = try { codec.decode(request.body, typeOf<Map<String, Any?>>()) as? Map<String, Any?> } catch (e: Exception) { throw BadRequestException("Malformed request body") }
            ?: throw BadRequestException("Missing request body")
        val v = BodySelection.select(map, field)
        if (v == null) { if (typeOf<T>().isMarkedNullable) return null as T; throw BadRequestException("Missing body field '$field'") }
        val converted = if (v is T) v else codec.decode(codec.encode(v, null), typeOf<T>())
        return piped(converted, ParamKind.BODY, field, typeOf<T>()) as T
    }

    private val resolvers = HashMap<Class<*>, Any>()

    /** Runs the resolver of a custom parameter decorator (see [ParamDecorator]). Used by generated code. */
    @Suppress("UNCHECKED_CAST")
    fun <A : Annotation> resolveParam(resolver: kotlin.reflect.KClass<out ParamResolver<A>>, annotation: A): Any? {
        val instance = synchronized(resolvers) {
            resolvers.getOrPut(resolver.java) {
                (try { scope.getOrNull(resolver as kotlin.reflect.KClass<Any>) } catch (e: Exception) { null }) ?: resolver.java.getDeclaredConstructor().newInstance()
            }
        } as ParamResolver<A>
        return instance.resolve(annotation, this)
    }

    /** `@QueryParam(default = "20")`: like NestJS `DefaultValuePipe`. */
    inline fun <reified T : Any> queryDefault(name: String, default: String): T =
        queryOrNull<T>(name) ?: (piped(Converters.convert(default, T::class, name), ParamKind.QUERY, name, typeOf<T>()) as T)

    inline fun <reified T : Any> headerDefault(name: String, default: String): T =
        headerOrNull<T>(name) ?: (piped(Converters.convert(default, T::class, name), ParamKind.HEADER, name, typeOf<T>()) as T)

    inline fun <reified T : Any> cookieOrNull(name: String): T? =
        cookie(name)?.let { piped(Converters.convert(it, T::class, name), ParamKind.COOKIE, name, typeOf<T>()) as T? }
    inline fun <reified T : Any> cookieRequired(name: String): T = cookieOrNull<T>(name) ?: throw BadRequestException("Missing cookie '$name'")

    /** Runs the global pipes over a bound argument. Public only because the inline binders below call it. */
    fun piped(value: Any?, kind: ParamKind, name: String, type: KType): Any? {
        var v = value
        for (p in pipes) v = p.transform(v, ArgumentMetadata(kind, name, type, if (kind == ParamKind.BODY) validationGroups else emptyList()))
        return v
    }

    private val ownPipes = java.util.concurrent.ConcurrentHashMap<KClass<*>, Pipe>()
    /** A pipe named on a parameter (`@PathParam("id", ParseIntPipe::class)`): from the container when it is a provider, else created. */
    fun ownPipe(cls: KClass<out Pipe>): Pipe = ownPipes.getOrPut(cls) {
        (scope.getOrNull(cls as KClass<Any>) as? Pipe) ?: (cls.java.getDeclaredConstructor().newInstance() as Pipe)
    }

    /**
     * The raw text of one parameter, through the parameter's own pipes and then the global ones. The first own pipe receives the text.
     * Used by `@PathParam(pipes)`, `@QueryParam(pipes)` and `@Header(pipes)`; the handler's parameter type is the output of the last pipe.
     */
    fun pipedRaw(raw: String, kind: ParamKind, name: String, type: KType, own: List<KClass<out Pipe>>): Any? {
        var v: Any? = raw
        for (cls in own) v = ownPipe(cls).transform(v, ArgumentMetadata(kind, name, type, emptyList()))
        return piped(v, kind, name, type)
    }

    @Suppress("UNCHECKED_CAST")
    inline fun <reified T : Any> paramPiped(name: String, own: List<KClass<out Pipe>>): T =
        pipedRaw(pathParams[name] ?: throw BadRequestException("Missing path parameter '$name'"), ParamKind.PARAM, name, typeOf<T>(), own) as T

    @Suppress("UNCHECKED_CAST")
    inline fun <reified T : Any> queryPiped(name: String, own: List<KClass<out Pipe>>, optional: Boolean, default: String?): T? {
        val raw = request.query[name]?.firstOrNull() ?: default
        if (raw == null) { if (optional) return null; throw BadRequestException("Missing query parameter '$name'") }
        return pipedRaw(raw, ParamKind.QUERY, name, typeOf<T>(), own) as T?
    }

    @Suppress("UNCHECKED_CAST")
    inline fun <reified T : Any> headerPiped(name: String, own: List<KClass<out Pipe>>, optional: Boolean, default: String?): T? {
        val raw = request.header(name) ?: default
        if (raw == null) { if (optional) return null; throw BadRequestException("Missing header '$name'") }
        return pipedRaw(raw, ParamKind.HEADER, name, typeOf<T>(), own) as T?
    }

    @Suppress("UNCHECKED_CAST")
    inline fun <reified T : Any> param(name: String): T =
        piped(Converters.convert(pathParams[name] ?: throw BadRequestException("Missing path parameter '$name'"), T::class, name),
            ParamKind.PARAM, name, typeOf<T>()) as T

    @Suppress("UNCHECKED_CAST")
    inline fun <reified T : Any> queryOrNull(name: String): T? =
        request.query[name]?.firstOrNull()?.let { piped(Converters.convert(it, T::class, name), ParamKind.QUERY, name, typeOf<T>()) as T? }

    inline fun <reified T : Any> query(name: String): T =
        queryOrNull<T>(name) ?: throw BadRequestException("Missing query parameter '$name'")

    @Suppress("UNCHECKED_CAST")
    inline fun <reified T : Any> headerOrNull(name: String): T? =
        request.header(name)?.let { piped(Converters.convert(it, T::class, name), ParamKind.HEADER, name, typeOf<T>()) as T? }

    inline fun <reified T : Any> header(name: String): T =
        headerOrNull<T>(name) ?: throw BadRequestException("Missing header '$name'")

    /** A form submission as a JSON object (string values), so DTOs bind from forms the same way as from JSON. */
    @PublishedApi internal fun formAsJson(): ByteArray? {
        val f = formFields ?: return null
        fun q(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") + "\""
        return f.entries.joinToString(",", "{", "}") { (k, v) -> q(k) + ":" + if (v.size == 1) q(v[0]) else v.joinToString(",", "[", "]") { q(it) } }.toByteArray()
    }

    @Suppress("UNCHECKED_CAST")
    inline fun <reified T> body(): T {
        val type = typeOf<T>()
        val form = formAsJson()
        if (form != null) {
            val decodedForm = try { codec.decode(form, type) } catch (e: HttpException) { throw e } catch (e: Exception) { throw BadRequestException("Malformed form body") }
            return piped(decodedForm, ParamKind.BODY, "body", type) as T
        }
        if (request.body.isEmpty()) {
            if (type.isMarkedNullable) return null as T
            throw BadRequestException("Request body is required")
        }
        val decoded = try {
            codec.decode(request.body, type)
        } catch (e: HttpException) {
            throw e
        } catch (e: Exception) {
            throw BadRequestException("Malformed request body")
        }
        return piped(decoded, ParamKind.BODY, "body", type) as T
    }
}

// ---- Router ----

internal class Route(
    val method: HttpMethod,
    val template: String,
    val def: RouteDef,
    val controller: Any,
    val controllerType: KClass<*>,
    val guards: List<Guard> = emptyList(),
    val classMetadata: List<Annotation> = emptyList(),
    val interceptors: List<Interceptor> = emptyList(),
    val filters: List<ExceptionFilter> = emptyList(),
    val pipes: List<Pipe> = emptyList(),
    val versions: List<String> = emptyList(),
    /** The controller is built per request (it is request-scoped or depends on something that is). */
    val requestScoped: Boolean = false,
    val nonBlocking: Boolean = false,
    val host: String = "",
    /** The controller's own definition: a request-scoped controller is built from the module that declares it, not from another one of its class. */
    val provider: ProviderDef? = null,
) {
    /** Matches `:name` labels of [host] against a request host: the captured names, or null when it does not match (an empty [host] matches everything). */
    private val hostRegex: Regex? = if (host.isEmpty()) null else Regex("^" + host.lowercase().split('.').joinToString("\\.") { l -> if (l.startsWith(":")) "(?<${l.substring(1).replace(Regex("[^A-Za-z0-9]"), "")}>[^.]+)" else Regex.escape(l) } + "$")
    private val hostNames: List<String> = host.split('.').filter { it.startsWith(":") }.map { it.substring(1) }
    fun matchHost(requestHost: String): Map<String, String>? {
        val rx = hostRegex ?: return emptyMap()
        val m = rx.matchEntire(requestHost) ?: return null
        return hostNames.associateWith { n -> m.groups[n.replace(Regex("[^A-Za-z0-9]"), "")]?.value ?: "" }
    }

    /** Set by an engine's blocking watchdog when this `@NonBlocking` route turned out to block: it runs on a worker thread from then on. */
    @Volatile var demoted = false

    /** Other routes with the same method and path that serve different versions (header / media-type versioning). */
    val siblings = ArrayList<Route>()

    /** Variable names in path order, e.g. `/users/{id}/posts/{post}` -> [id, post]. */
    val paramNames: List<String> = splitPath(template).filter { isVar(it) }.map { it.substring(1, it.length - 1) }
}

internal fun isVar(s: String) = s.length > 2 && s.startsWith("{") && s.endsWith("}")

internal sealed interface Match {
    class Found(val route: Route, val params: Map<String, String>) : Match
    class MethodNotAllowed(val allowed: Set<HttpMethod>) : Match
    data object NotFound : Match
}

/**
 * Segment trie. Matching walks the path once, with no splitting and no per-route scan, so lookup cost
 * depends on path depth, not on how many routes the app has. Literal segments are tried before variables
 * (`/users/me` beats `/users/{id}`), with backtracking when the literal branch has no route for the method.
 */
internal class Router(routes: List<Route>) {
    private class Node {
        val statics = HashMap<String, Node>(4)
        var param: Node? = null
        val handlers = java.util.EnumMap<HttpMethod, Route>(HttpMethod::class.java)
    }

    private val root = Node()

    init {
        for (r in routes) {
            var node = root
            for (seg in splitPath(r.template)) {
                node = if (isVar(seg)) node.param ?: Node().also { node.param = it } else node.statics.getOrPut(seg) { Node() }
            }
            // Same method + same shape (variable names ignored) means a clash, unless both are versioned differently.
            val existing = node.handlers[r.method]
            if (existing == null) node.handlers[r.method] = r
            else if (existing.versions.isNotEmpty() && r.versions.isNotEmpty() && (existing.versions + existing.siblings.flatMap { it.versions }).none { it in r.versions }) existing.siblings += r
            // the same path on different hosts: the host picks the route
            else if ((existing.host.isNotEmpty() || r.host.isNotEmpty()) && existing.versions.isEmpty() && r.versions.isEmpty() && (listOf(existing) + existing.siblings).none { it.host == r.host }) existing.siblings += r
            else throw KestException("Duplicate route: ${r.method} ${r.template}")
        }
    }

    /** The route a request would reach, without building its path parameters. */
    fun hint(method: HttpMethod, path: String): Route? = find(root, path, 0, method, ArrayList(2))

    fun match(method: HttpMethod, path: String): Match {
        val values = ArrayList<String>(4)
        val route = find(root, path, 0, method, values)
        if (route != null) {
            val names = route.paramNames
            val params: Map<String, String> = when (names.size) {
                0 -> emptyMap()
                1 -> java.util.Collections.singletonMap(names[0], values[0])
                else -> LinkedHashMap<String, String>(names.size * 2).also { m -> for (i in names.indices) m[names[i]] = values[i] }
            }
            return Match.Found(route, params)
        }
        // Slow path, only for misses: is the path known under another method (405) or not at all (404)?
        val allowed = LinkedHashSet<HttpMethod>()
        collectAllowed(root, path, 0, allowed)
        return if (allowed.isEmpty()) Match.NotFound else Match.MethodNotAllowed(allowed)
    }

    private fun find(node: Node, path: String, from: Int, method: HttpMethod, values: ArrayList<String>): Route? {
        var i = from
        while (i < path.length && path[i] == '/') i++
        if (i >= path.length) return node.handlers[method]
        var j = i
        while (j < path.length && path[j] != '/') j++
        val seg = path.substring(i, j)
        node.statics[seg]?.let { child -> find(child, path, j, method, values)?.let { return it } }
        node.param?.let { child ->
            values += seg
            find(child, path, j, method, values)?.let { return it }
            values.removeAt(values.lastIndex)
        }
        return null
    }

    private fun collectAllowed(node: Node, path: String, from: Int, out: MutableSet<HttpMethod>) {
        var i = from
        while (i < path.length && path[i] == '/') i++
        if (i >= path.length) { out += node.handlers.keys; return }
        var j = i
        while (j < path.length && path[j] != '/') j++
        val seg = path.substring(i, j)
        node.statics[seg]?.let { collectAllowed(it, path, j, out) }
        node.param?.let { collectAllowed(it, path, j, out) }
    }
}

internal fun splitPath(path: String): List<String> = path.split('/').filter { it.isNotEmpty() }

fun joinPaths(base: String, path: String): String = "/" + (splitPath(base) + splitPath(path)).joinToString("/")

// ---- Application: request -> response ----

/** Guards and other classes shipped with the framework: usable without registering them in a module. */
/** Framework classes usable without registering them in a module. [AuthenticatedGuard] finds every `Authenticator` provider in [container]. */
fun builtinFor(type: KClass<*>, container: io.kest.core.Container): Any? = when (type) {
    RolesGuard::class -> RolesGuard()
    LoggingInterceptor::class -> LoggingInterceptor()
    AuthenticatedGuard::class -> AuthenticatedGuard { container.providers().map { it.second }.filterIsInstance<Authenticator>() }
    else -> null
}

private object MissingCodec : Codec {
    private fun fail(): Nothing = throw KestException(
        "No JSON codec registered. Import KotlinxJsonModule or JacksonJsonModule in your root module."
    )
    override fun decode(bytes: ByteArray, type: KType): Any? = fail()
    override fun encode(value: Any, type: KType?): ByteArray = fail()
}

class HttpApplication(
    private val container: Container,
    codec: Codec? = null,
    private val globalPipes: List<Pipe> = emptyList(),
    private val globalGuards: List<Guard> = emptyList(),
    mounted: List<MountedRoute> = emptyList(),
    private val options: HttpOptions = HttpOptions(),
    private val webSockets: Map<String, WebSocketHandler> = emptyMap(),
) {
    /** The handler for a WebSocket upgrade on [path], if one is mounted. Engines call this. */
    fun webSocketHandler(path: String): WebSocketHandler? = webSockets["/" + path.trim('/')]
    val hasWebSockets: Boolean get() = webSockets.isNotEmpty()

    private val codec: Codec = codec ?: container.getOrNull(Codec::class) ?: MissingCodec
    private val router: Router
    private val versioning = options.versioning

    /** Human-readable route table, e.g. "GET /users/{id}". */
    val routes: List<String>

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> resolve(type: KClass<out T>, what: String): T =
        container.getOrNull(type) ?: (builtinFor(type, container) as T?)
            ?: throw KestException("$what ${type.qualifiedName} is not a provider. Annotate it @Injectable and list it in a module's providers.")

    /** The built-in handler of last resort; filters that extend [BaseExceptionFilter] are given the error reporters too, so `super.catch` reports like the default does. */
    private val fallback = BaseExceptionFilter().also { it.reporters = options.reporters }
    private fun wire(instance: Any) { if (instance is BaseExceptionFilter) instance.reporters = options.reporters }

    init {
        options.filters.forEach(::wire)
        // one item per declaring provider and class: two modules' controllers that name the same class each get their own module's item
        val cache = HashMap<Pair<ProviderDef?, KClass<*>>, Any>()
        fun <T : Any> get(type: KClass<out T>, what: String, provider: ProviderDef? = null): T { @Suppress("UNCHECKED_CAST") return cache.getOrPut(provider to type) { container.pipelineItem(type, what, provider).also(::wire) } as T }

        val all = container.controllerDefs().flatMap { def ->
            val modulePath = container.moduleClassOf(def)?.let { options.modulePaths[it] } ?: ""
            val perRequest = container.isRequestScoped(def)
            val instance: Any = if (perRequest) Unit else container.instance(def)   // this module's own instance, not the first one of its class
            def.attachments.filterIsInstance<HttpController>().flatMap { http ->
                http.routes.flatMap { r ->
                    val guards = (globalGuards + (http.guards + r.guards).map { get<Guard>(it, "Guard", def) }).distinct()
                    val interceptors = (options.interceptors + (http.interceptors + r.interceptors).map { get<Interceptor>(it, "Interceptor", def) }).distinct()
                    val filters = ((r.filters + http.filters).map { get<ExceptionFilter>(it, "Filter", def) } + options.filters).distinct()   // most specific first
                    val pipes = (globalPipes + (http.pipes + r.pipes).map { get<Pipe>(it, "Pipe", def) }).distinct()
                    val versions = r.versions.ifEmpty { http.versions }
                    val base = joinPaths(modulePath, joinPaths(http.basePath, r.path))
                    val templates = if (versioning?.type == VersioningType.URI && versions.isNotEmpty())
                        versions.map { v -> joinPaths("/${versioning.prefix}$v", base) to listOf(v) } else listOf(base to versions)
                    templates.map { (path, vs) ->
                        val prefixed = if (options.globalPrefix.isEmpty() || options.prefixExclude.any { ex -> path == ex || path.startsWith("$ex/") }) path else joinPaths("/${options.globalPrefix.trim('/')}", path)
                        // an @Sse stream stays open as long as it runs, so it never runs on the I/O thread, even under a @NonBlocking class
                        Route(r.method, prefixed, r, instance, def.type, guards, http.metadata, interceptors, filters, pipes, vs, perRequest, (r.nonBlocking || http.nonBlocking) && !r.sse, http.host.lowercase(), def)
                    }
                }
            }
        }
        val extra = mounted.map { m ->
            val def = RouteDef(m.method, m.path, name = "mounted") { _, ctx -> m.handler(ctx) }
            Route(m.method, joinPaths("", m.path), def, Unit, Unit::class, if (m.applyGlobalGuards) globalGuards else emptyList(), filters = options.filters)
        }
        router = Router(all + extra)
        routes = (all + extra).map { "${it.method} ${it.template}" } + webSockets.keys.map { "WS $it" }
    }

    /**
     * Whether the engine may run [request] directly on its I/O thread: the route is `@NonBlocking` and every middleware that applies says it does not block.
     * Cheap (one trie lookup), so engines call it before choosing a thread.
     */
    fun runsInline(request: HttpRequest): Boolean = inlineRoute(request) != null

    /**
     * The `@NonBlocking` route this request would run inline, or null when it must go to a worker thread (not marked, blocking middleware,
     * or [InlineRoute.demote]d because it blocked). An engine that runs it inline should watch it and demote it when it takes too long.
     */
    fun inlineRoute(request: HttpRequest): InlineRoute? {
        for (b in options.middleware) if (!b.nonBlocking && b.applies(request)) return null
        val r = router.hint(request.method, request.path) ?: return null
        return if (r.nonBlocking && !r.demoted) InlineRoute(r) else null
    }

    /** Entry point for engines: runs middleware, routing, guards, interceptors, the handler and exception filters. */
    suspend fun handle(request: HttpRequest): HttpResponse = runMiddleware(request, 0)

    /** The request path without the global prefix (paths in `prefixExclude` have none to remove). NestJS middleware patterns are written without it. */
    private val prefixSegment = options.globalPrefix.trim('/').takeIf { it.isNotEmpty() }?.let { "/$it" }
    private fun barePath(path: String): String {
        val p = prefixSegment ?: return path
        if (options.prefixExclude.any { ex -> val e = "/" + ex.trim('/'); path == e || path.startsWith("$e/") }) return path
        return when {
            path == p -> "/"
            path.startsWith("$p/") -> path.substring(p.length)
            else -> path
        }
    }

    private suspend fun runMiddleware(request: HttpRequest, from: Int): HttpResponse {
        var i = from
        val list = options.middleware
        val bare by lazy { barePath(request.path) }
        while (i < list.size && !list[i].applies(request, if (list[i].bare) bare else request.path)) i++
        if (i >= list.size) return dispatch(request)
        val next = i + 1
        return try {
            list[i].middleware.handle(request) { r -> runMiddleware(r, next) }
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Throwable) {
            failure(e, null, options.filters)
        }
    }

    private suspend fun dispatch(request: HttpRequest): HttpResponse {
        // an error with no route (404, 405) still runs the application's filters, so the context has the request scope a matched route has:
        // a request-scoped filter is built for this request, and its scope is closed when the response is made
        val ctx = HttpContext(request, emptyMap(), codec, globalPipes) { container.newRequestScope() }
        try {
            return dispatchIn(request, ctx)
        } finally {
            ctx.disposeScope()
        }
    }

    private suspend fun dispatchIn(request: HttpRequest, ctx: HttpContext): HttpResponse {
        val synthetic = { ExecutionContext(ctx, Unit::class, "", emptyList(), emptyList()) }
        return when (val m = router.match(request.method, request.path)) {
            is Match.Found -> {
                val route = pick(m.route, request)
                    ?: return failure(NotFoundException("Cannot ${request.method} ${request.path} for this API version"), synthetic(), options.filters)
                invoke(route, HttpContext(request, m.params, codec, route.pipes) { container.newRequestScope() })
            }
            is Match.MethodNotAllowed -> failure(
                MethodNotAllowedException("Method ${request.method} not allowed on ${request.path}"), synthetic(), options.filters,
                mapOf("allow" to m.allowed.joinToString(", ")))
            Match.NotFound -> try { options.notFound?.invoke(request) } catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e } catch (e: Throwable) { return failure(e, synthetic(), options.filters) }
                ?: failure(NotFoundException("Cannot ${request.method} ${request.path}"), synthetic(), options.filters)
        }
    }

    /** Header / media-type versioning: choose among routes that share a path. */
    private fun pick(route: Route, request: HttpRequest): Route? {
        val hosted = if (route.host.isEmpty() && route.siblings.none { it.host.isNotEmpty() }) route else pickHost(route, request) ?: return null
        val v = versioning
        if (v == null || v.type == VersioningType.URI || hosted.siblings.isEmpty()) return hosted
        return pickVersion(hosted, request, v)
    }

    /** Among routes with the same path, the one whose host pattern matches the request (a route without a host is the fallback). Fills `@HostParam` values. */
    private fun pickHost(route: Route, request: HttpRequest): Route? {
        val host = (request.header("host") ?: "").substringBefore(':').lowercase()
        val candidates = listOf(route) + route.siblings
        for (c in candidates.filter { it.host.isNotEmpty() }.sortedBy { if (it.host.contains(":")) 1 else 0 }) c.matchHost(host)?.let { params -> request.attributes[HOST_PARAMS] = params; return c }
        return candidates.firstOrNull { it.host.isEmpty() }
    }

    private fun pickVersion(route: Route, request: HttpRequest, v: Versioning): Route? {
        val wanted = when (v.type) {
            VersioningType.HEADER -> request.header(v.header)
            else -> request.header("accept")?.split(';')?.drop(1)?.map { it.trim() }?.firstOrNull { it.startsWith("${v.key}=") }?.substringAfter('=')
        } ?: v.defaultVersion
        val candidates = listOf(route) + route.siblings
        return candidates.firstOrNull { wanted != null && wanted in it.versions } ?: candidates.firstOrNull { it.versions.isEmpty() }
    }

    private suspend fun invoke(route: Route, ctx: HttpContext): HttpResponse {
        val exec = ExecutionContext(ctx, route.controllerType, route.def.name, route.def.metadata, route.classMetadata)
        var handedOver = false
        try {
            val response = invokeInScope(route, ctx, exec)
            val stream = response.stream ?: return response
            // A streamed body is written after this returns, and it may still use the request's scoped services (an @Sse flow does, as it runs),
            // so the scope closes once the body is written, not here.
            handedOver = true
            return HttpResponse(response.status, response.headers, response.body, response.setCookies, ScopedStream(stream) { ctx.disposeScope() })
        } finally {
            if (!handedOver) ctx.disposeScope()
        }
    }

    private suspend fun invokeInScope(route: Route, ctx: HttpContext, exec: ExecutionContext): HttpResponse {
        return try {
            for (g in route.guards) if (!g.canActivate(exec)) throw ForbiddenException("Forbidden resource")
            val result = intercept(route, exec, 0) {
                @Suppress("UNCHECKED_CAST")
                val controller = if (route.requestScoped) {
                    val type = route.controllerType as kotlin.reflect.KClass<Any>
                    // built from the module that declares this controller; the application's instance only when that module does not see it
                    route.provider?.let { ctx.scope.resolverOf(it).getOrNull(type) } ?: ctx.scope.get(type)
                } else route.controller
                route.def.handler(controller, ctx)
            }
            toResponse(route, ctx, result)
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Headers a guard or handler already set (Retry-After, X-RateLimit-*) belong on the error response too.
            failure(e, exec, route.filters).let { r -> if (ctx.responseHeaders.isEmpty() && ctx.responseCookies.isEmpty()) r
                else HttpResponse(r.status, ctx.responseHeaders + r.headers, r.body, r.setCookies + ctx.responseCookies.map { it.toHeader() }, r.stream) }
        }
    }

    private suspend fun intercept(route: Route, exec: ExecutionContext, i: Int, terminal: suspend () -> Any?): Any? =
        if (i == route.interceptors.size) terminal()
        else route.interceptors[i].intercept(exec, CallHandler { intercept(route, exec, i + 1, terminal) })

    /** Exception filters first (handler's, controller's, global); then the default JSON error. */
    private suspend fun failure(e: Throwable, exec: ExecutionContext?, filters: List<ExceptionFilter>, extra: Map<String, String> = emptyMap()): HttpResponse {
        if (exec != null) {
            for (f in filters) {
                if (f.catches.isNotEmpty() && f.catches.none { it.isInstance(e) }) continue
                val r = try { f.catch(e, exec) } catch (inner: kotlin.coroutines.cancellation.CancellationException) { throw inner } catch (inner: Throwable) { io.kest.core.Logger("ExceptionsHandler").error("Exception filter ${f::class.simpleName} failed: $inner"); null }
                if (r != null) return r.withHeaders(extra)
            }
        }
        return fallback.respond(e, exec?.request, extra)
    }

    private fun toResponse(route: Route, ctx: HttpContext, handlerResult: Any?): HttpResponse {
        val def = route.def
        val defaultStatus = ctx.statusOverride ?: if (def.httpCode != 0) def.httpCode else if (route.method == HttpMethod.POST) 201 else 200
        val extraHeaders = LinkedHashMap<String, String>()
        def.responseHeaders.forEach { (k, v) -> extraHeaders[k.lowercase()] = v }
        extraHeaders.putAll(ctx.responseHeaders)
        val cookies = ctx.responseCookies.map { it.toHeader() }

        fun finish(r: HttpResponse): HttpResponse = HttpResponse(r.status, extraHeaders + r.headers, r.body, r.setCookies + cookies, r.stream)
        def.redirectUrl?.let { return finish(HttpResponse(def.redirectStatus, mapOf("location" to it))) }
        // @Response without passthrough: the handler owns the response (what it returns is ignored, as in Express).
        ctx.raw?.takeIf { !it.passthrough }?.let { raw -> return finish(raw.response() ?: HttpResponse(ctx.statusOverride ?: 200)) }
        // @Sse: a plain value is sent as one event. A Flow is streamed below; a response or stream is already complete.
        val wrapped = def.sse && handlerResult != null && handlerResult !== Unit && handlerResult !is HttpResponse &&
            handlerResult !is ResponseStream && handlerResult !is kotlinx.coroutines.flow.Flow<*> && handlerResult !is RedirectTo && handlerResult !is View
        val result: Any? = if (wrapped) kotlinx.coroutines.flow.flowOf(handlerResult) else handlerResult
        return finish(when (result) {
            null, Unit -> HttpResponse(if (def.httpCode != 0 || ctx.statusOverride != null) defaultStatus else 204)
            is RedirectTo -> HttpResponse(result.status, mapOf("location" to result.url))
            is View -> (ctx.scope.getOrNull(ViewRenderer::class) ?: throw io.kest.core.KestException("'${result.name}' is a view, but there is no view engine: import ViewsModule.forRoot { ... } from the views package")).render(result, ctx)
            is HttpResponse -> result
            is ResponseStream -> HttpResponse(defaultStatus, mapOf("content-type" to result.contentType) + result.headers, stream = result)
            is kotlinx.coroutines.flow.Flow<*> -> {
                if (def.sse) {
                    // a value wrapped above is one event of the whole return type; a flow's events are of its type argument
                    val element = if (wrapped) def.returnType else def.returnType?.arguments?.firstOrNull()?.type
                    val stream = SseFlowStream(result) { v -> sseEvent(v, element) }
                    HttpResponse(defaultStatus, mapOf("content-type" to stream.contentType) + stream.headers, stream = stream)
                } else {
                    val element = def.returnType?.arguments?.firstOrNull()?.type
                    val stream = NdjsonStream(result) { v -> if (v == null) "null".toByteArray() else codec.encode(v, element) }
                    HttpResponse(defaultStatus, mapOf("content-type" to stream.contentType), stream = stream)
                }
            }
            is String -> HttpResponse(defaultStatus, mapOf("content-type" to "text/plain; charset=utf-8"), result.toByteArray())
            is ByteArray -> HttpResponse(defaultStatus, mapOf("content-type" to "application/octet-stream"), result)
            else -> HttpResponse(defaultStatus, mapOf("content-type" to codec.contentType), codec.encode(result, def.returnType))
        })
    }

    /** One element of an `@Sse` flow as an event: a [ServerSentEvent] as it is, a string as the data, anything else as its JSON. */
    private fun sseEvent(v: Any?, element: KType?): ServerSentEvent = when (v) {
        is ServerSentEvent -> v
        is String -> ServerSentEvent(v)
        null -> ServerSentEvent("null")
        else -> ServerSentEvent(String(codec.encode(v, element), Charsets.UTF_8))
    }

    /** Hand-written JSON so error responses never depend on the codec working. Shape matches NestJS. */
    private fun error(status: Int, message: String, extra: Map<String, String> = emptyMap(), error: String = reasonPhrase(status), details: List<String> = emptyList()): HttpResponse =
        jsonError(status, message, extra, error, details)
}

/** A streamed body that runs [onWritten] once it has been written, or has failed: the request's scope closes then. */
private class ScopedStream(private val inner: ResponseStream, private val onWritten: () -> Unit) : ResponseStream {
    override val contentType: String get() = inner.contentType
    override val headers: Map<String, String> get() = inner.headers
    override fun writeTo(sink: StreamSink) {
        try { inner.writeTo(sink) } finally { onWritten() }
    }
}

/** A `@NonBlocking` route running on an I/O thread. */
class InlineRoute internal constructor(private val route: Route) {
    /** `GET /users/{id}` style name for logs. */
    val name: String get() = "${route.method} ${route.template} (${route.controllerType.simpleName}.${route.def.name})"
    /** Stop running this route inline. Safe to call from any thread, more than once. */
    fun demote(): Boolean { val first = !route.demoted; route.demoted = true; return first }
}

internal const val HOST_PARAMS = "kest.hostParams"
