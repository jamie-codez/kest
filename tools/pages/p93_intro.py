import os
from gen_pages_lib import *
for slug in ["getting-started", "core/modules"]:
    f = os.path.join(ROOT, slug + ".mdx")
    if os.path.exists(f) and MARK not in open(f).read(): os.remove(f)

page("getting-started", "First steps", "Build and run your first Kest application, and understand every piece of it.", '''
## What is Kest?

Kest is a framework for building backend applications on the JVM, in **Kotlin** (and Java). You write your application as small classes (controllers that answer HTTP requests, services that hold the logic, repositories that talk to a database), and Kest connects them together. It will feel familiar if you have used NestJS, Spring or ASP.NET, and you do not need to know any of them.

Two ideas are worth knowing before you start:

1. **Dependency injection.** A class says what it needs in its constructor (`class OrderController(private val orders: OrderService)`) and Kest hands it one. You never write `OrderService()` yourself, so every class is easy to test and to replace.
2. **Wiring happens at build time.** A tool called the *processor* (KSP) reads your code while it compiles and generates the connecting code. There is no scanning at start-up and no reflection magic, so the application starts fast and **wiring mistakes fail the build**, not production.

```mermaid
flowchart LR
  A["Your classes<br/>@Controller @Injectable @Module"] --> B["Kest processor (KSP)<br/>runs while compiling"]
  B --> C["Generated code<br/>routes, wiring, validators"]
  C --> D["Your running application"]
  B -. "a mistake is a build error" .-> E[you fix it before it ships]
```

## The quickest way

```bash
kest new shop --package com.acme.shop
cd shop && gradle wrapper && ./gradlew run
./gradlew kest --args="g resource orders"      # add a CRUD resource, wired in
```

`kest new` writes a ready project: a Gradle build, an application module, a first controller, configuration and a test. See [The command line](/docs/cli/usage). The rest of this page builds the same thing **by hand**, so you can see what each piece does.

## Requirements

- **JDK 21** as `JAVA_HOME` (`java -version` should say 21). A different default JDK is the most common reason a first build fails.
- Gradle with the Kotlin plugin and the `com.google.devtools.ksp` plugin (the project that `kest new` writes has both).

## Dependencies

```kotlin title="build.gradle.kts"
plugins { id("com.google.devtools.ksp") }

dependencies {
    implementation(platform("com.github.jamie-codez.kest:bom:v2.2.0"))   // one version for every package
    implementation("com.github.jamie-codez.kest:core")
    implementation("com.github.jamie-codez.kest:http-server")
    implementation("com.github.jamie-codez.kest:http-server-netty")         // the web server engine (or http-server-jdk)
    implementation("com.github.jamie-codez.kest:json-kotlinx")              // turns JSON into objects and back (or json-jackson)
    implementation("com.github.jamie-codez.kest:validation")
    ksp(platform("com.github.jamie-codez.kest:bom:v2.2.0"))        // the BOM must be applied to ksp too
    ksp("com.github.jamie-codez.kest:processor")                            // once; it serves every package
}
```

Kest is split into **packages** (`core`, `http-server`, `orm`, `queue`...). You add only what you use. The **BOM** (bill of materials) pins one version for all of them so they always fit together, and the **processor** is added once and works for every package.

## A first application

Three kinds of class make up most applications.

**A service** holds the logic. `@Injectable` tells Kest it may create one and give it to anyone who asks:

```kotlin title="UsersModule.kt"
data class CreateUserDto(@field:Email val email: String)       // what a client sends
data class UserDto(val id: String, val email: String)         // what we answer

@Injectable
class UserService {
    private val users = HashMap<String, UserDto>()
    fun find(id: String) = users[id]
    fun register(dto: CreateUserDto) = UserDto(dto.email.substringBefore('@'), dto.email).also { users[it.id] = it }
}
```

**A controller** receives HTTP requests. Each method is a *route*: the annotation says the HTTP method and path, and the parameters say where each value comes from:

```kotlin
@Controller("/users")                                   // every route below starts with /users
class UserController(private val users: UserService) { // Kest passes the service in
    @Post fun create(@Body body: CreateUserDto): UserDto = users.register(body)      // POST /users, JSON body -> object

    @Get("/{id}")                                       // GET /users/42
    fun get(@PathParam id: String): UserDto =
        users.find(id) ?: throw NotFoundException("user $id not found")                // becomes a 404 response

    @Get fun list(@QueryParam limit: Int?): List<UserDto> = emptyList()                      // GET /users?limit=10 (optional)
}
```

**A module** groups related classes and says what belongs together:

```kotlin
@Module(providers = [UserService::class], controllers = [UserController::class])
class UsersModule
```

Finally an **application module** that imports the others, and a `main` that starts everything:

```kotlin title="Main.kt"
@Module(imports = [UsersModule::class, KotlinxJsonModule::class, ValidationModule::class])
class AppModule

fun main(args: Array<String>) {
    val app = Kest.run<AppModule>(args)                  // build the container: create every provider, in the right order
    app.http(NettyHttpAdapter(port = 8080)) {            // start the web server
        usePipes(ValidationPipe::class)                  // check every request body against its annotations
    }
    Thread.currentThread().join()                        // keep the process alive
}
```

## Run it and try it

```bash
./gradlew run
```

The log lists every route it found, then says the server is up:

```
[RouterExplorer] Mapped {/users, POST} route
[RouterExplorer] Mapped {/users/{id}, GET} route
```

```bash
curl -X POST localhost:8080/users -H 'content-type: application/json' -d '{"email":"ann@example.com"}'
# {"id":"ann","email":"ann@example.com"}

curl localhost:8080/users/ann        # {"id":"ann","email":"ann@example.com"}
curl localhost:8080/users/nobody     # {"statusCode":404,"message":"user nobody not found","error":"Not Found"}
```

A request with a bad body is refused **before** your code runs, with a clear message:

```bash
curl -X POST localhost:8080/users -H 'content-type: application/json' -d '{"email":"nope"}'
# {"statusCode":400,"message":["email must be an email"],"error":"Bad Request"}
```

## What happened when you pressed run

```mermaid
sequenceDiagram
  participant M as main()
  participant K as Kest container
  participant S as Web server (Netty)
  M->>K: Kest.run<AppModule>()
  K->>K: read the generated wiring, create UserService, then UserController
  M->>S: app.http(port 8080)
  S->>S: register the routes, start listening
  Note over S: curl POST /users arrives
  S->>K: route /users POST -> UserController.create(body)
  K-->>S: UserDto
  S-->>M: 200 with JSON
```

## The mistakes everyone makes once

| You see | It means | Fix |
|---|---|---|
| the build fails: `'X' is listed in 'controllers' but is not annotated with @Injectable, @Controller or @Repository` | a class is in a module list but Kest does not know what it is | add the annotation |
| the build fails: `X needs Y, but it is not visible in ...` | a class asks for something its module cannot see | the message names the fix: add `Y` to a module's `providers`, or import the module that exports it |
| `No provider registered for ...Y` at start | a package you use is configured at start-up (a database, a secret) and you did not import its module | `Kest.run<AppModule> { import(TheModule.forRoot { ... }) }` |
| `No JSON codec registered` | no JSON module imported | import `KotlinxJsonModule` or `JacksonJsonModule` |
| Gradle or KSP errors right away | the wrong JDK | `JAVA_HOME` must be JDK 21 |

## Where next

- Learn the building blocks in order: [Controllers](/docs/http/controllers), [Providers](/docs/core/providers), [Modules](/docs/core/modules), then the request pipeline: [Middleware](/docs/concepts/middleware), [Guards](/docs/concepts/guards), [Interceptors](/docs/concepts/interceptors), [Pipes](/docs/concepts/pipes), [Exception filters](/docs/concepts/exception-filters).
- Add a database: [Data](/docs/data/databases). Add login: [Authentication](/docs/security/authentication).
- `examples/basic` is a complete small application and `examples/store-api` exercises most of the framework.
''' + more(("Controllers", "http/controllers"), ("Providers", "core/providers"), ("The command line", "cli/usage")))

page("core/modules", "Modules", "Group related classes, and say what is shared.", '''
## Why modules

An application has dozens of classes. A **module** is a folder-sized unit of the application: *users*, *orders*, *payments*. It lists the classes that belong together and says which of them other modules may use. Modules keep a growing application understandable: you can see what *orders* needs from *payments* by reading two lines, not by searching the project.

```kotlin
@Module(
    imports = [AuthModule::class],                                    // modules whose exports I use
    providers = [UserService::class, InMemoryUserRepository::class], // classes I own that can be injected
    controllers = [UserController::class],                            // classes that receive requests (routes, resolvers, gateways, commands)
    exports = [UserService::class],                                   // what other modules may use from me
)
class UsersModule
```

| Part | Meaning |
|---|---|
| `imports` | other modules I depend on; I can use what they **export** |
| `providers` | services, repositories and helpers created and owned by this module |
| `controllers` | classes that handle input: HTTP controllers, GraphQL resolvers, WebSocket gateways, CLI commands |
| `exports` | the subset of my providers (or modules I imported) that others may inject |
| `global = true` | every module may use my exports without importing me |

## Sharing between modules

Say orders needs to look up users:

```mermaid
flowchart LR
  A[AppModule] --> O[OrdersModule]
  A --> U[UsersModule]
  O -- imports --> U
  U -- "exports UserService" --> O
```

```kotlin
@Module(providers = [UserService::class], exports = [UserService::class]) class UsersModule
@Module(imports = [UsersModule::class], providers = [OrderService::class], controllers = [OrderController::class]) class OrdersModule

@Injectable class OrderService(private val users: UserService)         // allowed: OrdersModule imports UsersModule, which exports it
```

If `UsersModule` forgot to export `UserService`, the **build fails** with a message naming exactly what to add:

```
OrderService (in OrdersModule) needs UserService, but it is not visible in OrdersModule.
  Provided by UsersModule, which OrdersModule imports, but UsersModule does not export it.
  Fix: add UserService to UsersModule's `exports`.
```

This check (every dependency must be visible from the module that declares the provider), plus checks for circular imports, circular constructor dependencies, duplicate routes within a module and unknown parameters in route paths, run at **compile time** for modules written with `@Module`. A mistake never reaches production.

<Callout type="warning" title="Difference from NestJS">
Providers are unique **per type across the whole application**, not per module: two modules cannot each own a different instance of the same class. Visibility between modules is enforced when you build; at run time every provider is available to the container.
</Callout>

## Organising a real application

A common layout is one module per feature, plus a few shared ones:

```
src/main/kotlin/com/acme/shop/
  AppModule.kt                 imports every feature module and the infrastructure modules
  users/    UsersModule.kt  UserController.kt  UserService.kt  UserRepository.kt
  orders/   OrdersModule.kt ...
  payments/ PaymentsModule.kt ...
  shared/   guards, filters, interceptors, small utilities (a SharedModule if they are providers)
```

- Keep a feature module **small and cohesive**; split when it passes a few thousand lines or two teams edit it.
- Export only what other modules need (usually one service, a *facade*), and keep repositories private to their module. That makes the module boundary real.
- Put a class used by many modules (a logger wrapper, a clock) in a module marked `global = true`, sparingly: global modules hide dependencies.
- Generate the files with `kest g resource orders`; it adds the new module to the nearest parent for you.

## Dynamic modules

Some modules need values only the application knows: a database URL, a secret key. These are **dynamic modules**, configured with `forRoot` or `register` and a block:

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

You can write your own: see [Dynamic modules](/docs/fundamentals/dynamic-modules).

## Standalone applications

```kotlin
val app = Kest.create<AppModule>()   // the container only: no web server
```

Use it for workers, scripts, command-line tools and tests ([Commander](/docs/recipes/commander), [Standalone applications](/docs/fundamentals/standalone-applications)). A *hybrid* application runs `http { }` and `microservice(...)` on one container.

## Writing your own configurable module

This is the NestJS pattern of a module that imports `ConfigModule`, configures another module with `forRootAsync({ inject: [ConfigService], useFactory })`, and exports it:

```ts
// NestJS
@Module({})
export class PostgresModule {
  static forRoot(options: PostgresModuleOptions = {}): DynamicModule {
    return { module: PostgresModule, global: options.isGlobal ?? true,
      imports: [ConfigModule, TypeOrmModule.forRootAsync({ imports: [ConfigModule], inject: [ConfigService], useFactory: buildPostgresOptions })],
      exports: [TypeOrmModule] };
  }
}
```

```kotlin
// Kest
@Provided data class PostgresModuleOptions(val isGlobal: Boolean = true)

@Module
class PostgresModule {
    companion object {
        fun forRoot(options: PostgresModuleOptions = PostgresModuleOptions()) = DynamicModule.create(PostgresModule::class) {
            global = options.isGlobal
            imports(
                ConfigModule.forRoot(),
                OrmModule.forRootAsync { config: ConfigService -> buildPostgresOptions(config) },
            )
            provide(options)                                                  // a value
            provide<Pool> { r -> Pool(r.get(ConfigService::class).getOrThrow<String>("pg.url")) }   // useFactory, with the container
            exports(OrmModule::class)
        }
    }
}

Kest.run<AppModule> { import(PostgresModule.forRoot()) }
```

- `imports(...)` takes other dynamic modules. They are registered with yours, and a module imported by several of them is registered once.
- `provide(value)`, `provide<T> { r -> ... }` and `provide(Token) { r -> ... }` are `useValue` and `useFactory`.
- `global` and `exports` are recorded but do not hide anything: every provider is already visible to every module, because the module graph is checked at compile time rather than enforced at run time. Types supplied this way are marked `@Provided` so the compiler knows they exist.
- Java: `DynamicModule.create(PostgresModule.class, b -> { b.imports(...); b.provide(...); })`.

## Common mistakes

| Mistake | Result |
|---|---|
| a provider is in no module | build error: nothing provides it |
| a controller listed under `providers` | it is created but its routes are not registered: list it under `controllers` |
| importing a module only to reach one class, without exports | build error naming the missing export |
| two modules importing each other | build error: `Circular module import: A -> B -> A`. Extract the shared part into a third module, or mark one side `forwardImports = [...]` ([Circular dependency](/docs/fundamentals/circular-dependency)) |
| the same class provided by two modules | `DuplicateProviderException`: a class has exactly one owner |
''' + more(("Dynamic modules", "fundamentals/dynamic-modules"), ("Providers", "core/providers"), ("Circular dependency", "fundamentals/circular-dependency")))

page("concepts/middleware", "Middleware", "Code that runs for every request, before routing.", '''
**Middleware** is a function that sits in front of your routes. Every request passes through it on the way in, and every response on the way out. Use it for things that apply to *all* requests and have nothing to do with a particular endpoint: giving each request an id, logging, compression, CORS, security headers.

```mermaid
flowchart LR
  R[Request] --> M1[Middleware 1] --> M2[Middleware 2] --> RT[Routing, guards, handler]
  RT --> M2b[Middleware 2, after] --> M1b[Middleware 1, after] --> S[Response]
```

Middleware sees **every request**, including ones that match no route (404s) and CORS preflights. It decides whether to continue by calling `next(request)`, or stops the request by returning a response itself.

## Write one

```kotlin
class RequestId : Middleware {
    override suspend fun handle(request: HttpRequest, next: suspend (HttpRequest) -> HttpResponse): HttpResponse {
        val id = request.header("x-request-id") ?: UUID.randomUUID().toString()
        return next(request).withHeader("x-request-id", id)            // continue, then add a header to the response
    }
}

app.http(NettyHttpAdapter(8080)) {
    useMiddleware(RequestId())                                          // every route
    useMiddleware(AuditLog::class, forRoutes = listOf("/api/**"), exclude = listOf("/api/health"))   // only some routes; created by the container
}
```

Three things a middleware can do:

```kotlin
// 1. pass information to the rest of the pipeline (guards and handlers read it from request.attributes)
request.attributes["tenant"] = tenantOf(request)
return next(request)

// 2. change the response afterwards
return next(request).withHeader("cache-control", "no-store")

// 3. answer by itself and stop (a maintenance page, a block list, a cache hit)
if (request.path.startsWith("/admin") && request.remoteAddress !in allowed) return HttpResponse(403)
```

## Choosing the routes

- `forRoutes` and `exclude` take paths with `*` (exactly one segment) and `**` (any depth): `"/api/**"` is everything under `/api`, `"/users/*"` is one level.
- `methods = listOf(HttpMethod.POST)` limits by HTTP method.
- Order matters: middleware runs **in the order you register it**, the first one outermost.

## Built in

Common needs are one-liners (each is middleware underneath):

| Helper | Does |
|---|---|
| `enableCors(...)` | CORS headers and preflight answers |
| `useCompression()` | gzip large responses |
| `useSecurityHeaders { }` | the usual security headers |
| `useSession { }` / `useCsrf { }` | sessions and CSRF protection |
| `serveStatic(prefix, dir)` | files from a directory |
| `useRequestContext { }` | values that follow the request ([Async local storage](/docs/recipes/async-local-storage)) |
| `useMetrics()`, `useTracing(...)` | measure and trace every request |

A middleware that never blocks can be declared `nonBlocking = true`, so [`@NonBlocking` routes](/docs/http/http-adapters) can stay on the I/O thread.

## Middleware, guard, interceptor: which one?

| | Middleware | Guard | Interceptor |
|---|---|---|---|
| runs | first, before routing | after routing | around the handler |
| knows the route and its annotations | **no** | yes | yes |
| sees the handler's result | the final response | no | yes, the returned object |
| typical use | request id, CORS, compression, logging | may this caller do this? | timing, caching, mapping results |

Rule of thumb: if it must also work for a URL that does not exist, or has nothing to do with *what* the endpoint does, use middleware. If it depends on the endpoint (`@Roles("admin")`), use a [guard](/docs/concepts/guards).

## Testing

A middleware is a plain class: call `handle(request) { HttpResponse(200) }` with a fake `next` and assert the response, or start a test server with `Testing.createModule` and call it for real.
''' + more(("The request pipeline", "faq/request-lifecycle"), ("Guards", "concepts/guards"), ("Interceptors", "concepts/interceptors")))

page("concepts/guards", "Guards", "Decide whether a caller may use an endpoint.", '''
A **guard** answers one question about a request: **"may this caller use this endpoint?"** It runs after the route is found and before anything else touches the request (before interceptors, pipes and your code). If the answer is no, your handler never runs.

```mermaid
flowchart LR
  R[Request] --> G{Guard}
  G -->|"true"| I[Interceptors, pipes, handler]
  G -->|"throws UnauthorizedException"| E401[401 Unauthorized]
  G -->|"throws ForbiddenException or returns false"| E403[403 Forbidden]
```

## Write one

```kotlin
@Injectable
class ApiKeyGuard(private val keys: KeyService) : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        if (ctx.annotation<Public>() != null) return true                          // an endpoint marked @Public is open
        val key = ctx.request.header("x-api-key") ?: throw UnauthorizedException("Missing API key")
        ctx.principal = keys.principalFor(key) ?: throw UnauthorizedException("Unknown API key")
        return true
    }
}
```

- **401 Unauthorized** means *"I do not know who you are"*: throw `UnauthorizedException`.
- **403 Forbidden** means *"I know who you are, and you may not"*: throw `ForbiddenException`, or return `false`.
- A guard is a normal provider: it can take services in its constructor (here `KeyService`), and it can read the request.

## Attach it

```kotlin
@Controller("/reports") @UseGuards(ApiKeyGuard::class)          // every route of the controller
class ReportsController {
    @Get fun all() = ...                                          // needs the API key
    @Get("/{id}") @UseGuards(AdminGuard::class) fun one(@PathParam id: String) = ...      // and this one also AdminGuard
}

app.http(adapter) { useGuards(ApiKeyGuard::class) }              // every route of the application
```

Guards stack: global ones run first, then the controller's, then the handler's, and **all must allow**.

## Pass information on: the principal

When a guard has worked out *who* the caller is, store it: `ctx.principal = ...`. Later guards, the handler and filters can use it. A handler gets it by declaring a parameter of the principal type:

```kotlin
@Get("/me") fun me(user: JwtPrincipal): Profile = profiles.of(user.id)         // the caller, set by a guard
```

## One guard, many routes: reading annotations

A guard sees the annotations of the handler and its controller, so one guard can implement a whole policy:

```kotlin
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS) annotation class Public

@Controller("/shop") @UseGuards(ApiKeyGuard::class)
class ShopController {
    @Public @Get("/catalog") fun catalog() = ...        // the guard returns true for this one
    @Get("/orders") fun orders() = ...                  // needs a key
}
```

`ctx.annotation<T>()` finds an annotation on the handler first, then the controller; `ctx.handlerMetadata` and `ctx.classMetadata` list them all.

## Ready-made guards

| Guard | For |
|---|---|
| `@Authenticated` | the caller must be signed in ([Authentication](/docs/security/authentication)) |
| `@Role` / `@Roles("admin")` | the caller must have a role ([Authorization](/docs/security/authorization)) |
| `ThrottlerGuard` | rate limiting ([Rate limiting](/docs/security/rate-limiting)) |
| `WebhookGuard` | verify a signed incoming webhook ([Webhooks](/docs/http/webhooks)) |

Guards run on [WebSocket](/docs/websockets/guards), [microservice](/docs/microservices/guards) and gRPC handlers too, so one policy covers every way into your application.

## Guard or middleware?

A guard knows **which endpoint** is being called and its annotations, so it is the right place for permission rules. Middleware does not know the route: use it for request-wide things like CORS or request ids ([Middleware](/docs/concepts/middleware)).

## Good practice

- **Fail closed.** If a guard cannot decide (a database error), it should refuse, not allow.
- Do **authentication** (who are you?) in one guard and **authorization** (may you?) in another or via `@Roles`; keep each small.
- Never rely on hiding an endpoint: guard it.
- Test a guard by calling `canActivate` with a fake context, and test the endpoint end to end with `TestServer` including the refused cases (401 and 403).
''' + more(("Custom decorators", "core/decorators"), ("Execution context", "fundamentals/execution-context"), ("Authorization", "security/authorization")))

page("concepts/interceptors", "Interceptors", "Wrap a handler: run code before and after, change the result, or answer from a cache.", '''
An **interceptor** wraps the call to your handler, like a sleeve around it. It can do something **before**, call `next.handle()` to run the handler, and then do something **after** with the result. It can also decide **not** to call the handler at all (answer from a cache) or change what comes back.

```mermaid
sequenceDiagram
  participant C as Caller
  participant I as Interceptor
  participant H as Handler
  C->>I: request (after guards)
  I->>I: before: start a timer
  I->>H: next.handle()
  H-->>I: result
  I->>I: after: log the time, wrap the result
  I-->>C: result
```

It is the NestJS interceptor in plain Kotlin: no `Observable`, no operators.

## Write one

```kotlin
@Injectable
class TimingInterceptor : Interceptor {
    private val log = Logger("Timing")

    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? {
        val started = System.nanoTime()
        try { return next.handle() }                                                       // call the handler
        finally { log.log("${ctx.request.method} ${ctx.request.path} took ${(System.nanoTime() - started) / 1_000_000} ms") }
    }
}

@Controller("/orders") @UseInterceptors(TimingInterceptor::class)
class OrdersController { ... }
```

## Four things interceptors are good at

**1. Timing and logging** (above).

**2. Changing the result** (every response in the same envelope):

```kotlin
@Injectable class Envelope : Interceptor {
    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? =
        mapOf("data" to next.handle(), "servedAt" to Instant.now().toString())
}
```

**3. Answering without the handler** (a cache):

```kotlin
override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? {
    val key = ctx.request.path
    cache[key]?.let { return it }                 // hit: the handler never runs
    return next.handle().also { cache[key] = it } // miss: run it and remember
}
```

**4. Converting errors or adding a safety net** (a timeout, a retry): `try { next.handle() } catch (e: Exception) { ... }`.

## Built in

| Interceptor | What it does |
|---|---|
| `LoggingInterceptor` | logs method, path, status and time |
| `TimeoutInterceptor(millis)` | answers `408` if the handler takes longer (one shared timer for all requests) |
| `CacheInterceptor` | answers `GET`s from the cache ([Caching](/docs/platform/cache)) |
| `ClassSerializerInterceptor` | applies `@Exclude`, `@Expose`, `@Transform` ([Serialization](/docs/application/serialization)) |

## Attach and order

```kotlin
@UseInterceptors(A::class, B::class)        // on a controller or a handler
app.http(adapter) { useInterceptors(Timing::class) }      // every route
```

The first one listed is the **outermost**: it runs first on the way in and last on the way out. Global interceptors wrap controller ones, which wrap handler ones.

To make your own annotation apply an interceptor (`@Cached(ttl = 60)`), use `@Intercepted`: see [Custom decorators](/docs/core/decorators).

## Interceptor, middleware or guard?

An interceptor knows the **route and its annotations** and sees **the handler's result** (an object, before it becomes JSON), which middleware does not. It runs **after** guards, so it only sees allowed requests. Use a guard to refuse, an interceptor to measure or reshape.

## Testing

Call `intercept(ctx) { fakeCallHandler }` with a handler that returns a known value and assert what the interceptor returns; or call the endpoint with `TestServer` and check the final response.
''' + more(("The request pipeline", "faq/request-lifecycle"), ("Custom decorators", "core/decorators"), ("Guards", "concepts/guards")))

page("concepts/pipes", "Pipes", "Convert and check each value before your handler sees it.", '''
A **pipe** works on one **argument** of your handler, after the value has been taken from the request (a path variable, a query parameter, the body). It can **change** the value (trim a string) or **reject** it (throw a `BadRequestException`, which becomes a 400 response). Your handler only ever sees valid, converted values.

```mermaid
flowchart LR
  A["?limit=abc"] --> B[Bind to Int] --> P{Pipes} -->|ok| H[Handler gets limit = 10]
  P -->|"throws BadRequestException"| E[400 Bad Request]
```

## What Kest already does for you

Most of what NestJS needs `ParseIntPipe`, `ParseUUIDPipe` and `DefaultValuePipe` for is done by the **parameter's type**:

```kotlin
@Get("/{id}") fun get(@PathParam id: UUID, @QueryParam limit: Int?, @QueryParam(defaultValue = "1") page: Int) = ...
```

- `id: UUID`: anything that is not a UUID is a 400 with a message, before your code runs.
- `limit: Int?`: optional; `?limit=abc` is a 400.
- `defaultValue = "1"`: used when the parameter is missing.

And `ValidationPipe` checks the **annotations** on request classes (`@Email`, `@Size`...): see [Validation](/docs/http/validation).

## Write your own

A pipe receives the value and **metadata**: the kind (`BODY`, `QUERY`, `PARAM`, `HEADER`, `COOKIE`), the parameter name, its type and validation groups.

```kotlin
@Injectable
class TrimPipe : Pipe {
    override fun transform(value: Any?, meta: ArgumentMetadata): Any? =
        if (meta.kind == ParamKind.QUERY && value is String) value.trim() else value        // change the value
}

@Injectable
class SlugPipe : Pipe {
    override fun transform(value: Any?, meta: ArgumentMetadata): Any? {
        if (meta.name != "slug") return value                                                // only the parameter called slug
        val s = value as String
        if (!Regex("[a-z0-9-]+").matches(s)) throw BadRequestException("slug must be lowercase letters, digits and dashes")   // reject
        return s
    }
}
```

## Use them

```kotlin
app.http(adapter) { usePipes(TrimPipe::class, ValidationPipe::class) }                  // every parameter of every route, in this order
@UsePipes(SlugPipe::class) @Get("/pages/{slug}") fun page(@PathParam slug: String) = ...     // one handler or controller
@Post fun create(@Body @UsePipes(SlugPipe::class) dto: CreateDto) = ...                // one parameter
```

Global pipes run first, then the controller's, then the handler's. Generate a skeleton with `kest g pipe trim`.

## Pipe, guard or validation annotation?

| Need | Use |
|---|---|
| "is this field an email, 3 to 50 characters?" | validation annotations on the request class |
| "convert this string into something else" or "clean it" | a pipe |
| "may this user do this at all?" | a [guard](/docs/concepts/guards) |

## Testing

Call `transform(value, meta)` directly with a test `ArgumentMetadata` and assert the result or the exception. Because a pipe is a plain class with no request in it, it is the easiest part to test.
''' + more(("Validation", "http/validation"), ("The request pipeline", "faq/request-lifecycle")))
