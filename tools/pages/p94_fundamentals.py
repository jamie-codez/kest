import os
from gen_pages_lib import *
for slug in ["core/lifecycle", "platform/testing"]:
    f = os.path.join(ROOT, slug + ".mdx")
    if os.path.exists(f) and MARK not in open(f).read(): os.remove(f)

page("fundamentals/custom-providers", "Custom providers", "Supply a value, build one with a function, or bind an interface to a class.", '''
Normally you write `@Injectable class UserService` and Kest creates it. Sometimes that is not enough: you need to hand over a **ready-made value** (a configuration object), **build** something with logic (a connection that needs a URL from the config), or let code ask for an **interface** while a specific class answers. These are *custom providers*.

| You want | NestJS | Kest |
|---|---|---|
| a ready value | `useValue` | `provide(value)` |
| build it with a function (and the container) | `useFactory` | `provide<T> { r -> ... }` |
| the same object under another type | `useExisting` | `alias<A, B>()` |
| a class answering an interface | `useClass` | `@Injectable(binds = [Iface::class])` |
| build it asynchronously | async `useFactory` | `provideAsync<T> { }` / `provideSuspend<T> { }` ([Asynchronous providers](/docs/fundamentals/async-providers)) |

You add them where the application is started, in the `Kest.run` block (or, inside your own module, with [`DynamicModule.create`](/docs/fundamentals/dynamic-modules)):

```kotlin
Kest.run<AppModule> {
    provide(AppSettings(region = "eu", debug = false))                                   // a value
    provide<Mailer> { r -> Mailer(r.get(ConfigService::class).getOrThrow<String>("smtp.host")) }   // a factory: r is the container
    alias<Notifier, EmailNotifier>()                                                      // anyone asking for Notifier gets the EmailNotifier
}
```

```kotlin
@Injectable class Welcome(private val mailer: Mailer, private val settings: AppSettings)   // injected like any provider
```

Mark a type you supply this way with `@Provided`, so the build knows it exists even though no module lists it:

```kotlin
@Provided data class AppSettings(val region: String, val debug: Boolean)
```

## A class behind an interface

The most common "custom" need needs no code at all. Depend on the interface, and say which class implements it:

```kotlin
interface PaymentGateway { fun charge(cents: Long): Receipt }

@Injectable(binds = [PaymentGateway::class])
class StripeGateway : PaymentGateway { ... }

@Injectable class Checkout(private val gateway: PaymentGateway)         // gets the StripeGateway
```

To swap it (tests, another provider) change one line. In a test: `overrideProvider(PaymentGateway::class, FakeGateway())` ([Testing](/docs/platform/testing)).

## Tokens: injecting plain values

Strings and numbers have no useful type to ask for, so give them a **token**, a name that is also a type-safe key:

```kotlin
val API_URL = Token<String>("api.url")

Kest.run<AppModule> { provide(API_URL) { "https://api.example.com" } }

@Injectable class Client(@Inject("api.url") private val url: String)
```

## Factories that read configuration

A factory receives the container (`r`) so it can ask for other providers. It runs **once**, at start-up, in dependency order:

```kotlin
provide<HttpClientPool> { r ->
    val cfg = r.get(ConfigService::class)
    HttpClientPool(maxConnections = cfg.get<Int>("http.pool") ?: 20, baseUrl = cfg.getOrThrow<String>("upstream.url"))
}
```

## When to use which

- **Interface + `binds`**: the default for anything with more than one implementation.
- **`provide(value)`**: a plain configuration object you already built.
- **`provide { r -> }`**: needs other providers or logic to be created.
- **A token**: a loose value (a URL, a flag).
- Inside a reusable module, put the same calls in `DynamicModule.create` so users just `import(MyModule.forRoot())`.
''' + more(("Providers and injection", "core/providers"), ("Asynchronous providers", "fundamentals/async-providers"), ("Dynamic modules", "fundamentals/dynamic-modules")))

page("fundamentals/async-providers", "Asynchronous providers", "Wait for a connection or a download before the application starts.", '''
Some things must be **ready before the first request**: a database pool, a remote configuration, a search client that connects over the network, a cache warm-up. If you build them in a normal constructor you either block, or hand out half-ready objects. An **asynchronous provider** is built with a future (or a `suspend` block); the container **waits for it while starting**, so every class that depends on it receives the finished value.

```kotlin
Kest.run<AppModule> {
    provideAsync<SearchClient> { r -> SearchClient.connectAsync(r.get(ConfigService::class).getOrThrow<String>("search.url")) }
    provideSuspend<FeatureFlags>(timeout = Duration.ofSeconds(5)) { r -> loadFlags(r.get(HttpClientService::class)) }
}

@Injectable class Search(private val client: SearchClient)       // sees a connected client: it never gets an unfinished one
```

```mermaid
sequenceDiagram
  participant K as Container (starting)
  participant P as SearchClient factory
  participant S as Search service
  K->>P: start building SearchClient (async)
  P-->>K: connected
  K->>S: now create Search with the finished client
  K-->>K: application is up
```

| Form | Use it when |
|---|---|
| `provideAsync<T> { r -> CompletableFuture<T> }` | a library gives you a future / `CompletionStage` |
| `provideSuspend<T> { r -> ... }` | you want to write straight-line `suspend` code |
| `provideAsync(TOKEN) { ... }` | the provider lives under a [token](/docs/fundamentals/custom-providers#tokens-injecting-plain-values) |
| Java: `o.provideAsync(SearchClient.class, r -> ...)` | Java |

## Failure and time limits

- A failed future stops start-up with the **original exception**, not a wrapper, so the stack trace points at the real cause (wrong password, host unreachable).
- A future that does not finish within `timeout` (**60 seconds** by default) stops start-up with a message that **names the provider**. Set a smaller limit for things that should be fast.
- Fail fast on purpose: an application that starts without its database is worse than one that refuses to start. The orchestrator (Kubernetes) restarts it, and the [readiness probe](/docs/platform/health) never reports it ready.

## Good practice

- Mark the type `@Provided` so the build knows it is supplied at start-up: `@Provided class SearchClient(...)`.
- Do **slow, essential** work here (connect, load). Do **optional** work later, in a [lifecycle hook](/docs/core/lifecycle) or a background job, so start-up stays quick.
- Provide a small timeout in tests and use a fake: `overrideProvider(SearchClient::class, FakeSearch())`.
''' + more(("Custom providers", "fundamentals/custom-providers"), ("Lifecycle events", "core/lifecycle")))

page("fundamentals/dynamic-modules", "Dynamic modules", "Modules configured when the application starts: forRoot, register, forRootAsync, and your own.", '''
A normal module is fixed: its providers are known when you write it. A **dynamic module** is **configured when the application starts**, with values only the application knows: a database URL, a secret key, a feature switch. By convention it has a `forRoot` function (configure it once for the whole application) or `register` (configure it, possibly several times).

```kotlin
Kest.run<AppModule> {
    import(
        ConfigModule.forRoot { envFiles = listOf(".env") },
        JwtModule.register { secret = System.getenv("JWT_SECRET"); expiresIn = Duration.ofHours(1) },
        ThrottlerModule.forRoot { limit = 100 },
        CacheModule.register { ttl = Duration.ofSeconds(30) },
    )
}
```

The block is a Kotlin lambda over an **options object**, so you get auto-completion and type checking for every setting, and nothing is read from magic strings.

## Configuring from other providers: `forRootAsync`

Often a setting comes from another provider (the configuration service). The `forRootAsync` form hands you the container (or a typed provider):

```kotlin
import(
    ConfigModule.forRoot(),
    SentryModule.forRootAsync { r -> dsn = r.get(ConfigService::class).getOrThrow("sentry.dsn") },
)
// typed shortcut for one dependency:
OpenTelemetryModule.forRootAsync { config: ConfigService -> serviceName = config.getOrThrow("app.name") }
```

The module is built **after** the providers it reads, in the right order.

## Writing your own

Say you want `import(PostgresModule.forRoot())` to set up the ORM from your configuration and export it. In NestJS this is a module with a static `forRoot` that returns `{ module, imports, providers, exports }`. In Kest, `DynamicModule.create` is the same idea:

```kotlin
@Provided data class PostgresModuleOptions(val isGlobal: Boolean = true)

@Module
class PostgresModule {
    companion object {
        fun forRoot(options: PostgresModuleOptions = PostgresModuleOptions()) = DynamicModule.create(PostgresModule::class) {
            global = options.isGlobal
            imports(
                ConfigModule.forRoot(),                                                  // other dynamic modules this one needs
                OrmModule.forRootAsync { config: ConfigService -> buildPostgresOptions(config) },
            )
            provide(options)                                                              // a value
            provide<Pool> { r -> Pool(r.get(ConfigService::class).getOrThrow<String>("pg.url")) }   // a factory, with the container
            exports(OrmModule::class)
        }
    }
}

Kest.run<AppModule> { import(PostgresModule.forRoot()) }
```

- `imports(...)` takes other dynamic modules. They are registered with yours, and a module imported by several of them is registered **once**.
- `provide(value)`, `provide<T> { r -> ... }` and `provide(Token) { r -> ... }` are `useValue` and `useFactory` ([Custom providers](/docs/fundamentals/custom-providers)).
- `global` and `exports` are recorded but do not hide anything: every provider is already visible to every module, because the module graph is checked at compile time rather than enforced at run time. Types supplied this way are marked `@Provided` so the compiler knows they exist.
- Java: `DynamicModule.create(PostgresModule.class, b -> { b.imports(...); b.provide(...); })`.

## Design tips for a good `forRoot`

- Put every setting in an **options class with sensible defaults**, so the common case is `forRoot()`.
- Offer `forRootAsync` when settings often come from configuration.
- Validate options **early** and throw a clear `KestException` ("DSN is not a valid URL") so a mistake fails at start-up, not at the first request.
- Keep the module's providers small; let users depend on your exported service or interface, not your internals.

## Static or dynamic?

| Use a normal `@Module` | Use a dynamic module |
|---|---|
| your own feature code (users, orders) | a library or infrastructure (database, JWT, cache) |
| nothing to configure | needs settings from the environment |
''' + more(("Modules", "core/modules"), ("Custom providers", "fundamentals/custom-providers"), ("Configuration", "core/configuration")))

page("fundamentals/injection-scopes", "Injection scopes", "One instance for the whole application, one per request, or a new one each time.", '''
The **scope** of a provider decides **how many instances exist** and **how long each lives**.

| Scope | Meaning | Use it for |
|---|---|---|
| `Scope.SINGLETON` | one instance for the whole application (the default) | almost everything: services, repositories, clients |
| `Scope.REQUEST` | a new instance for each HTTP request, shared by everything handled in that request | per-request state: the current tenant, a unit of work, request-specific caches |
| `Scope.TRANSIENT` | a new instance every time it is injected | a small stateful helper that must not be shared |

```kotlin
@Injectable(scope = Scope.REQUEST)
class RequestAudit(private val request: HttpRequest) : AutoCloseable {       // may inject the request or its context
    val actions = mutableListOf<String>()
    override fun close() { logger.info("request did ${actions}") }              // called when the request ends
}

@Injectable class OrderService(private val audit: RequestAudit)               // becomes request-scoped too (see below)
```

```mermaid
flowchart LR
  subgraph one[Singleton]
    S1[UserService - 1 instance]
  end
  subgraph req[Request scope]
    R1[Request A: RequestAudit #1]
    R2[Request B: RequestAudit #2]
  end
  subgraph tr[Transient]
    T1[each injection: a new Helper]
  end
```

## Singletons are shared by many threads

A singleton serves many requests **at the same time** (each on its own virtual thread). So it must be **thread-safe**: keep no per-request data in its fields; use immutable values, concurrent collections or locks. If something genuinely belongs to one request, make it request-scoped or pass it as a parameter. See the [concurrency model](/docs/concurrency).

## Scope bubbling

A singleton that depends on a **request-scoped** provider cannot be a singleton (it would hold on to one request's object forever), so it **becomes request-scoped itself**. This spreads up the chain: `OrderService` above is built per request because it needs `RequestAudit`, and so is anything that needs `OrderService`. The controller that uses it is built per request too. It works, but every request now builds those objects, so **keep the request-scoped part small** and at the edge.

## Request values without request scope

If you only need to carry a request id or the current user to deep code, you often do **not** need a request-scoped provider: use [`RequestContext`](/docs/recipes/async-local-storage), which is cheaper.

## Limits

- Request scope works for **HTTP** only (not queues, schedules or message handlers).
- **Guards and interceptors stay singletons.**
- A type has one provider across the whole application (not one per module as in NestJS).
- A request-scoped provider is closed (`AutoCloseable`) when the request ends.
''' + more(("Providers and injection", "core/providers"), ("Async local storage", "recipes/async-local-storage"), ("Circular dependency", "fundamentals/circular-dependency")))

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


## Cycles between dynamic modules (NestJS `forwardRef` in `imports`)

A configurable module is built by a function call (see [Dynamic modules](/docs/fundamentals/dynamic-modules)), so the NestJS form works there exactly as written: `imports(forwardRef { Other.forRoot() })`.

```kotlin
@Module class OrdersModule { companion object {
    fun forRoot() = DynamicModule.create(OrdersModule::class) {
        provide(OrderService::class) { r -> OrderService(r.get(InvoiceService::class)) }
        imports(forwardRef { BillingModule.forRoot() })        // NestJS: imports: [forwardRef(() => BillingModule)]
    }
} }

@Module class BillingModule { companion object {
    fun forRoot() = DynamicModule.create(BillingModule::class) {
        provide(InvoiceService::class) { InvoiceService() }
        imports(forwardRef { OrdersModule.forRoot() })         // the other way round: allowed
    }
} }
```

The other module is built the first time it is needed, and each module is registered once although both import each other. Kotlin annotations cannot hold a function call, so a `@Module` class marks its forward import with `forwardImports` instead (above). The two forms do the same job.

| NestJS | Kest |
|---|---|
| `@Inject(forwardRef(() => B))` on a constructor parameter | a `ForwardRef<B>` parameter, or `by inject()` |
| `imports: [forwardRef(() => Mod)]` in a `@Module` | `@Module(forwardImports = [Mod::class])` |
| `imports: [forwardRef(() => Mod)]` in a dynamic module | `imports(forwardRef { Mod.forRoot() })` |


## Read more

- [Providers and injection](/docs/core/providers)
- [Modules](/docs/core/modules)''')

page("fundamentals/module-reference", "Module reference", "Look up and create providers by hand.", '''
Normally a class gets what it needs in its constructor. Sometimes you must get a provider **dynamically**, by type chosen at run time, or **create an object** that is not registered. NestJS calls this `ModuleRef`; in Kest you inject the `Container`:

```kotlin
@Injectable
class ReportRunner(private val container: Container) {

    fun run(kind: KClass<out Report>): String =
        container.get(kind).render()                                   // a registered provider, chosen at run time

    fun parse(text: String): List<Row> {
        val parser = container.create(CsvParser::class)                // builds a class that is NOT registered, taking constructor arguments from the container
        return parser.parse(text)
    }
}
```

| Call | Does |
|---|---|
| `container.get(Type::class)` | the provider (a singleton: the shared one; a transient: a new one) |
| `container.getOrNull(Type::class)` | the provider, or `null` when none |
| `container.resolve(Type::class)` | like `get`, for transient providers: a new instance each call |
| `container.create(Type::class)` | builds a class **not** registered anywhere, filling its constructor from the container |
| `container.load(Module::class)` | registers a module after start-up ([Lazy-loading modules](/docs/fundamentals/lazy-loading-modules)) |

`create` uses reflection (the public constructor with the most parameters), and the object it builds gets **no lifecycle calls** and is not tracked by the container.

## When (not) to use it

Prefer constructor injection: it is checked at build time and visible in the class. Reach for the container when:

- you pick an implementation at run time (a strategy chosen by a name in the request);
- a framework-style component needs to find providers, like a plugin system (also see the [discovery service](/docs/fundamentals/discovery-service));
- you must create short-lived helper objects that take injected services.

A **registry** is often cleaner than the container: inject `List<Strategy>` or a map of providers and pick one.
''' + more(("Lazy-loading modules", "fundamentals/lazy-loading-modules"), ("Discovery service", "fundamentals/discovery-service")))

page("fundamentals/lazy-loading-modules", "Lazy-loading modules", "Load a module after start-up, when it is first needed.", '''
By default every module is loaded when the application starts. A rarely used part (an admin report, an import tool) can instead be loaded **on demand**, which keeps start-up fast and memory small.

```kotlin
@Injectable
class ReportController(private val loader: LazyModuleLoader, private val container: Container) {

    @Get("/reports/{id}")
    fun report(@PathParam id: String): String {
        loader.load(ReportsModule::class)                        // registers the module and its imports, runs their lifecycle hooks
        return container.get(ReportService::class).build(id)
    }
}
```

`LazyModuleLoader.load(ReportsModule::class)` (or `container.load(...)`) registers the module **and its imports** after start-up and runs their lifecycle hooks (`onModuleInit`...). Loading twice does nothing, so it is safe to call on every request.

```mermaid
sequenceDiagram
  participant R as First request
  participant L as LazyModuleLoader
  participant C as Container
  R->>L: load(ReportsModule)
  L->>C: register providers, run onModuleInit
  C-->>R: ReportService available
  Note over R,C: later requests: load() does nothing
```

## What works, and what does not

| Works | Does **not** happen automatically |
|---|---|
| the module's **providers** become available and are created | **HTTP routes** of its controllers: routes are read when the server starts |
| lifecycle hooks run | handlers found at start-up: `@OnEvent`, `@Cron`, `@MessagePattern`, `@Processor` |

So a lazily loaded module is for **services and logic** you call from code that exists already (as above), not for adding endpoints. A module that must serve routes or listen for events belongs in the normal `imports`.

## Practical advice

- Measure first. JVM start-up is rarely dominated by module loading; lazy loading mostly helps rarely used, heavy modules (big libraries, large caches).
- Do not use it to hide missing imports: the build-time checks do not cover lazily loaded modules, so a wrong wiring shows up when the module is first loaded.
''' + more(("Dynamic modules", "fundamentals/dynamic-modules"), ("Module reference", "fundamentals/module-reference")))

page("fundamentals/execution-context", "Execution context", "What a guard, interceptor or filter knows about the call in progress.", '''
Guards, interceptors and exception filters do not know in advance which endpoint they protect, so they receive an **`ExecutionContext`**: a description of the call in progress.

| Member | Meaning |
|---|---|
| `request` | the `HttpRequest` (method, path, query, headers, body); for messages and gRPC, headers carry the message headers or metadata |
| `principal` | the authenticated caller, set by an authentication guard (read and write) |
| `controller`, `handler` | the controller class and the name of the method being called |
| `annotation<A>()` | an annotation of type `A` on the handler, else on the controller (NestJS `getAllAndOverride`) |
| `handlerMetadata`, `classMetadata` | all annotations of the handler and of the controller |
| `http` | the `HttpContext`: request-scoped providers, path parameters, response headers and cookies |

## One guard for many endpoints

The power of the context is that **one** guard can apply a policy driven by annotations on each endpoint:

```kotlin
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS) @Metadata
annotation class RequiresReason(val text: String)

@Injectable
class AuditGuard(private val audit: AuditLog) : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        val reason = ctx.annotation<RequiresReason>()?.text            // @RequiresReason("...") on the handler or its controller
            ?: return true                                              // no annotation: nothing to check
        audit.record(ctx.principal?.id, "${ctx.controller.simpleName}.${ctx.handler}", reason)
        return true
    }
}

@Controller("/payments") @UseGuards(AuditGuard::class)
class PaymentsController {
    @RequiresReason("refund requested by support") @Post("/{id}/refund") fun refund(@PathParam id: String) = ...
    @Get("/{id}") fun find(@PathParam id: String) = ...                        // not audited
}
```

`annotation<A>()` looks at the **handler first, then the controller**, so a method can override a class-wide setting. Annotations are generated by the processor at build time, so reading them costs nothing per request. Your own annotations become readable this way when marked `@Metadata` ([Custom decorators](/docs/core/decorators)).

## One shape for every transport

The same context is used for HTTP, microservice, WebSocket and gRPC handlers, so a guard or interceptor you write once works on all of them. For a message handler the "headers" are the message headers; for a WebSocket handler the "request" is the connection's handshake.

## Setting the principal

```kotlin
ctx.principal = SimplePrincipal("u-1", setOf("admin"))      // after you authenticated; later guards and the handler can use it
```
''' + more(("Guards", "concepts/guards"), ("Custom decorators", "core/decorators")))

page('core/lifecycle', 'Lifecycle events', 'Run code when the application starts and stops.', r'''An application has a life: it **starts** (providers are created), **runs**, and **stops** (connections must close, work must finish). A **lifecycle hook** is a method the container calls at a moment you choose. You opt in by implementing an interface:

| Hook | Called | Typical use |
|---|---|---|
| `OnModuleInit` | after the module's providers are built | warm a cache, validate configuration |
| `OnApplicationBootstrap` | after **every** module has initialised | start background work that needs everything ready |
| `OnModuleDestroy` | when shutdown begins | stop accepting new work |
| `BeforeApplicationShutdown(signal)` | after destroy hooks, before listeners close | wait for in-flight work |
| `OnApplicationShutdown(signal)` | last | release resources: close pools, flush buffers |

`OnInit` and `OnShutdown` are shorter variants with no module distinction.

```kotlin
@Injectable
class CacheWarmer(private val products: ProductRepository, private val cache: CacheService) : OnApplicationBootstrap, OnApplicationShutdown {
    private val log = Logger("CacheWarmer")

    override fun onApplicationBootstrap() {
        log.log("warming caches")
        products.popular().forEach { cache.put("product:${it.id}", it) }
    }
    override fun onApplicationShutdown(signal: String?) = log.log("bye ($signal)")
}
```

```mermaid
sequenceDiagram
  participant K as Container
  K->>K: build every provider (dependencies first)
  K->>K: OnModuleInit, for each
  K->>K: OnApplicationBootstrap, for each
  Note over K: running, serving requests
  K->>K: OnModuleDestroy  (shutdown begins, reverse order)
  K->>K: BeforeApplicationShutdown(signal)
  K->>K: OnApplicationShutdown(signal)
```

Shutdown runs in **reverse creation order**: what was created last (usually the things that depend on others) is stopped first, so a service never loses its dependency while it still works.

## Graceful shutdown

`Kest.run` listens for the stop signals. When the process receives **SIGINT** (Ctrl+C) or **SIGTERM** (`kill`, `docker stop`, Kubernetes), it logs the signal, closes the container, and runs the hooks above with that name as `signal`:

```text
[KestApplication] Received SIGINT
[KestApplication] Shutting down (SIGINT)
[ShutdownLogger] Stopping accepting work
[ShutdownLogger] Application shutdown complete (signal: SIGINT)
```

The web server stops accepting new connections and lets running requests finish. A process that ends without a signal (its `main` returns, or the program calls `exit`) logs `Shutting down` and passes `null` as the signal.

A **second signal** while the shutdown is in progress stops the process at once. Do your final work in `BeforeApplicationShutdown` and `OnApplicationShutdown`, and keep it short: the orchestrator stops the process after its grace period (30 seconds by default in Kubernetes).

In tests, `module.close()` (or `container.close()`) runs the same hooks, with `signal = null`.

## Good practice

- **Keep hooks fast and safe.** A hook that throws stops start-up: fine for "database unreachable", not for optional work.
- Start threads and schedulers in `OnApplicationBootstrap`, stop them in `OnModuleDestroy`, so nothing runs against half-started parts.
- Do not rely on hook order **between** providers; rely on dependencies (a provider is created after what it needs).
- For slow essential setup before the first request see [Asynchronous providers](/docs/fundamentals/async-providers).


## Read more

- [Logging](/docs/application/logging)
- [Asynchronous providers](/docs/fundamentals/async-providers)
- [Health checks](/docs/platform/health)''')

page("application/logging", "Logging", "A built-in logger in the NestJS format, with colours, levels and a JSON mode.", '''
Logging is how an application tells you **what it is doing**. Kest has a logger built in (`Logger`, in `core`), so every package logs the same way and you can redirect all of it in one place.

```kotlin
@Injectable
class UserService {
    private val log = Logger(UserService::class)             // named after the class; Java: Logger.of(UserService.class)

    fun create(u: User) {
        log.log("created ${u.id}")                           // normal information
        log.debug("details: $u")                             // only while debugging
        log.warn("slow response from the mail server")      // something odd, not broken
        log.error("failed to save", exception)               // a failure; the stack trace is printed
        log.fatal("giving up")                               // the application cannot continue
    }
}
```

The output has the NestJS layout, one colour per level:

```
[Kest] 12345  - 11/12/2026, 10:15:30 AM     LOG [KestFactory] Starting Kest application...
[Kest] 12345  - 11/12/2026, 10:15:30 AM     LOG [InstanceLoader] UsersModule dependencies initialized +1ms
[Kest] 12345  - 11/12/2026, 10:15:30 AM     LOG [RoutesResolver] UserController {/users}:
[Kest] 12345  - 11/12/2026, 10:15:30 AM     LOG [RouterExplorer] Mapped {/users/{id}, GET} route +2ms
[Kest] 12345  - 11/12/2026, 10:15:31 AM    WARN [UserService] Cache is cold +1203ms
[Kest] 12345  - 11/12/2026, 10:15:32 AM   ERROR [OrderService] Payment failed
java.lang.IllegalStateException: ...
```

The framework logs its own start-up in the same structure (`KestFactory`, `InstanceLoader`, `RoutesResolver`, `RouterExplorer`, `KestApplication`), and its errors under `ExceptionsHandler` and the component name.

| Level | Use it for | Colour | Stream |
|---|---|---|---|
| `VERBOSE` | very detailed tracing | cyan | stdout |
| `DEBUG` | information useful when diagnosing | magenta | stdout |
| `LOG` | normal events worth recording (the default level) | green | stdout |
| `WARN` | unexpected but handled | yellow | stderr |
| `ERROR` | a failure, with its stack trace | red | stderr |
| `FATAL` | the application cannot go on | bold red | stderr |

The `[Kest]` prefix and the pid are green, the context yellow, and `+Nms` (yellow) is the time since the previous message **from the same context**. Colours switch on when the output is a terminal and `NO_COLOR` is not set; force them with `FORCE_COLOR=1` or `-Dkest.log.colors=true` (IDE run windows are not terminals), and off with `-Dkest.log.colors=false`.

## Settings

```kotlin
Logging.level = LogLevel.DEBUG                                   // the lowest level shown (LOG by default)
Logging.configure { prefix = "Shop"; colors = false; timestamp = true; timeDiff = false }
Logging.configure { json = true }                                // one JSON object per line, for log collectors
```

## Production: JSON logs

Humans read coloured text; **machines** read JSON. In production, use `json = true`: each line is one object that a log collector (Loki, Elasticsearch, CloudWatch) can index and search:

```json
{"level":"error","pid":123,"timestamp":1731400000000,"message":"Payment failed","context":"OrderService","error":{"type":"java.lang.IllegalStateException","message":"...","stack":"..."}}
```

Put the **trace id** in your messages so a log line can be found from its trace: `log.log("charging (trace ${tracing.currentTraceId()})")`, or use the [LGTM stack](/docs/observability/lgtm-stack) sinks, which add it for you.

## Send logs somewhere else

All logging goes through one **sink**. Replace it to write to a file, a service, or several places at once:

```kotlin
Logger.overrideLogger(LogSink { level, context, message, error -> myAppender.write(level, context, message, error) })
Logger.overrideLogger(LokiLogSink("http://loki:3100", labels = mapOf("service" to "shop")))     // package lgtm
```

## What to log

- **Do** log decisions and boundaries: a payment started and finished, an external call failed, a retry happened.
- **Do not** log secrets or personal data (passwords, tokens, card numbers). Logs are copied, kept and read by many people.
- One line per event, with the ids needed to find the case (`order 42`), not entire objects.
- Do not log in tight loops; use a [metric](/docs/platform/metrics) for counts.
''' + more(("Lifecycle events", "core/lifecycle"), ("LGTM stack", "observability/lgtm-stack"), ("Error monitoring", "observability/error-monitoring")))

page("fundamentals/discovery-service", "Discovery service", "Find every method marked with an annotation, so you can build your own framework features.", '''
Many features are really "**find everything marked with X and do something with it**": run every `@Cron` method on a schedule, subscribe every `@OnEvent` method to the event bus, register every `@McpTool` as a tool. NestJS calls the finder `DiscoveryService`. In Kest it is `Container.methodsWith<A>()` and `classesWith<A>()`.

They are backed by metadata the **processor generated at build time**, so no classpath scanning and no reflection happens at start-up.

Build a small feature of your own: a method annotation that reacts to order events.

```kotlin
// 1. a discoverable annotation of your own
@Discoverable @Target(AnnotationTarget.FUNCTION)
annotation class OnOrderEvent(val type: String)

// 2. use it anywhere on a provider
@Injectable class Emails { @OnOrderEvent("paid") fun receipt(order: Order) { ... } }
@Injectable class Stock  { @OnOrderEvent("paid") fun reserve(order: Order) { ... }  @OnOrderEvent("cancelled") fun release(order: Order) { ... } }

// 3. read it back, with the instance to call, when the application starts
@Injectable
class OrderEvents(container: Container) : OnApplicationBootstrap {
    private val handlers = container.methodsWith<OnOrderEvent>().groupBy { it.annotation.type }

    override fun onApplicationBootstrap() = handlers.forEach { (type, list) ->
        println("$type handled by " + list.joinToString { "${it.owner.simpleName}.${it.method.name}" })
    }
    fun publish(type: String, order: Order) = handlers[type].orEmpty().forEach { it.invoke(order) }       // call each handler
}
```

`methodsWith` returns, for each match: the provider **instance** (`owner`), the **method** (its name, parameter names and types, and all its annotations) and the matching **annotation** (with its values). `classesWith` does the same for annotations on classes.

```mermaid
flowchart LR
  A["@OnOrderEvent on methods<br/>(processor records them at build time)"] --> M["container.methodsWith&lt;OnOrderEvent&gt;()"]
  M --> L[your code: subscribe, schedule, register]
```

This is exactly how `@Cron`, `@OnEvent`, `@MessagePattern`, `@Processor`, `@QueryParam`, `@McpTool` and `@AiTool` work: each package asks for its own annotation and wires the methods. You can add such features to your application, or publish them as your own package.

## Notes

- The annotation must be marked `@Discoverable` and the class that has the method must be a provider.
- Parameter **names** and types are available (`it.method.params`), so you can build argument binding. Kotlin **default values** are not visible: treat a nullable parameter as optional.
- Call it **after** the container is built (a lifecycle hook, or a constructor that takes the `Container`).
''' + more(("Custom decorators", "core/decorators"), ("Module reference", "fundamentals/module-reference")))

page("fundamentals/platform-agnosticism", "Platform agnosticism", "Your code does not depend on a web server, and you choose the engine.", '''
Your controllers, guards, pipes and services never touch a web-server library. They work with Kest's own small types (`HttpRequest`, `HttpResponse`). The actual server is an **engine** you plug in, so you can change the server (or run the same code somewhere else) without touching your application.

```mermaid
flowchart LR
  subgraph your[Your code]
    C[Controllers, guards, pipes, filters]
  end
  C --- A["HttpApplication<br/>(Kest's pipeline)"]
  A --- E1[Netty engine]
  A --- E2[JDK engine]
  A --- E3[Vert.x engine]
  A --- E4[Lambda: ServerlessHttp]
```

An engine implements one small interface, `HttpAdapter`: it turns its native request into an `HttpRequest`, calls the application, and writes the `HttpResponse` back.

| Package | Engine | Good for |
|---|---|---|
| `http-server-netty` | Netty: epoll, kqueue or NIO, TLS, HTTP/2, graceful shutdown, `@NonBlocking` fast path, WebSockets | production |
| `http-server-vertx` | Eclipse Vert.x: non-blocking event loops, can share a `Vertx` instance with the rest of your application | teams that already run Vert.x |
| `http-server-jdk` | the JDK's built-in server, one virtual thread per request, no extra dependencies | tests, small tools |
| `serverless` | AWS Lambda / API Gateway events instead of a socket | functions ([Serverless](/docs/recipes/serverless)) |

```kotlin
app.http(NettyHttpAdapter(8080)) { ... }       // production
app.http(VertxHttpAdapter(8080)) { ... }       // the same application on Vert.x
app.http(JdkHttpAdapter(0)) { ... }            // port 0 picks a free port: useful in tests
```

Netty and the JDK engine pass the same test suite. The Vert.x engine passes tests of the same kind for routes, bodies, query strings, headers and streamed responses. It does not support WebSockets yet: use Netty for those.

## Injecting the engine

The engine does not have to be chosen in `main`. Register it as a provider of the `HttpAdapter` type, and the code that starts the server asks the container for whichever one the application was given. The choice can come from configuration, so switching servers is a setting, not a code change:

```kotlin
@Module class EngineModule { companion object {
    fun forRoot() = DynamicModule.create(EngineModule::class) {
        provide(HttpAdapter::class) { r ->
            when (r.get(ConfigService::class).get<String>("server.engine", "netty")) {
                "vertx" -> VertxHttpAdapter(port = 8080)
                "jdk" -> JdkHttpAdapter(port = 8080)
                else -> NettyHttpAdapter(port = 8080)
            }
        }
    }
} }

fun main() {
    val app = Kest.run<AppModule> { import(ConfigModule.forRoot(), EngineModule.forRoot()) }
    val server = app.http(app.get(HttpAdapter::class))      // the engine the configuration chose
    // ...
    server.stop()
}
```

With `server.engine=vertx` in your configuration, the same application starts on Vert.x. Nothing else changes: the controllers, guards and services are the same. A test can import a different engine in the same way, which is how the platform tests run one application on all three engines.

## Vert.x

`VertxHttpAdapter(port, host, vertx)` reads requests on Vert.x event loops and runs the handlers on virtual threads, so blocking code is fine in them. Pass your own `Vertx` to share its event loops and worker pools with the rest of your application; the engine then leaves it running when it stops. Without one, the engine creates a Vert.x instance and closes it on stop.

```kotlin
val vertx = Vertx.vertx()                                   // your instance, shared with other code
val server = app.http(VertxHttpAdapter(8080, vertx = vertx))
```

Vert.x has its own WebSocket API, but Kest's WebSocket gateways are not wired to it yet: start the application on Netty when you need them.

## Writing your own engine

Implement `HttpAdapter.start(app)`: listen for requests, build an `HttpRequest`, call `app.handle(request)` (it is a `suspend` function that returns the `HttpResponse`), and write it. The Vert.x and JDK engines are short examples of the shape, and the same pattern fits any server library. Most applications never need this.

## Why it matters

- **Testing:** use the JDK engine on a random port, with no network setup.
- **Portability:** the same application runs as a server, as a Lambda function, or behind another transport.
- **Upgrades:** a server library can be replaced without rewriting application code.
''' + more(("HTTP adapters", "http/http-adapters"), ("Serverless", "recipes/serverless"), ("Execution context", "fundamentals/execution-context")))

page("fundamentals/standalone-applications", "Standalone applications", "Use the container without a web server: workers, scripts and command-line tools.", '''
You do not need a web server to use Kest. A **standalone application** builds the container (so you get dependency injection, configuration, the database, queues, schedules) and does not start HTTP.

```kotlin
fun main() {
    val app = Kest.create<AppModule>()                       // build every provider; no web server
    app.get(ReportService::class).sendDailyReport()          // use any provider
    app.close()                                              // run the shutdown hooks and exit
}
```

`Kest.create` only builds the container. `Kest.run` does the same and also logs the start-up and registers a **shutdown hook**, which is what a long-running process wants.

## Three common shapes

**1. A script or one-off job** (a data migration, a report): create, do the work, close, exit, as above.

**2. A worker** that processes queue jobs, runs scheduled tasks and handles events, with no HTTP:

```kotlin
fun main(args: Array<String>) {
    Kest.run<WorkerModule>(args)            // queue processors and @Cron jobs start with the container
    Thread.currentThread().join()           // keep the process alive
}
```

Run several of them to add capacity: queue jobs are shared among workers, and [locks](/docs/reliability/distributed-locks) keep a scheduled job to one at a time. `kest new --template worker` creates this layout.

**3. A command-line tool** with arguments and sub-commands: see [Commander](/docs/recipes/commander).

## Hybrid applications

One container can serve HTTP **and** consume messages: `app.http(...)` and `app.microservice(...)` on the same `Kest.run` ([Hybrid application](/docs/faq/hybrid-application)).

## In tests

`Testing.createModule<AppModule>()` is a standalone container with overrides ([Testing](/docs/platform/testing)).
''' + more(("Commander", "recipes/commander"), ("Hybrid application", "faq/hybrid-application"), ("Testing", "platform/testing")))

page("platform/testing", "Testing", "Test with the real application, replace only what you must.", '''
Kest is designed so that tests use the **real application**, not a pile of mocks. You start your module (or a slice of it), replace the few things that talk to the outside world (an email service, a payment API), and call it over real HTTP.

## A first test

```kotlin
class OrdersTest {
    @Test fun `placing an order returns 201 and sends a mail`() {
        val mailer = FakeMailer()
        val module = Testing.createModule<AppModule> {
            overrideProvider(Mailer::class, mailer)                                       // replace one provider with a fake
            overrideGuard(JwtAuthGuard::class) { ctx -> ctx.principal = SimplePrincipal("test-user", setOf("admin")); true }   // skip real login
        }
        val server = module.startHttp(NettyHttpAdapter(0)) { usePipes(ValidationPipe::class) }       // port 0: any free port
        try {
            server.post("/orders", """{"item":"boots","quantity":1}""").expectStatus(201).expectBodyContains("boots")
            assertEquals(1, mailer.sent.size)
            server.post("/orders", """{"quantity":0}""").expectStatus(400)               // test the refusals too
        } finally { module.close() }                                                      // stops the server and the container
    }
}
```

NestJS's `Test.createTestingModule(...).overrideGuard(X).useValue(y).compile()` becomes the block above.

## What you can replace

| Helper | Replaces |
|---|---|
| `overrideGuard(Type::class)` | the guard with one that lets every request through |
| `overrideGuard(Type::class) { ctx -> ... }` | with a function that decides (and may set `ctx.principal`) |
| `overrideGuard(Type::class, fake)`, `overrideInterceptor`, `overridePipe`, `overrideFilter`, `overrideMiddleware` | with your own instance |
| `overrideProvider(Type::class, instance)`, `overrideProvider(Type::class) { ... }` | any provider, with any object (a hand-written fake or a mock) |
| `override<T>(instance)`, `provide<T> { r -> ... }`, `provideAsync` | the core operations the above are built on |

Overrides take effect **wherever the type is used** (`@UseGuards`, a composed decorator, a global guard), because those are all resolved from the container.

## The test client

`TestServer` has `get`, `post`, `put`, `patch`, `delete` and `send`. A `TestResponse` has `status`, `text`, `body`, `header(name)` and `expectStatus`, `expectHeader`, `expectBodyContains`. It does **not follow redirects**, so you can assert on them.

```kotlin
val r = server.get("/orders/1", mapOf("authorization" to "Bearer t"))
assertEquals(200, r.status)
assertEquals("application/json", r.header("content-type")?.substringBefore(';'))
```

## Three levels of test

| Level | How | Speed | Catches |
|---|---|---|---|
| **Unit** | `new` the class with fakes; no framework | instant | logic bugs in one class |
| **Slice** | `createModule<OrdersModule>` with fakes for the edges | fast | wiring and one feature end to end |
| **Full** | `createModule<AppModule>` with real databases | slower | real integration |

Most tests belong in the first two. A unit test needs nothing from Kest: your classes are plain Kotlin with constructor parameters, so pass a fake in.

## Real servers

The repository's own tests run against **real** PostgreSQL, MySQL, MongoDB, Redis, Memcached, NATS, RabbitMQ, MQTT, Kafka, an SMTP server, and Loki, Prometheus, Tempo and Grafana, started by `tools/test-infra.sh up all` (and removed by `down`). A test whose server is not reachable **skips itself**, so `./gradlew build` still works on a machine without Docker, but then it proves less. Prefer a real database over a mocked one for repository tests: a mock cannot tell you your SQL is wrong.

## Tests that need time or randomness

Pass a clock or a seed into the class (a constructor parameter or an option such as the workflow `clock`) instead of calling `Instant.now()` inside, so a test can control it. Several packages take such options (`sleeper`, `clock`) for this reason.

## Concurrency in tests

Handlers run in parallel, so test shared components from many threads: submit work to a fixed pool and assert on **exact totals**. The framework's own tests do this for the metrics registry, the cache stores, sagas and a decorated bean.

## Good practice

- Always close the module (`finally { module.close() }` or a JUnit `@AfterEach`): leaked database pools make later tests fail or skip.
- Test the **refusals** (400, 401, 403, 404, 409), not only the happy path.
- Use a fresh module per test, or reset shared state, so tests do not depend on order.
- Keep fakes **small and honest**: a `FakeMailer` that records messages is better than a mock that replays a script.
''' + more(("Providers and injection", "core/providers"), ("Validation", "http/validation")))
