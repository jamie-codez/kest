from gen_pages_lib import *

page("concepts/middleware", "Middleware", "Functions that wrap the whole request, before routing.", '''
Middleware sees every request before it is matched to a route, so it also sees 404s and CORS preflights. Call `next(request)` to continue, or return a response to stop.

```kotlin
class RequestId : Middleware {
    override suspend fun handle(request: HttpRequest, next: suspend (HttpRequest) -> HttpResponse): HttpResponse {
        val id = request.header("x-request-id") ?: UUID.randomUUID().toString()
        return next(request).withHeader("x-request-id", id)            // add a header to every response
    }
}

app.http(NettyHttpAdapter(8080)) {
    useMiddleware(RequestId())                                          // every route
    useMiddleware(AuditLog::class, forRoutes = listOf("/api/**"), exclude = listOf("/api/health"))   // some routes; resolved from the container
}
```

- `forRoutes` and `exclude` take paths with `*` (one segment) and `**` (any depth); `methods` limits by HTTP method.
- A middleware that never blocks can be declared `nonBlocking = true` so that [`@NonBlocking` routes](/docs/http/http-adapters) stay on the I/O thread.
- Built-in middleware is installed with helpers: `enableCors`, `useCompression`, `useSecurityHeaders`, `useSession`, `useCsrf`, `serveStatic`.

**Middleware or a guard?** Middleware runs first, knows nothing about the route that will handle the request, and is the place for cross-cutting transport concerns (request ids, compression, CORS). A [guard](/docs/concepts/guards) knows the route and decides whether the caller may use it.
''' + more(("The request pipeline", "faq/request-lifecycle"), ("Guards", "concepts/guards"), ("Interceptors", "concepts/interceptors")))

page("concepts/guards", "Guards", "Decide whether a request may reach a handler.", '''
A guard answers one question: *may this caller use this handler?* It runs after middleware and before pipes and the handler. Return `true` to continue; throw `UnauthorizedException` (401) or `ForbiddenException` (403), or return `false` (403).

```kotlin
@Injectable
class ApiKeyGuard(private val keys: KeyService) : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        if (ctx.annotation<Public>() != null) return true                       // read decorators on the handler or controller
        val key = ctx.request.header("x-api-key") ?: throw UnauthorizedException("Missing API key")
        ctx.principal = keys.principalFor(key) ?: throw UnauthorizedException("Unknown API key")
        return true
    }
}

@Controller("/reports") @UseGuards(ApiKeyGuard::class)          // a whole controller
class ReportsController { @Get fun all() = ...  @Get("/{id}") @UseGuards(AdminGuard::class) fun one(...) = ... }   // or one handler

app.http(adapter) { useGuards(ApiKeyGuard::class) }              // every route
```

`ctx.principal` carries the caller to later guards, handlers and filters. `ctx.handlerMetadata` and `ctx.classMetadata` give the annotations of the handler and its controller, so one guard can serve many routes (`@Roles`, `@Public`).

## Ready-made guards

- `@Authenticated` needs a signed-in caller, with no global guard ([Authentication](/docs/security/authentication)).
- `@Role` / `@Roles` need a role ([Authorization](/docs/security/authorization)).
- `ThrottlerGuard` rate-limits ([Rate limiting](/docs/security/rate-limiting)).
- `WebhookGuard` verifies a signed webhook.

Guards run on [WebSocket](/docs/websockets/guards), [microservice](/docs/microservices/guards) and gRPC handlers too.
''' + more(("Custom decorators", "core/decorators"), ("Execution context", "fundamentals/execution-context")))

page("concepts/interceptors", "Interceptors", "Run code before and after a handler, and change what it returns.", '''
An interceptor wraps the handler call. Run code before, call `next.handle()` (or skip it, to answer from a cache), then use or change the result. It is the NestJS interceptor in plain code: no `Observable`, no operators.

```kotlin
@Injectable
class TimingInterceptor : Interceptor {
    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? {
        val started = System.nanoTime()
        try { return next.handle() }                                                   // call the handler
        finally { log.info("${ctx.request.method} ${ctx.request.path} took ${(System.nanoTime() - started) / 1_000_000} ms") }
    }
}

@Controller("/orders") @UseInterceptors(TimingInterceptor::class)
class OrdersController { ... }
```

Typical uses: logging, timing, caching, wrapping every result in an envelope, mapping exceptions, timeouts, retries.

| Built in | What it does |
|---|---|
| `LoggingInterceptor` | logs method, path, status and time |
| `TimeoutInterceptor(millis)` | answers `408` if the handler takes longer (one shared timer for all requests) |
| `CacheInterceptor` | answers `GET`s from the cache ([Caching](/docs/platform/cache)) |
| `ClassSerializerInterceptor` | applies `@Exclude`, `@Expose`, `@Transform` ([Serialization](/docs/application/serialization)) |

Attach with `@UseInterceptors(...)` on a controller or handler, or `useInterceptors(...)` for every route. A declared order is the order they wrap in: the first one listed is outermost.
''' + more(("The request pipeline", "faq/request-lifecycle"), ("Custom decorators", "core/decorators")))

page("concepts/pipes", "Pipes", "Transform or validate each argument before the handler sees it.", ext("http/validation", "Pipes") + '''

## Using them

```kotlin
app.http(adapter) { usePipes(ValidationPipe::class, TrimPipe::class) }          // every parameter of every route
@Post fun create(@Body @UsePipes(SlugPipe::class) dto: CreateDto) = ...        // one handler or controller
```

`ValidationPipe` is what checks the constraint annotations on request classes ([Validation](/docs/http/validation)); a pipe that throws `BadRequestException` produces a `400`.
''' + more(("Validation", "http/validation"), ("The request pipeline", "faq/request-lifecycle")))

page("concepts/exception-filters", "Exception filters", "Turn exceptions into responses, per route, per controller, or for the whole application.", ext("http/pipeline", "Exception filters") + "\n\n" + "## Controller advice\n\n" + ext("http/pipeline", "Controller advice: one place for error handling") + more(("The request pipeline", "faq/request-lifecycle"), ("Error monitoring", "observability/error-monitoring")))

page("fundamentals/custom-providers", "Custom providers", "Values, factories, aliases and tokens: everything that is not a plain class.", ext("core/providers", "Custom providers") + "\n\n## Tokens\n\n" + ext("core/providers", "Tokens: injecting things that are not classes") + more(("Providers and injection", "core/providers"), ("Asynchronous providers", "fundamentals/async-providers")))
page("fundamentals/async-providers", "Asynchronous providers", "Providers that need to connect or load something before the application starts.", ext("core/providers", "Async providers") + more(("Custom providers", "fundamentals/custom-providers"), ("Lifecycle events", "core/lifecycle")))
page("fundamentals/injection-scopes", "Injection scopes", "One instance for the application, one per request, or a new one each time.", ext("core/providers", "Scopes") + more(("Providers and injection", "core/providers"), ("Circular dependency", "fundamentals/circular-dependency")))
page("fundamentals/module-reference", "Module reference", "Create and resolve providers by hand when you need to.", ext("core/providers", "Creating and resolving by hand") + more(("Lazy-loading modules", "fundamentals/lazy-loading-modules"), ("Discovery service", "fundamentals/discovery-service")))
page("fundamentals/lazy-loading-modules", "Lazy-loading modules", "Load a module after start-up, when it is first needed.", ext("platform/reliability", "Lazy-loaded modules") + more(("Dynamic modules", "fundamentals/dynamic-modules"), ("Module reference", "fundamentals/module-reference")))

page('fundamentals/circular-dependency', 'Circular dependency', 'Two classes that need each other.', r'''**Constructor injection builds a class by first building what it needs.** If `A` needs `B` and `B` needs `A`, neither can be built first. This is a **circular dependency**.

```mermaid
flowchart LR
  A[OrderService] -- needs --> B[InvoiceService]
  B -- needs --> A
```

Kest finds it for you: the **processor reports it at build time**, naming the path:

```
Circular constructor dependency: OrderService -> InvoiceService -> OrderService. Break it with `by inject()` on one side.
```

(If it is hidden behind a dynamic provider it is reported at start-up, with the same path.)

## First: is the design wrong?

Most cycles are a sign that **a third class is hiding**. If orders and invoices both need to "calculate the total", move that logic into its own provider that both depend on:

```mermaid
flowchart LR
  A[OrderService] --> C[PricingService]
  B[InvoiceService] --> C
```

No cycle, and each class does one thing. Try this first.

## When the cycle is real: three ways to break it

Sometimes two classes really do call each other. Break the cycle on **one** side with something **lazy**, resolved the first time it is used instead of when the class is built. Kest has the same tools NestJS has, and the build still checks that the other class exists and is visible, so you keep the build-time safety.

### 1. `ForwardRef<T>` (NestJS `@Inject(forwardRef(() => B))`)

Declare the constructor parameter as `ForwardRef<InvoiceService>`:

```kotlin
@Injectable
class OrderService(private val invoices: ForwardRef<InvoiceService>) {
    fun total(id: String) = invoices.get().forOrder(id)           // resolved on the first call
}

@Injectable
class InvoiceService(private val orders: OrderService)            // a normal dependency: OrderService -> InvoiceService -> OrderService
```

The processor allows this cycle because one edge is a `ForwardRef`, and the container hands `OrderService` a handle that looks up `InvoiceService` when `get()` is first called (once; later calls reuse it). You can also use the handle as a property delegate:

```kotlin
@Injectable
class OrderService(private val invoicesRef: ForwardRef<InvoiceService>) {
    private val invoices by invoicesRef                           // reads like an ordinary property
    fun total(id: String) = invoices.forOrder(id)
}
```

### 2. `by inject()` (a property instead of a parameter)

```kotlin
@Injectable
class InvoiceService {
    private val orders: OrderService by inject()          // resolved when first read, not when constructed
    fun forOrder(id: String) = ... orders.find(id) ...
}
```

Same effect, written as a property of the class that does **not** take the other in its constructor. Use whichever reads better; `ForwardRef` keeps the dependency visible in the constructor.

A plain constructor parameter cannot close a cycle. One object has to exist before the other, and a constructor parameter is final, so the container cannot fill it in later. That is why one side must be a `ForwardRef<T>` or a `by inject()` property.

### 3. The container (NestJS `ModuleRef`)

Inject `Container` and ask for the provider when you need it: `container.get(OrderService::class)` ([Module reference](/docs/fundamentals/module-reference)). It is the most flexible and the least checked: nothing verifies at build time that the provider exists.

**One rule for all three:** do not use the other side while constructing (in `init` or a property initialiser): it may not exist yet. Use it inside a method.

## Cycles between modules (NestJS `forwardRef` in `imports`)

Two modules that import each other are refused at build time (`Circular module import: A -> B -> A`). The best fix is to extract what they share into a third module that both import. When the modules genuinely belong together, mark **one** side with `forwardImports`:

```kotlin
@Module(imports = [BillingModule::class], providers = [OrderService::class], exports = [OrderService::class])
class OrdersModule

@Module(providers = [InvoiceService::class], exports = [InvoiceService::class],
        forwardImports = [OrdersModule::class])             // BillingModule uses OrdersModule's exports, although OrdersModule imports BillingModule
class BillingModule
```

A forward import behaves like a normal import (the other module's exports are visible, and the module is loaded), but it is not counted when the build looks for circular imports, and the generated code reads it lazily so the two descriptors can refer to each other. Only the **module** cycle is allowed: the providers inside must not form a constructor cycle (use `ForwardRef<T>` above for that).


## Read more

- [Providers and injection](/docs/core/providers)
- [Modules](/docs/core/modules)''')

page("fundamentals/execution-context", "Execution context", "What a guard, interceptor or filter can see about the call it is part of.", '''
Guards, interceptors and exception filters receive an `ExecutionContext`:

| Member | Meaning |
|---|---|
| `request` | the `HttpRequest` (method, path, query, headers, body); for messages and gRPC, headers carry the message headers or metadata |
| `principal` | the authenticated caller, set by an authentication guard (read and write) |
| `controller`, `handler` | the controller class and the name of the method being called |
| `annotation<A>()` | an annotation of type `A` on the handler, else on the controller (NestJS `getAllAndOverride`) |
| `handlerMetadata`, `classMetadata` | all annotations of the handler and of the controller |
| `http` | the `HttpContext`: request-scoped providers, path parameters, response headers and cookies |

```kotlin
class AuditGuard : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        val reason = ctx.annotation<RequiresReason>()?.text            // @RequiresReason("...") on the handler or its controller
        ...
        return true
    }
}
```

Annotations are generated by the processor at build time, so reading them costs nothing per request. Your own annotations become readable this way when marked `@Metadata` ([Custom decorators](/docs/core/decorators)).

The same context shape is used for HTTP, microservice, WebSocket and gRPC handlers, so a guard written once works on all of them.
''' + more(("Guards", "concepts/guards"), ("Custom decorators", "core/decorators")))

page("fundamentals/discovery-service", "Discovery service", "Find the providers and methods that carry an annotation.", '''
NestJS's `DiscoveryService` lets a library find every method marked with its decorator. In Kest it is `Container.methodsWith<A>()` and `classesWith<A>()`, backed by metadata the processor generated, so no classpath scanning or reflection is involved.

```kotlin
// 1. a discoverable annotation of your own
@Discoverable @Target(AnnotationTarget.FUNCTION)
annotation class OnOrderEvent(val type: String)

// 2. use it anywhere on a provider
@Injectable class Emails { @OnOrderEvent("paid") fun receipt(order: Order) { ... } }

// 3. read it back, with the instance to call
for (b in container.methodsWith<OnOrderEvent>()) {
    println("${b.owner.simpleName}.${b.method.name} handles ${b.annotation.type}")
    bus.subscribe(b.annotation.type) { order -> b.invoke(order) }
}
```

`methodsWith` returns the provider instance, the method (name, parameter names and types, all its annotations) and the matching annotation; `classesWith` does the same for class-level annotations. This is how `@Cron`, `@OnEvent`, `@MessagePattern`, `@Processor`, `@Query` and `@McpTool` are wired.
''' + more(("Custom decorators", "core/decorators"), ("Module reference", "fundamentals/module-reference")))

page("fundamentals/platform-agnosticism", "Platform agnosticism", "The same application on Netty or the JDK server.", '''
Your controllers, guards and pipes never touch an HTTP library. An engine implements the small `HttpAdapter` interface: it turns its native request into an `HttpRequest`, calls the application, and writes the `HttpResponse`.

| Package | Engine |
|---|---|
| `http-server-netty` | Netty: epoll, kqueue or NIO, TLS, HTTP/2, graceful shutdown, `@NonBlocking` fast path |
| `http-server-jdk` | the JDK's built-in server, one virtual thread per request, no dependencies |

```kotlin
app.http(NettyHttpAdapter(8080)) { ... }       // production
app.http(JdkHttpAdapter(0)) { ... }            // port 0 picks a free port: useful in tests
```

Both pass the same test suite. Writing your own engine means implementing `HttpAdapter.start(app)`; see the two engines for the shape. Beyond HTTP the same handlers run behind [microservice transports](/docs/messaging/microservices), [WebSocket gateways](/docs/websockets/gateways), gRPC and GraphQL.
''' + more(("HTTP adapters", "http/http-adapters"), ("Engines and performance", "http/http-adapters")))

# ---- Application
page("application/serialization", "Serialization", "Shape the JSON a response is made of.", ext("http/controllers", "Shaping the JSON: @Exclude, @Expose, @Transform") + more(("Controllers", "http/controllers"), ("Interceptors", "concepts/interceptors")))
page("application/events", "Events", "Publish events inside the application and react with @OnEvent.", ext("messaging/events-schedule", "Events") + more(("Task scheduling", "application/task-scheduling"), ("CQRS", "messaging/cqrs")))
page("application/task-scheduling", "Task scheduling", "Run methods on a timer or a cron schedule.", ext("messaging/events-schedule", "Scheduling") + more(("Distributed locks", "reliability/distributed-locks"), ("Queues", "messaging/queues")))
print("p1 done")
