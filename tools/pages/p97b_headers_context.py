from gen_pages_lib import *

page("http/response-headers", "Response headers", "Add headers to a response from an annotation, the handler, a guard, a middleware or the response object, and know which one wins.", r'''
A **response header** tells the browser or client something about what you sent: what it is (`content-type`), whether it may be cached (`cache-control`), how to treat it safely (`x-frame-options`), or where to go next (`location`). Kest lets you set them in five places. Pick the one closest to where the decision is made.

```kotlin
@Controller("/reports")
class ReportController {

    // 1. A fixed header on every success of this handler
    @Get("/today")
    @SetHeader("Cache-Control", "no-store")
    fun today(): Report = reports.today()

    // 2. From the handler, with the context, when the value depends on the request
    @Get("/export")
    fun export(ctx: HttpContext): String {
        ctx.setHeader("content-disposition", "attachment; filename=\"report.csv\"")
        return csv()
    }

    // 3. Through the raw response, when you write the body yourself
    @Get("/count")
    fun count(@Response res: RawResponse) {
        res.header("x-total", "42").type("text/plain").send("42")
    }

    // 4. Keep Kest's serialised body, but still set headers and cookies
    @Get("/paged")
    fun paged(@Response(passthrough = true) res: RawResponse): List<Report> {
        res.header("x-total-count", total.toString())
        return page()
    }

    // 5. Return the whole response object
    @Post("/jobs")
    fun start(): HttpResponse =
        HttpResponse(202, mapOf("location" to "/jobs/7")).withHeader("x-job-id", "7")
}
```

## The five places

| Where | Use it when | Applies to |
|---|---|---|
| `@SetHeader("name", "value")` | the value is fixed for this route. Repeat the annotation for several headers | successful responses of that handler |
| `ctx.setHeader(name, value)` | the value depends on the request. Works in a guard, an interceptor or the handler | successful and error responses |
| `@Response res: RawResponse` with `res.header(...)` | you write the body yourself (`send`, `json`, `stream`, `redirect`) | that response |
| `@Response(passthrough = true)` | you want headers or cookies but Kest still serialises what you return | that response |
| `HttpResponse(...).withHeader(...)` | you return the whole response | that response |

A middleware sets headers on every response, including 404s and error responses, because it wraps the whole request. See [Middleware](/docs/concepts/middleware).

## Which value wins

When a response has the same header from more than one place, the strongest one is kept:

1. **The response object you return**, and the `content-type` Kest chooses for the returned value. This is the strongest.
2. **`ctx.setHeader` and `RawResponse.header`**, from a guard, an interceptor or the handler. The last call for a name wins.
3. **`@SetHeader`**, the weakest.

Two consequences that surprise people:

- **The return value sets its own `content-type`.** A `String` is sent as `text/plain; charset=utf-8`, and an object as JSON. So `ctx.setHeader("content-type", "text/csv")` followed by `return csv()` sends `text/plain`. To choose the type, return an `HttpResponse`, or call `res.type("text/csv")` on a `RawResponse`.
- **A middleware that calls `withHeader` after `next(request)` replaces** any header with the same name, whatever the handler set.

## Errors keep the headers you set at runtime

An exception turns into an error response. Headers set with `ctx.setHeader` or `RawResponse.header` before the exception stay on that error response. That is how a rate limiter keeps `Retry-After` and `X-RateLimit-*` on the `429`. `@SetHeader` is only added to successful responses, so a header that must appear on errors too needs `ctx.setHeader` in a guard or a middleware.

## Status codes and redirects

- `@HttpCode(202)` sets the success status for a handler. Without it, `POST` answers `201` and a handler that returns nothing answers `204`.
- `ctx.status(code)` and `res.status(code)` set the status at runtime and win over `@HttpCode`.
- `@Redirect("/docs", 301)` redirects without running the body. A handler can instead return `RedirectTo("/login", 303)` to choose the target at runtime.
- Cookies are headers too: `ctx.setCookie(ResponseCookie(...))` or `res.cookie(...)`. See [Cookies](/docs/http/cookies).

```kotlin
@Get("/old")
@Redirect("/docs", 301)
fun old() = Unit

@Get("/login-then")
fun then(@QueryParam next: String): RedirectTo = RedirectTo(next, 303)

@Post("/accept")
@HttpCode(202)
fun accept(ctx: HttpContext) {
    ctx.status(200)   // a runtime value overrides @HttpCode
}
```

## Names are lowercase

`ctx.setHeader`, `RawResponse.header` and `@SetHeader` store names in lowercase, so `Cache-Control` and `cache-control` are one header. A header you put into an `HttpResponse` yourself keeps the spelling you wrote. Use lowercase names there too; otherwise `Cache-Control` from `withHeader` and `cache-control` from `@SetHeader` can both be sent.

## Security headers in one call

`useSecurityHeaders` adds the common protective headers to every response. [Security headers](/docs/security/security-headers) explains what each one prevents:

| Header | Default |
|---|---|
| `x-content-type-options` | `nosniff` |
| `x-dns-prefetch-control` | `off` |
| `x-download-options` | `noopen` |
| `x-permitted-cross-domain-policies` | `none` |
| `cross-origin-opener-policy` | `same-origin` |
| `cross-origin-resource-policy` | `same-origin` |
| `strict-transport-security` | `max-age=15552000; includeSubDomains` (on by default) |
| `x-frame-options` | `SAMEORIGIN` |
| `referrer-policy` | `no-referrer` |
| `content-security-policy` | not set; you provide it |

```kotlin
app.http(NettyHttpAdapter(8080)) {
    useSecurityHeaders {
        contentSecurityPolicy = "default-src 'self'"
        frameOptions = "DENY"
        hsts = false          // while you test over plain http
    }
}
```

A header your handler sets wins over these defaults. To change a default for every route, use the option instead of setting the header in each handler.

## CORS headers

`enableCors` adds the `access-control-*` headers for browsers that call your API from another origin. See [CORS](/docs/security/cors).

## Good practice

- Put a header in `@SetHeader` when it never changes for that route. It is the easiest to read.
- Use `ctx.setHeader` in a guard for headers that belong to the request's outcome, such as rate-limit or authentication hints.
- Return an `HttpResponse` only when you need the whole response, and then build every header in that one place.
- Use lowercase names everywhere.
''' + more(("Request headers", "http/request-headers"), ("Cookies", "http/cookies"), ("Controllers", "http/controllers"), ("CORS", "security/cors"), ("Middleware", "concepts/middleware"), ("Security headers", "security/security-headers")))

page("http/request-headers", "Request headers", "Read the headers a client sends, require or default them, and pass values on to the handler.", r'''
Clients send headers with every request: `Authorization`, `Accept-Language`, `User-Agent`, and your own such as `X-Tenant-Id`. Kest gives you three ways to read them.

```kotlin
@Controller("/orders")
class OrderController {
    @Get
    fun list(
        @Header("x-tenant-id") tenant: String,                 // required: 400 when missing
        @Header("accept-language") language: String?,          // optional: null when missing
        @Header("x-page-size", defaultValue = "20") size: Int, // a default, converted to Int
        ctx: HttpContext,                                      // the whole request, when you need more
    ): List<Order> {
        val agent = ctx.request.header("user-agent")           // the first value, any case
        return orders.forTenant(tenant, size, language, agent)
    }
}
```

## Required, optional and defaulted

- A **non-null** parameter is required. When the header is missing the response is `400` with `Missing header 'x-tenant-id'`.
- A **nullable** parameter is optional. It is `null` when the header is missing.
- A **`defaultValue`** is used when the header is missing. The value is converted to the parameter's type, as query values are.

Pipes see header values too. A pipe that checks or transforms a header runs before the handler (see [Pipes](/docs/concepts/pipes)).

## Name the header

Header names are matched case-insensitively, so `X-Tenant-Id` in the request matches `@Header("x-tenant-id")`. Always pass the name. Without one, Kest uses the parameter's name, and a parameter called `tenantId` looks for the header `tenantId`, which is not `x-tenant-id`.

## Every header

`ctx.request.headers` is a map from each header name (lowercase) to its list of values. `ctx.request.header(name)` returns the first value. There is no parameter that receives every header at once, so take the `HttpContext` and read the map.

```kotlin
@Get("/debug")
fun debug(ctx: HttpContext): Map<String, List<String>> = ctx.request.headers
```

## The client's address

`@Ip ip: String?` or `ctx.ip` gives the caller's address. It is the first `X-Forwarded-For` entry when one is present, otherwise the socket address. `ctx.request.remoteAddress` is always the socket address.

**Only trust `X-Forwarded-For` behind a proxy you control that overwrites it.** A client can send that header itself, so an address taken from it may be fake unless your proxy replaces the value.

## Cookies

Cookies arrive in the `cookie` header. Read one with `@Cookie("theme")`. See [Cookies](/docs/http/cookies).

## Changing the request before the handler

A request's headers cannot be changed in place. There are two ways to get a value to the handler.

**Pass a value, not a header.** A middleware can store a value in `request.attributes`. Later steps read it through `ctx.request.attributes`.

```kotlin
class TenantMiddleware : Middleware {
    override suspend fun handle(request: HttpRequest, next: suspend (HttpRequest) -> HttpResponse): HttpResponse {
        request.attributes["tenant"] = request.header("x-tenant-id")
        return next(request)
    }
}

@Get("/orders")
fun list(ctx: HttpContext): List<Order> {
    val tenant = ctx.request.attributes["tenant"] as? String ?: throw BadRequestException("No tenant")
    return orders.forTenant(tenant)
}
```

**Add a header the controller should see.** A middleware can build a new `HttpRequest` with the extra header and pass that on. Controllers then read it like any other header.

```kotlin
useMiddleware(Middleware { request, next ->
    next(HttpRequest(
        request.method, request.path, request.query,
        request.headers + ("x-resolved-tenant" to listOf("acme")),   // lowercase names, list values
        request.body, request.remoteAddress,
    ))
})
```

Two notes on this form:

- The new request starts with an empty `attributes` map, so values stored in `request.attributes` before `next` are lost. Do the rewrite first, or use the attributes pattern above.
- Header keys must be lowercase, because the plain adapters store them that way.

## Good practice

- Name every header you read, and use the lowercase spelling in your docs.
- Mark a header `String?` only when the endpoint works without it.
- Use `defaultValue` for settings with an obvious default, such as a page size, instead of checking for null in the handler.
- Never trust `ctx.ip` for security decisions unless a proxy you control sets `X-Forwarded-For`.
''' + more(("Response headers", "http/response-headers"), ("Request context", "concepts/request-context"), ("Cookies", "http/cookies"), ("Pipes", "concepts/pipes"), ("Controllers", "http/controllers")))

page("concepts/request-context", "Request context", "What a middleware, guard, interceptor or handler can read and write for one request, and where each value belongs.", r'''
Kest creates objects for each request, and every layer sees the one that fits its job. A **middleware** gets the `HttpRequest`. A **guard** or **interceptor** gets an `ExecutionContext`, which wraps the `HttpContext`. A **handler** gets the parameters you declare, or the `HttpContext` itself when you ask for it.

## What `HttpRequest` holds

`HttpRequest` is what came in: `method`, `path`, `query`, `headers`, `body` (bytes), `remoteAddress` (the socket peer), and `attributes`, a map that is shared by the whole request. The authentication session is stored there too.

## What `HttpContext` holds

`HttpContext` is what a handler works with, and it is where the response is shaped.

| Member | What it is |
|---|---|
| `request` | the `HttpRequest` above |
| `pathParams` | values from `{placeholders}` in the route |
| `principal` | the signed-in caller, set by an authentication guard. `null` when nobody is signed in |
| `session` | the session. Needs `useSession()` when the server starts |
| `multipart`, `formFields`, `file(name)`, `files(name)` | uploads and form fields |
| `ip` | the caller's address (see [Request headers](/docs/http/request-headers)) |
| `cookie(name)` | a cookie from the request |
| `setHeader(name, value)`, `setCookie(cookie)`, `status(code)` | shape the response (see [Response headers](/docs/http/response-headers)) |
| `scope` | request-scoped providers for this request |
| `attributes` | a map shared by the guards, interceptors, resolvers and handler of one call |

A handler that needs the context declares it as a parameter:

```kotlin
@Get("/me")
fun me(ctx: HttpContext): Principal? = ctx.principal
```

## What `ExecutionContext` adds

Guards and interceptors get an `ExecutionContext`, which exposes the same request plus:

| Member | What it is |
|---|---|
| `http` | the `HttpContext` |
| `request` | the `HttpRequest` |
| `principal` | read or set the caller |
| `controller` | the controller class |
| `handler` | the handler's name |
| `annotation<A>()` | the decorator on the handler, or the controller's if the handler has none |
| `annotations<A>()` | every decorator of that type, handler first |

## Where a value belongs

There are two maps, and they are not the same:

- **`request.attributes`** is shared from the middleware onward. Use it for facts about the request, such as a tenant id or the session. Guards read it as `ctx.request.attributes`.
- **`ctx.attributes`** lives for one handler call. Use it to pass what a guard or interceptor loaded, such as the current user, to the handler or to a parameter resolver.

A middleware cannot see `ctx.attributes`, because the context does not exist yet when it runs. A guard cannot see a value that a middleware stored in a rewritten request.

```kotlin
class TenantMiddleware : Middleware {
    override suspend fun handle(request: HttpRequest, next: suspend (HttpRequest) -> HttpResponse): HttpResponse {
        request.attributes["tenant"] = request.header("x-tenant-id")   // the request
        return next(request)
    }
}

class CurrentUserGuard(private val users: UserRepository) : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        val id = ctx.principal?.id ?: return false
        val tenant = ctx.request.attributes["tenant"] as? String ?: return false
        ctx.http.attributes["currentUser"] = users.findInTenant(id, tenant) ?: return false   // the call
        return true
    }
}
```

## Good practice

- Keep facts about the request in `request.attributes`, and facts about this call in `ctx.attributes`.
- Read the principal through `ctx.principal`, not through an attribute. Authorization guards depend on it.
- Use a parameter decorator to turn context values into handler parameters. See [Custom decorators](/docs/core/decorators).
- Do not store secrets in either map. They are visible to every later step of the same request.
''' + more(("Guards", "concepts/guards"), ("Interceptors", "concepts/interceptors"), ("Middleware", "concepts/middleware"), ("Execution context", "fundamentals/execution-context"), ("Custom decorators", "core/decorators")))
