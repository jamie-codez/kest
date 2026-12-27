package io.kest.http

// Route annotations. BINARY retention: the processor reads them from source and from compiled libs.

@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Get(val value: String = "")

@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Post(val value: String = "")

@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Put(val value: String = "")

@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Patch(val value: String = "")

@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Delete(val value: String = "")

/**
 * NestJS `@Sse(path)`: a `GET` route that streams server-sent events. The handler returns a `Flow`, and each element
 * is sent as one event as the flow produces it: a [ServerSentEvent] as it is, a `String` as the event's data, and any
 * other value as its JSON. The response ends when the flow completes, and the flow is cancelled when the client goes.
 * A handler that returns one plain value sends it as a single event.
 * ```
 * @Sse("/ticks") fun ticks(): Flow<ServerSentEvent> = flow { var n = 0; while (true) { emit(ServerSentEvent("tick ${n++}")); delay(1_000) } }
 * ```
 */
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Sse(val value: String = "")

// Parameter binding. `name` defaults to the parameter's own name (Java users: pass it explicitly).

/**
 * Path variable: `@Get("/{id}") fun get(@PathParam id: UUID)`. Checked against the route path at compile time.
 * [pipes] run on this value only, before the global pipes, as NestJS's `@Param('id', ParseIntPipe)`. They receive the raw text and return the
 * value the handler takes, so the parameter's type must be the pipe's output (`@PathParam("id", ParseIntPipe::class) id: Int`).
 */
@Target(AnnotationTarget.VALUE_PARAMETER) @Retention(AnnotationRetention.RUNTIME)
annotation class PathParam(val value: String = "", vararg val pipes: kotlin.reflect.KClass<out Pipe> = [])

/**
 * Query string value. A nullable parameter is optional; a non-null one is required (400 if missing). [defaultValue] is used when the value is
 * missing (NestJS `DefaultValuePipe`), and [pipes] run on the raw text like those of [PathParam]: `@QueryParam("page", ParseIntPipe::class, defaultValue = "1") page: Int`.
 */
@Target(AnnotationTarget.VALUE_PARAMETER) @Retention(AnnotationRetention.RUNTIME)
annotation class QueryParam(val value: String = "", vararg val pipes: kotlin.reflect.KClass<out Pipe> = [], val defaultValue: String = NO_DEFAULT)

@Target(AnnotationTarget.VALUE_PARAMETER) @Retention(AnnotationRetention.RUNTIME)
annotation class Header(val value: String = "", val defaultValue: String = NO_DEFAULT)

/**
 * Request body, decoded by the registered [Codec]. `@Body("email") email: String` takes one property of a JSON body, like NestJS `@Body("email")`.
 * A dotted path takes a nested part (`@Body("user.address") address: Address`) and a number takes a list item (`@Body("items.0.sku")`).
 */
@Target(AnnotationTarget.VALUE_PARAMETER) @Retention(AnnotationRetention.RUNTIME)
annotation class Body(val value: String = "")

/** Marker for "no default value" (annotation arguments cannot be null). */
const val NO_DEFAULT = "\u0000"

/** A request cookie: `@Cookie("sid") sid: String?`. */
@Target(AnnotationTarget.VALUE_PARAMETER) @Retention(AnnotationRetention.RUNTIME)
annotation class Cookie(val value: String = "")

/** The caller's IP address: `@Ip ip: String`. */
@Target(AnnotationTarget.VALUE_PARAMETER) @Retention(AnnotationRetention.RUNTIME)
annotation class Ip

/**
 * One uploaded file from `multipart/form-data` (type [UploadedFile]); nullable = optional.
 * [maxSize] is the largest accepted file in bytes: **2 MB when not given**, `-1` for no limit. A bigger file throws [FileSizeExceededException]
 * (a [BadRequestException], so it is answered with 400 "File ... exceeds the maximum size" unless a filter or `@ControllerAdvice` handles it).
 * ```
 * @Post("/avatar") fun avatar(@FormFile("file", maxSize = 5 * 1024 * 1024) file: UploadedFile) = ...
 * ```
 */
@Target(AnnotationTarget.VALUE_PARAMETER) @Retention(AnnotationRetention.RUNTIME)
annotation class FormFile(val value: String = "", val maxSize: Long = DEFAULT_MAX_FILE_SIZE)

/** Several uploaded files under one field name (type `List<UploadedFile>`). [maxSize] applies to each file (default 2 MB, `-1` for no limit). */
@Target(AnnotationTarget.VALUE_PARAMETER) @Retention(AnnotationRetention.RUNTIME)
annotation class FormFiles(val value: String = "", val maxSize: Long = DEFAULT_MAX_FILE_SIZE)

const val DEFAULT_MAX_FILE_SIZE: Long = 2L * 1024 * 1024

/**
 * NestJS `@Req()`: the raw request. Optional, because a parameter typed [HttpRequest] or [HttpContext] is bound anyway;
 * the annotation just makes the intent explicit (and is required when the parameter has a supertype such as `Any`).
 */
@Target(AnnotationTarget.VALUE_PARAMETER) @Retention(AnnotationRetention.RUNTIME)
annotation class Request

/**
 * NestJS `@Res()`: the raw response, a [RawResponse]. The handler writes the response itself (`res.json(..)`, `res.send(..)`, `res.stream(..)`),
 * and whatever it returns is ignored, as in Express. `@Response(passthrough = true)` is NestJS's `@Res({ passthrough: true })`:
 * the handler may set status, headers and cookies on the object while Kest still serialises the return value.
 */
@Target(AnnotationTarget.VALUE_PARAMETER) @Retention(AnnotationRetention.RUNTIME)
annotation class Response(val passthrough: Boolean = false)

/**
 * Validation groups for one `@Body` parameter, like `new ValidationPipe({ groups: [...] })` in NestJS:
 * `fun create(@Validated(Create::class) @Body dto: UserDto)`. Constraints that name other groups are skipped.
 */
@Target(AnnotationTarget.VALUE_PARAMETER) @Retention(AnnotationRetention.RUNTIME)
annotation class Validated(vararg val groups: kotlin.reflect.KClass<*>)

/**
 * Marks your own annotation as a parameter decorator, like NestJS `createParamDecorator`. The [resolver] computes the value of the parameter from the request:
 * ```
 * @ParamDecorator(CurrentUserResolver::class)
 * @Target(AnnotationTarget.VALUE_PARAMETER)
 * annotation class CurrentUser(val required: Boolean = true)
 *
 * class CurrentUserResolver : ParamResolver<CurrentUser> {
 *     override fun resolve(annotation: CurrentUser, ctx: HttpContext) = ctx.principal ?: if (annotation.required) throw UnauthorizedException("sign in") else null
 * }
 *
 * @Get("/me") fun me(@CurrentUser user: Principal) = ...
 * ```
 * The resolver is taken from the container when it is a provider (so it may have dependencies), otherwise created with its no-argument constructor.
 */
@Target(AnnotationTarget.ANNOTATION_CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class ParamDecorator(val resolver: kotlin.reflect.KClass<out ParamResolver<*>>)

/** Computes the value of a parameter marked with a [ParamDecorator] annotation of type [A]. */
fun interface ParamResolver<A : Annotation> {
    fun resolve(annotation: A, ctx: HttpContext): Any?
}

/**
 * MVC: the handler returns the model and [value] names the template that shows it, like NestJS `@Render('index')`.
 * Needs a view engine: import `ViewsModule.forRoot { ... }` from the `views` package.
 * ```
 * @Get("/") @Render("home") fun home() = mapOf("title" to "Shop", "items" to items.all())
 * ```
 */
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Render(val value: String)

/** A template to render with a model. Return one from a handler to choose the view at run time (and its status). `@Render` wraps the return value in one. */
class View @JvmOverloads constructor(val name: String, val model: Any? = null, val status: Int = 200) {
    companion object {
        /** What generated code calls for `@Render`: a handler that already returned a [View] keeps it. */
        @JvmStatic fun of(name: String, result: Any?): View = if (result is View) result else View(name, result)
    }
}

/** Turns a [View] into a response. The `views` package provides one backed by a template engine. */
fun interface ViewRenderer {
    fun render(view: View, ctx: HttpContext): HttpResponse
}

/**
 * Binds `?page=2&size=20&sort=name,-createdAt` to a [io.kest.core.Pageable] parameter, for the repository's paged finders:
 * ```
 * @Get fun list(@Paged(maxSize = 50) page: Pageable): Page<Order> = orders.findAll(page)
 * ```
 * Pages count from 1. A missing value uses [defaultSize] and the first page; a page number or size that is not a number, below 1, or a size above [maxSize] is a `400`.
 * [sortable] limits which properties a client may sort by (empty: any stored property; the repository rejects the rest with a `400`); [defaultSort] applies when none is given.
 */
@ParamDecorator(PagedResolver::class)
@Target(AnnotationTarget.VALUE_PARAMETER) @Retention(AnnotationRetention.RUNTIME)
annotation class Paged(val defaultSize: Int = 20, val maxSize: Int = 100, val sortable: Array<String> = [], val defaultSort: String = "")

class PagedResolver : ParamResolver<Paged> {
    override fun resolve(annotation: Paged, ctx: HttpContext): Any? {
        fun int(name: String, default: Int): Int {
            val raw = ctx.request.query[name]?.firstOrNull()?.trim()?.ifEmpty { null } ?: return default
            return raw.toIntOrNull() ?: throw BadRequestException("'$name' must be a whole number, was '$raw'")
        }
        val page = int("page", 1); val size = int("size", annotation.defaultSize)
        if (page < 1) throw BadRequestException("'page' must be 1 or more (pages count from 1)")
        if (size < 1 || size > annotation.maxSize) throw BadRequestException("'size' must be between 1 and ${annotation.maxSize}")
        val sortText = ctx.request.query["sort"]?.joinToString(",")?.ifBlank { null } ?: annotation.defaultSort
        val sort = try { io.kest.core.Sort.parse(sortText) } catch (e: io.kest.core.InvalidPagingException) { throw BadRequestException(e.message ?: "Invalid sort") }
        if (annotation.sortable.isNotEmpty()) sort.orders.firstOrNull { it.property !in annotation.sortable }?.let { throw BadRequestException("Cannot sort by '${it.property}'. Allowed: ${annotation.sortable.joinToString()}") }
        return io.kest.core.PageRequest(page, size, sort)
    }
}


/**
 * A label of the host a controller was reached by: with `@Controller("/", host = ":tenant.example.com")`, `GET https://acme.example.com/` gives `tenant = "acme"`.
 * ```
 * @Controller("/", host = ":tenant.example.com") class TenantController { @Get fun home(@HostParam("tenant") tenant: String) = "Welcome, $tenant" }
 * ```
 */
@ParamDecorator(HostParamResolver::class)
@Target(AnnotationTarget.VALUE_PARAMETER) @Retention(AnnotationRetention.RUNTIME)
annotation class HostParam(val value: String)

class HostParamResolver : ParamResolver<HostParam> {
    override fun resolve(annotation: HostParam, ctx: HttpContext): Any? {
        @Suppress("UNCHECKED_CAST") val params = ctx.request.attributes[HOST_PARAMS] as? Map<String, String> ?: emptyMap()
        return params[annotation.value] ?: throw BadRequestException("This route has no host parameter '${annotation.value}'")
    }
}
