from gen_pages_lib import *

# ------------------------------------------------------------------ file storage
page("application/file-storage", "File storage", "Save and read files on disk or in S3, with one API.", '''
`StorageService` stores files by **key** (a path-like name such as `avatars/42.png`). The code stays the same whether the files live on a laptop disk, in memory (tests) or in an S3 bucket: only the driver in the module changes.

```kotlin
Kest.run<AppModule> {
    import(StorageModule.forRoot {
        driver = if (System.getenv("ENV") == "production")
            S3Storage(endpoint = "https://s3.eu-west-1.amazonaws.com", region = "eu-west-1", bucket = "shop-files",
                      accessKey = System.getenv("S3_KEY"), secretKey = System.getenv("S3_SECRET"), pathStyle = false)
        else LocalStorage(Path.of("uploads"))
    })
}
```

```kotlin
@Controller("/avatars")
class AvatarController(private val storage: StorageService) {
    @Post("/{id}") fun upload(@Param("id") id: String, @FormFile("file") file: UploadedFile): Map<String, Any?> {
        storage.put("avatars/$id.png", file.bytes, file.contentType)
        return mapOf("url" to storage.signedUrl("avatars/$id.png"))              // S3: a link that works for 15 minutes; local disk: null
    }
    @Get("/{id}") fun download(@Param("id") id: String): StreamableFile {
        val file = storage.get("avatars/$id.png") ?: throw NotFoundException()
        return StreamableFile(file.stream, file.info.contentType ?: "application/octet-stream")       // streamed, not read into memory
    }
}
```

| Method | What it does |
|---|---|
| `put(key, bytes or stream, contentType?)` | writes (or replaces) the file |
| `get(key)` | a `StoredObject` (info + stream), or `null` when it does not exist |
| `head(key)` / `exists(key)` | size, content type and last-modified without reading the file |
| `delete(key)` | `true` if something was deleted |
| `list(prefix, limit)` | file infos below a prefix |
| `signedUrl(key, expires)` | a temporary download link (S3 drivers); `null` when the driver has none |

## Drivers

| Driver | Use it for |
|---|---|
| `LocalStorage(path)` | development and single-server apps. A key can never escape the directory; writes are atomic (temporary file, then move). |
| `InMemoryStorage()` | tests |
| `S3Storage(...)` | AWS S3 and anything that speaks the S3 API: MinIO, Cloudflare R2, DigitalOcean Spaces, Backblaze B2, Google Cloud Storage's S3-compatible endpoint. `pathStyle = true` for MinIO-style `host/bucket/key` URLs. |

To add another backend implement `StorageDriver` (`put`, `get`, `delete`, `head`, `list`).

Keys are checked: empty keys, keys longer than 1024 characters, a leading `/`, and `..` segments are refused with a `StorageException`.

## What is verified

The local and in-memory drivers and the request signing (AWS Signature Version 4, checked against AWS's published test vectors and a fake S3 server) have automated tests. **The S3 driver has not yet been run against a real S3 or MinIO server**: do a first upload and download against your bucket before relying on it. Uploads are held in memory (`put` takes a whole byte array), so very large files need a streaming driver, which is not built.
''' + more(("File upload and streaming", "http/files-streaming"), ("Configuration", "core/configuration")))

# ------------------------------------------------------------------ commander
page("recipes/commander", "Commander", "Command-line jobs that use your services: the @Command annotation, arguments, exit codes and help.", r'''
A **command** is a class marked `@Command`. It is declared like a controller (listed under `controllers` in a module, with no `@Injectable`), so it gets the same dependency injection as the rest of the application. It can use your services and repositories. Commands suit jobs that run and exit: seed a database, send a report, rotate keys.

```kotlin
@Command("greet", "Says hello", aliases = ["hi"])
class GreetCommand(private val greeter: Greeter) : CommandRunner {
    override fun run(args: CommandArgs): Int {
        println(greeter.hello(args.positional.firstOrNull() ?: "world", shout = args.flag("shout")))
        return 0                                  // the exit code
    }
}

@Module(providers = [Greeter::class], controllers = [GreetCommand::class]) class AppModule

fun main(argv: Array<String>) {
    val app = Kest.create<AppModule>()
    exitProcess(app.runCommand(argv, program = "shop"))
}
```

```
$ shop greet Ann --shout
HELLO, ANN!
$ shop hi Ann                # an alias
$ shop help                  # lists every command
$ shop greet --help          # one command
```

## Arguments

`CommandArgs` reads the words after the command name:

| Written | Means |
|---|---|
| `--name=value` | the option `name` with the value `value` |
| `--name value` | the option `name`, when the next word does not start with `-` |
| `--flag` | the option `flag` with the value `true`, when no value follows it |
| `-f` | the option `f`, the same as `--f` |
| `-abc` | three options: `a`, `b` and `c` |
| `--` | ends the options. Everything after it is a plain word, even if it starts with `-` |
| any other word | a positional word |

**A short option never takes a value.** `-o out.txt` makes `out.txt` a positional word. Write `--out out.txt` or `--out=out.txt` instead.

| Call | Returns |
|---|---|
| `args.positional` | the words that are not options, in order |
| `args.flag("shout")` | `true` when the option is given and its value is not `false`. `--shout=false` gives `false` |
| `args.option("to")` | the value, or `null` when it is not given |
| `args.option("to", "default")` | the value, or `"default"` when it is not given |
| `args.int("limit")` | the whole number, or `null` when not given. A value that is not a number is a command error: `--limit must be a whole number, was 'x'` |
| `args.required("token")` | the value. When it is missing the command fails with `--token is required` |

## Exit codes and error output

| What happens | Output | Exit code |
|---|---|---|
| the command returns `n` | nothing extra | `n` |
| a `CommandException` is thrown (by `required`, `int`, or your own `throw CommandException("...")`) | its message on stderr | `2` |
| any other exception is thrown | `greet failed: <message>` on stderr | `1` |
| no command is given | the command list on stderr | `2` |
| `help`, `--help` or `-h` | the command list on stdout | `0` |
| the command name is unknown | `Unknown command 'x'.`, then the list on stderr | `2` |
| `<command> --help` or `-h` | the command's name and description on stdout | `0` |

The list looks like this:

```
Usage: shop <command> [options]

Commands:
  greet (hi)              Says hello

Run 'shop greet --help' for a command.
```

## Dependencies and the container

`Kest.create<AppModule>()` builds the container without starting an HTTP server, so a command starts quickly. Use the same `AppModule` for the server and the commands, or a smaller module for a worker that only needs some of the providers.

## Testing a command

`Commander` takes its output streams, so a test can capture what a command prints without starting a process:

```kotlin
val out = ByteArrayOutputStream()
val code = Commander(app, PrintStream(out), PrintStream(ByteArrayOutputStream()), program = "shop").run(listOf("greet", "Ann"))
assertEquals(0, code)
assertEquals("Hello, Ann\n", out.toString())
```

## Good practice

- Return an exit code. A non-zero code tells a script or CI job that the work failed.
- Throw `CommandException` for a mistake the user made, and let other exceptions carry the real error.
- Keep a command thin: parse arguments, call a service, print the result. The service is what you test.
''' + more(("First steps", "getting-started"), ("Standalone applications", "fundamentals/standalone-applications"), ("REPL", "recipes/repl"), ("CLI scripts", "cli/scripts")))

# ------------------------------------------------------------------ router module
page("recipes/router-module", "Router module", "Serve a module's controllers under a path, nested, without changing the controllers.", r'''
`routeModule` serves every controller of a module below a path. The controllers do not change. Mount it on the server:

```kotlin
app.http(adapter) {
    setGlobalPrefix("api")
    routeModule(DashboardModule::class, "/dashboard") {          // nested modules add their paths together
        routeModule(UsersModule::class, "/users")
    }
}
```

With `UsersController` at `@Controller("/list")`, the route is `GET /api/dashboard/users/list`. The global prefix comes first, then the module paths, then the controller's own path.

## Why use it

Two modules can use the same controller paths, because they are mounted at different paths. `AdminModule` and `PublicModule` can each have `@Controller("/items")`, mounted under `/admin` and `/public`. A public site and an admin area can share one application without renaming anything.

## Rules

- **A module is mounted once.** The path is stored per module class, so a second `routeModule` for the same module replaces the first. To serve a module under two paths, you need two module classes.
- **Nested paths add up.** `routeModule(UsersModule::class, "/users")` inside `routeModule(AdminModule::class, "/admin")` serves at `/admin/users`.
- **Duplicate routes are refused.** At build time, two controllers in one module with the same route fail the build. At start-up, two routes with the same method and path anywhere in the application fail with `Duplicate route: GET /x`. Mounting two modules at the same path makes their routes collide at start-up.

## Where the path shows

Everything that describes your routes shows the **served** path, with the global prefix and the module path included: the API reference (`useDocs`), the devtools route list, and error messages.

## Read more

- [Controllers](/docs/http/controllers)
- [Versioning](/docs/http/versioning)
- [Global path prefix](/docs/faq/global-path-prefix)
''' + more(("Controllers", "http/controllers"), ("Versioning", "http/versioning"), ("Global path prefix", "faq/global-path-prefix")))

# ------------------------------------------------------------------ async local storage
page("recipes/async-local-storage", "Async local storage", "Values that follow a request without being passed around.", '''
In Node the `AsyncLocalStorage` class carries a request id or the current tenant through every function the request touches. Kest has `RequestContext` for the same job:

```kotlin
app.http(adapter) {
    useRequestContext { request -> mapOf("requestId" to (request.header("x-request-id") ?: UUID.randomUUID().toString())) }
}

@Injectable class Audit {
    fun log(msg: String) = println("[${RequestContext["requestId"]}] $msg")      // deep in a service, no parameter needed
}
```

- `RequestContext["key"]` reads, `RequestContext["key"] = value` writes (inside a request).
- Values live as long as the request and are visible to threads it starts (it uses an inheritable thread-local), including the virtual threads Kest handlers run on.
- Requests never see each other's values.
- Outside a request (a scheduled job, a command) the context is empty: open one with `RequestContext.run(mapOf("job" to "nightly")) { ... }`.
- `RequestContext.snapshot()` copies everything, for passing to a thread pool that does not inherit.

For per-request **objects** (not just values) use request-scoped providers instead: they are built once per request and injected like any other provider.
''' + more(("Injection scopes", "fundamentals/injection-scopes"), ("Middleware", "concepts/middleware")))

# ------------------------------------------------------------------ serverless
page("recipes/serverless", "Serverless", "Run the HTTP application behind AWS Lambda.", '''
`ServerlessHttp` answers API Gateway and Lambda function URL events with your whole HTTP pipeline (middleware, guards, pipes, validation, filters), with no socket:

```kotlin
class Handler : RequestStreamHandler {
    override fun handleRequest(input: InputStream, output: OutputStream, context: Context) =
        output.write(app.handle(input.readBytes().decodeToString()).encodeToByteArray())

    companion object {
        val app = ServerlessHttp(Kest.create<AppModule>()) { enableCors(); usePipes(ValidationPipe::class) }     // once per Lambda container
    }
}
```

Supported events: API Gateway REST API (v1), HTTP API (v2) and function URLs. Query strings, headers, cookies, base64 bodies and `Set-Cookie` are mapped both ways. Binary and compressed responses come back base64-encoded.

**Honest limits**

- WebSockets, Server-Sent Events and other streaming responses do not work (a streamed body is collected and returned whole).
- A JVM cold start takes hundreds of milliseconds to seconds. Compile-time wiring avoids classpath scanning, which helps, but use **SnapStart** or provisioned concurrency for latency-sensitive functions. A GraalVM native image has not been tried.
- It has been tested with Kest's own event fixtures, not deployed to a real Lambda.
''' + more(("HTTP adapters", "http/http-adapters"), ("Going to production", "reference/production")))

# ------------------------------------------------------------------ REPL
page("recipes/repl", "REPL", "An interactive console on the running container: call a service method without writing a request or a test.", r'''
`Repl` is an interactive console on the container. It lets you call a service method, or inspect a provider, without writing a request or a test.

```kotlin
fun main(args: Array<String>) {
    val app = Kest.create<AppModule>()
    Repl(app).run()                            // reads commands from the keyboard until you type exit
}
```

```
Kest REPL. Type help.
> providers
OrderService
UserService
> call UserService.find ["42"]
User(id=42, name=Ann)
> call OrderService.total [42, "EUR"]
129
> get UserService
UserService@3b9a45b3
> exit
```

## Commands

| Command | What it does |
|---|---|
| `help` | a one-line summary of the commands |
| `providers` | the provider class names, sorted, one per line |
| `get <Type>` | the provider instance, printed with its `toString` |
| `call <Type>.<method> [arguments]` | calls the method. The arguments are a JSON array |
| `exit` or `quit` | leaves the console |

Results print as follows: `null` prints `null`, a method that returns nothing prints `ok`, a `String` prints in quotes, and anything else prints its `toString`.

## Arguments

The arguments of `call` are a JSON array, such as `["42", 3]`. Each value is converted to the parameter's type:

- numbers become `Int`, `Long`, `Double`, `Float` or `Short` when the parameter asks for one;
- an enum parameter takes the constant's name, in any case;
- any other parameter gets the JSON value as it is, so a string parameter takes `"42"` and a number parameter takes `42`. A mismatch prints `error: ...`.

## How methods are found

`call` uses the first method with that name and that number of arguments. Overloads with the same count are not told apart. `suspend` functions are skipped, because the console cannot await them. If a method throws, the console prints `threw <exception>` and carries on. A missing provider or method prints a message such as `No provider 'X'. Type providers to list them.`

## Running it without a keyboard

`Repl` takes its input and output streams, so a test or a script can drive it:

```kotlin
val out = ByteArrayOutputStream()
Repl(app, "call UserService.count\nexit\n".byteInputStream(), PrintStream(out)).run()
```

## Good practice

- Run it from a local `main` for development. Do not start it from a server's `main` in production: anyone who can type into that process can call your services.
- Keep the methods you want to try public and simple (a query with a few arguments). Complex objects are hard to type as JSON.
''' + more(("Commander", "recipes/commander"), ("Testing", "platform/testing")))

# ------------------------------------------------------------------ hot reload
page("recipes/hot-reload", "Hot reload", "Restart the application on every change while you develop, with kest dev or Gradle's continuous build.", r'''
While you develop, you want to see a change without stopping and starting the application by hand. `kest dev` does that. It runs Gradle's continuous build, which watches the sources and restarts the application when they change.

```
kest dev                       # ./gradlew -t run --console=plain
kest dev --project orders      # in a workspace: ./gradlew -t :orders:run --console=plain
kest dev --dry-run             # prints the command instead of running it
```

Stop it with Ctrl+C.

## What happens on a change

Gradle notices the change, rebuilds what it needs, and restarts the application. The wiring is generated at compile time, so a restart means a build plus a start. Expect a few seconds, longer for a large project.

**There is no in-process class reloading.** Each restart is a new process, so anything held in memory is lost: an in-memory session, a cache, a counter. Keep development data in the database or in files, so it survives a restart.

## Tests

Gradle's continuous build works for tests too. Run `./gradlew -t test` to re-run the tests on each change. `kest test` runs them once.

## Good practice

- Keep the build fast. A warm Gradle daemon makes each restart quicker, so do not switch it off during development.
- Use `--console=plain` in logs or CI. `kest dev` passes it already, because the rich console redraws the output.
''' + more(("CLI scripts", "cli/scripts"), ("First steps", "getting-started"), ("Workspaces", "cli/workspaces")))

# ------------------------------------------------------------------ cli scripts / workspaces
page("cli/scripts", "Scripts", "Short commands for build, run and test.", '''
The `kest` command line tool has short names for the Gradle tasks of your project. Run it as `./gradlew kest --args="..."` (the generated build has the task), or install it as a command.

| Command | Runs |
|---|---|
| `kest build` | `./gradlew build` |
| `kest start` | `./gradlew run` |
| `kest dev` | `./gradlew -t run`: restarts the app when sources change ([Hot reload](/docs/recipes/hot-reload)) |
| `kest test` | `./gradlew test` |
| `kest check` / `kest clean` | `./gradlew check` / `clean` |
| `kest run <task> [args]` | any Gradle task: `kest run migrationRun`, `kest run migrationGenerate -Pname=add_phone` |

`--project <name>` picks one subproject of a workspace (`:name:task`). `--dry-run` prints the command without running it. The project wrapper (`./gradlew`) is used when it exists, otherwise `gradle`.
''' + more(("Workspaces", "cli/workspaces"), ("Usage", "cli/usage")))

page("cli/workspaces", "Workspaces", "Several apps and libraries in one repository.", '''
A Kest workspace is a **Gradle multi-project build**: one `settings.gradle.kts`, one folder per application or library.

```
shop/
  settings.gradle.kts          include(":api", ":worker", ":libs:billing")
  api/        build.gradle.kts   an HTTP application
  worker/     build.gradle.kts   queue workers and schedules, no HTTP
  libs/billing/                  a library used by both
```

```
kest build                     # everything
kest dev --project api         # one app
kest test --project libs:billing
kest g library billing         # a new library project ([Libraries](/docs/cli/libraries))
```

A library is a normal Gradle project with its own `@Module`; an app imports it. The same dependency graph that Gradle builds is the one Kest's modules follow.
''' + more(("Libraries", "cli/libraries"), ("Scripts", "cli/scripts")))

# ------------------------------------------------------------------ OpenAPI security
page("openapi/security", "Security", "Describe how clients authenticate.", '''
Mark endpoints as secured, and declare **how** clients authenticate when you turn the docs on. The schemes appear under `components.securitySchemes` in `/docs/openapi.json`, and every secured operation lists them as alternatives: any one is enough. Postman, Swagger UI and code generators read this and offer the right sign-in.

The docs only **describe** authentication. The guard that checks the token is yours: see [Authentication](/docs/security/authentication).

## Declare the schemes

```kotlin
app.http(adapter) {
    useDocs {
        title = "Shop API"
        security {
            bearer()                                                   // Authorization: Bearer <JWT>
            apiKey("X-API-Key", name = "partnerKey")                   // a key in a header
            basic()                                                    // Authorization: Basic ...
            oauth2("https://idp.example/authorize", "https://idp.example/token", mapOf("read" to "Read data"))
            openIdConnect("https://idp.example/.well-known/openid-configuration")
        }
    }
}
```

Each scheme is stored under its `name`. The defaults are `bearerAuth`, `basicAuth`, `apiKey`, `oauth2` and `openId`, so give a second `apiKey(...)` its own `name`, or it replaces the first.

With no `security { }` block, a bearer token is assumed.

## What the document contains

`bearer()` becomes:

```json
"bearerAuth": { "type": "http", "scheme": "bearer", "bearerFormat": "JWT" }
```

`apiKey("X-API-Key", name = "partnerKey")` becomes:

```json
"partnerKey": { "type": "apiKey", "name": "X-API-Key", "in": "header" }
```

## Secure an endpoint

Mark it with `@ApiBearerAuth`. `@Role` and `@Roles` mark it as secured too:

```kotlin
@Controller("/orders")
class OrdersController {
    @Get fun mine(): List<Order> = ...                                 // open in the docs: no token listed

    @ApiBearerAuth @Get("/{id}")
    fun one(@Param("id") id: Long): Order = ...                        // secured

    @Roles("CUSTOMER", "ADMIN") @Get("/mine/summary")
    fun summary(): Summary = ...                                       // secured: @Roles implies it
}
```

A secured operation lists every declared scheme as an alternative:

```json
"security": [ { "bearerAuth": [] }, { "partnerKey": [] }, { "basicAuth": [] } ]
```

An open operation has no `security` key at all.

## Calling a secured endpoint

```bash
curl -H "Authorization: Bearer $TOKEN" https://shop.example/orders/1042
curl -H "X-API-Key: $PARTNER_KEY"      https://shop.example/orders/1042
```

The built-in reference site's **Authorize** button sends a bearer token. The other schemes are described in the export, but the sandbox does not send them yet.

## Test it

`examples/platform-tests/src/test/kotlin/plat/OpenApiSecurityTest.kt` declares every scheme, then checks that each one appears in the export and that a secured endpoint lists all of them.
''' + more(("Decorators", "openapi/decorators"), ("Authentication", "security/authentication")))

# ------------------------------------------------------------------ Drizzle / MikroORM
page("data/drizzle", "Drizzle", "A typed query builder, checked by the compiler.", '''
Drizzle is a TypeScript query builder. The Kotlin equivalent is a **typed query DSL** over your entities: conditions use property references, so a typo or a wrong type is a compile error, and values are always bound as parameters (never concatenated into SQL).

<Callout type="note" title="For Kotlin, the DSL-typed implementation is Ktorm">
[Ktorm](/docs/data/ktorm) is the typed SQL DSL for Kotlin tables: the same idea as Drizzle, with tables as Kotlin objects and queries checked by the compiler. Drizzle stays in these docs for TypeScript projects. To use Ktorm in Kest, go to the [Ktorm](/docs/data/ktorm) section of the docs, which shows the setup, relations, transactions, pagination, migrations and Java usage.
</Callout>

```kotlin
import io.kest.orm.*

val rows = orders.query {
    where((Order::status eq "open") and (Order::total gt 100L) and (Order::sku startsWith "A-"))
    orderBy(Order::createdAt.desc())
    limit(50)
}
val first = orders.queryOne { where(Order::email eq email) }
val open  = orders.queryCount { where(Order::status eq "open") }
val page  = orders.queryPage(PageRequest.of(1, 20)) { where(Order::status eq "open") }       // Page<Order>
val slice = orders.querySlice(PageRequest.of(1, 20)) { where(Order::customerId within ids) } // Slice<Order>
```

| Operator | |
|---|---|
| `eq`, `ne`, `gt`, `ge`, `lt`, `le` | comparisons (`eq null` becomes `IS NULL`) |
| `like`, `contains`, `startsWith`, `endsWith` | text matching (wildcards in the input are escaped for `contains`/`startsWith`/`endsWith`) |
| `within`, `notWithin`, `between` | sets and ranges |
| `isNull()`, `isNotNull()` | |
| `and`, `or` | combine; use parentheses for grouping |

Works on PostgreSQL, MySQL and MongoDB with the same code.

**Not built:** joins and projections in the DSL (use relations, `@Query` or native SQL for those) and a schema-as-code definition: entities stay annotated Kotlin classes, from which the processor generates the mapping at build time.
''' + more(("TypeORM (ORM basics)", "data/orm"), ("Pagination", "data/pagination")))

page("data/mikroorm", "MikroORM", "Collect changes, then flush them together.", '''
MikroORM's `EntityManager` collects changes and writes them together on `flush()`. Kest has the same useful core as `UnitOfWork`:

```kotlin
val uow = UnitOfWork(transactionManagers.get("main"))
val order = uow.persist(orders, Order(customerId = id, total = 40))        // queued, nothing written yet
uow.persist(stock, stock.findById("A1")!!.copy(qty = 9))
uow.remove(carts, cart)
uow.flush()                                                              // runs everything in ONE transaction
order.get()                                                              // the saved order, with its generated id
```

- **All or nothing.** If one write fails, none is applied and the queue is kept so you can inspect it.
- **Identity map.** `uow.find(repo, id)` returns the same instance for the same id during the unit's life.
- Entities are immutable data classes, so there is **no automatic change detection**: you `persist` the changed copy (`copy(qty = 9)`).
- A unit is for one piece of work (a request) and is not thread-safe.

`@Transactional` still groups writes in a method; use `UnitOfWork` when the writes are decided across several calls.
''' + more(("Transactions", "data/transactions"), ("TypeORM (ORM basics)", "data/orm")))

# ------------------------------------------------------------------ AI
page("ai/overview", "Overview", "Call language models from your services, with tools and tests.", '''
The `ai` package gives your application a model, tool calling, embeddings and test doubles, without an extra SDK:

```kotlin
Kest.run<AppModule> {
    import(AiModule.forRoot {
        model = AnthropicModel(apiKey = System.getenv("ANTHROPIC_API_KEY"))                // or OpenAiCompatibleModel(...)
        embeddings = OpenAiEmbeddings(apiKey = System.getenv("OPENAI_API_KEY"))
    })
}

@Injectable class Support(private val ai: AiService) {
    fun answer(q: String): String = ai.chat(q, system = "You are a polite support agent.")
}
```

`AiService` gives you `chat(prompt, system)`, `agent(...)` (a model that can use your methods as tools) and `knowledgeBase()` (search by meaning).

| Page | |
|---|---|
| [Models](/docs/ai/models) | Anthropic, OpenAI-compatible (OpenAI, Ollama, vLLM, ...) and the `ChatModel` interface |
| [Tools](/docs/ai/tools) | `@AiTool`: let a model call your methods |
| [Agents](/docs/ai/agents) | the loop that runs tools until there is an answer, with limits |
| [Embeddings](/docs/ai/embeddings) | search by meaning |
| [Testing](/docs/ai/testing) | a fake model, so tests need no network |

Everything talks to the providers over plain HTTP. **Streaming responses are not built**: `chat` returns the whole reply.
''' + more(("MCP server", "mcp/overview")))

page("ai/models", "Models", "Anthropic, OpenAI-compatible providers, and your own.", '''
A model is anything that implements `ChatModel { fun chat(request: ChatRequest): ChatResponse }`.

```kotlin
AnthropicModel(apiKey = System.getenv("ANTHROPIC_API_KEY"), model = "claude-sonnet-5-5")
OpenAiCompatibleModel(apiKey = System.getenv("OPENAI_API_KEY"), model = "gpt-4o")                       // OpenAI
OpenAiCompatibleModel(apiKey = null, model = "llama3", baseUrl = "http://localhost:11434/v1") // Ollama, vLLM, LM Studio: anything with /chat/completions
```

```kotlin
val reply = model.chat(ChatRequest(
    messages = listOf(ChatMessage.user("Summarise this order in one line")),
    system = "Be brief.", maxTokens = 200, temperature = 0.2,
)).message.content
```

A response has the `message` (text, and `toolCalls` when the model wants a tool), a `stopReason` and `usage` (input and output tokens, for cost tracking). Provider errors (a bad key, a rate limit, an unreachable host) become an `AiException` with the HTTP status.

Bring another provider by implementing `ChatModel`: map `ChatRequest` to its API and its answer to `ChatResponse`.

**Verified** against fake provider servers in the test suite; not run against the live Anthropic or OpenAI APIs from the repository (needs your keys).
''' + more(("Tools", "ai/tools"), ("Testing", "ai/testing")))

page("ai/tools", "Tools", "Let a model call your methods.", '''
Mark a method with `@AiTool`. Its parameter names and types become the JSON schema the model sees; the return value goes back to the model as text (JSON for objects).

```kotlin
@Injectable
class OrderTools(private val orders: OrderRepository) {
    @AiTool("find_order", "Looks an order up by its id")
    fun find(id: String): Order? = orders.findById(id)

    @AiTool("cancel_order", "Cancels an open order")
    fun cancel(id: String, reason: String?): String = orders.cancel(id, reason)
}
```

- A **non-nullable** parameter is required; make a parameter nullable (`String?`) to make it optional. (Kotlin default values are not visible to the framework.)
- A tool that throws is reported to the model as an error, so it can correct itself (a wrong id, a missing argument).
- The same method can also be `@McpTool`, to serve it to outside assistants ([MCP](/docs/mcp/overview)).
- Add tools by hand: `registry.add("now", "Current time") { Instant.now().toString() }`.

**Safety:** what an agent can do is exactly the tools you give it. Do not give a model a tool you would not give an anonymous caller, and put destructive tools behind a confirmation step in your own code.
''' + more(("Agents", "ai/agents"), ("MCP primitives", "mcp/primitives")))

page("ai/agents", "Agents", "A model that uses tools until it has an answer.", '''
An `Agent` asks the model, runs the tools it asks for, shows it the results and asks again, until the model answers without asking for a tool.

```kotlin
val agent = ai.agent(system = "You help customers with their orders.", maxSteps = 6)
val result = agent.run("Where is order 1042?")

result.text            // the final answer
result.steps           // each step: what the model said, which tools it called, what they returned
result.usage           // tokens used in total
result.stoppedBy       // why it stopped: the model answered, or the step limit
```

Continue a conversation with `agent.run("And order 1043?", history = result.messages)`.

**Limits matter.** `maxSteps` stops a model that loops; `maxToolCallsPerStep` (default 8) stops one that asks for hundreds of calls at once; `maxTokens` caps each reply. The loop is synchronous and runs in the caller's thread; for long jobs run it from a queue or a [workflow](/docs/reliability/durable-workflows).

There is no memory beyond the `history` you pass in, and no streaming.
''' + more(("Tools", "ai/tools"), ("Workflows", "reliability/durable-workflows")))

page("ai/embeddings", "Embeddings", "Find texts by meaning.", '''
An embedding turns text into a list of numbers so that texts with similar meaning are close together. `KnowledgeBase` stores texts with their embeddings and searches them:

```kotlin
val kb = ai.knowledgeBase()                           // needs AiModule.forRoot { embeddings = ... }
kb.add("refunds", "Refunds are paid back within 5 working days.", metadata = mapOf("lang" to "en"))
kb.addAll(mapOf("shipping" to "Orders ship within 24 hours.", "returns" to "You can return items within 30 days."))

val hits = kb.search("how long do refunds take?", k = 3) { it["lang"] == "en" }
hits.first().text        // "Refunds are paid back within 5 working days."
hits.first().score       // cosine similarity, 0..1
```

To answer questions from your own documents (RAG): search, then put the best hits into the prompt:

```kotlin
val context = kb.search(question, 4).joinToString("\\n") { it.text }
ai.chat("Answer using only this:\\n$context\\n\\nQuestion: $question")
```

`InMemoryVectorStore` (the default) suits thousands to low hundreds of thousands of texts in one process and loses them on restart. For more, or to keep them, implement `VectorStore` over a vector database (`add`, `remove`, `search`, `size`). `OpenAiEmbeddings` works with OpenAI and any compatible server (set `baseUrl`); implement `EmbeddingModel` for others.
''' + more(("Models", "ai/models"), ("Agents", "ai/agents")))

page("ai/testing", "Testing", "Test AI code without a network or a bill.", '''
`FakeChatModel` returns replies you script and records every request it received:

```kotlin
val model = FakeChatModel.scripted(
    FakeChatModel.call("find_order", mapOf("id" to "1042")),            // first the "model" asks for a tool
    FakeChatModel.text("Order 1042 ships tomorrow."),                  // then it answers
)
val module = Testing.createModule<AppModule> { import(AiModule.forRoot { this.model = model }) }

val result = module.get<AiService>().agent().run("Where is order 1042?")
assertEquals("Order 1042 ships tomorrow.", result.text)
assertEquals(1, result.steps.first().toolCalls.size)               // the real @AiTool method ran
assertTrue("1042" in model.requests.last().messages.joinToString { it.content })     // the tool result reached the model
```

`FakeChatModel { request -> ... }` computes a reply from the request instead. This tests **your** code (the tools, the prompts, the loop's limits), not the quality of a real model's answers: check those with a small set of real calls outside the unit tests.
''' + more(("Tools", "ai/tools"), ("Testing", "platform/testing")))

# ------------------------------------------------------------------ MCP testing
page("mcp/testing", "Testing", "Test tools, resources and prompts without HTTP.", '''
`McpTestClient` calls the server in-process and shows what an AI client would see:

```kotlin
val module = Testing.createModule<AppModule> { import(McpModule.forRoot { name = "inventory" }) }
val mcp = McpTestClient(module.get<McpServer>())

assertTrue(mcp.tools().map { it["name"] }.contains("find_product"))
assertEquals("7", mcp.call("find_product", mapOf("sku" to "A1")).text)
assertTrue(mcp.call("explode").isError)                                   // a tool that throws reports an error to the model
assertTrue("B2" in mcp.read("inventory://low-stock"))
assertEquals("user" to "Plan a restock for tools.", mcp.prompt("restock_plan", mapOf("category" to "tools")).single())
assertFailsWith<McpServer.McpError> { mcp.call("no_such_tool") }          // a protocol error carries its JSON-RPC code
```

`request(method, params)` sends any JSON-RPC method and returns the `result`. To test the HTTP layer too (the bearer token, origin checks), post JSON-RPC to the mounted endpoint with `TestServer`.
''' + more(("Overview", "mcp/overview"), ("Testing", "platform/testing")))

# ------------------------------------------------------------------ observability
page("observability/overview", "Overview", "Know what your application is doing in production.", '''
Observability answers three questions: **what is happening** (metrics), **why** (traces and logs) and **what broke** (errors).

| Need | Use |
|---|---|
| Request rate, latency, errors, JVM health | [Metrics](/docs/platform/metrics) (Prometheus) and the [Dashboard](/docs/observability/dashboard) |
| Follow one request across services | [OpenTelemetry](/docs/platform/opentelemetry), [Distributed tracing](/docs/observability/distributed-tracing) |
| Unhandled exceptions | [Error monitoring](/docs/observability/error-monitoring) (Sentry or your own reporter) |
| Alerts | [Production rules](/docs/observability/production-rules) |
| Liveness and readiness for the orchestrator | [Health checks](/docs/platform/health) |
| Structure of the app | [Devtools](/docs/devtools/overview) |

Start with three lines: `useMetrics()`, `useHealth("/health") { ... }` and `SentryModule.forRoot { dsn = ... }`, then add tracing when you have more than one service. See [Choosing an APM](/docs/observability/choosing-an-apm) for backends.
''' + more(("Going to production", "reference/production")))

page("observability/sdk", "SDK", "Report errors and trace data from your code.", '''
Kest does not ship a vendor SDK of its own. It gives you the pieces, and you point them at the backend you use:

- **Errors:** inject `SentryReporter` and call `capture(exception, extra)` for errors you handle yourself; unhandled ones are reported automatically ([Error monitoring](/docs/observability/error-monitoring)). To send to another service, implement `ErrorReporter` and register it in `HttpOptions.reporters`.
- **Traces:** `@Traced("name")` and `tracing.span("name") { ... }` create spans exported over OTLP ([Manual instrumentation](/docs/observability/manual-instrumentation)).
- **Metrics:** `registry.counter(...)`, `gauge`, `histogram`, `@Timed` and `@Counted` ([Metrics](/docs/platform/metrics)).

This is deliberate: OpenTelemetry (traces, metrics) and Sentry's protocol are open standards that every major backend accepts, so there is nothing to lock you in and nothing extra to learn.
''' + more(("Error monitoring", "observability/error-monitoring"), ("Manual instrumentation", "observability/manual-instrumentation")))

page("observability/dashboard", "Dashboard", "A live page of request rates, errors and latency.", '''
```kotlin
app.http(adapter) {
    useMetrics()
    useMetricsDashboard(path = "/_dashboard", service = "shop-api")
}
```

Open `/_dashboard`: requests per second, the share of 5xx responses, p50/p95/p99 latency, requests in flight, and a table by route. The page reads your `/metrics` endpoint every three seconds and computes the rates in the browser, so it keeps no data of its own and costs the server nothing extra.

It is for a quick look at one instance: it shows the numbers since the last page load, not history, and it covers only the instance that answers. For history, alerts and several instances use Prometheus and Grafana ([Production rules](/docs/observability/production-rules)).

The dashboard exposes route names and traffic, so put it behind your own guard or leave it off in public deployments (`useMetricsDashboard` is a normal `mount`: do not call it where you do not want it).
''' + more(("Metrics", "platform/metrics"), ("Production rules", "observability/production-rules")))

page("observability/production-rules", "Production rules", "Alert rules for the metrics Kest records.", '''
`ProductionRules.yaml(...)` writes Prometheus alert rules for the metrics your application exposes:

```kotlin
println(ProductionRules.yaml(service = "shop-api", errorRatio = 0.05, p95Seconds = 1.0, inFlight = 200, forDuration = "5m"))
```

| Alert | Fires when |
|---|---|
| `ShopApiHighErrorRate` | more than 5% of requests are 5xx for 5 minutes (pages) |
| `ShopApiSlowRequests` | p95 latency is above 1 second for 5 minutes |
| `ShopApiDown` | Prometheus cannot scrape the service for 2 minutes (`up{job="shop-api"} == 0`, so name your scrape job after the service) |
| `ShopApiRequestsPilingUp` | more than 200 requests are in flight at once for 2 minutes |

`useMetricsDashboard` also serves the same rules at `/_dashboard/alerts.yml`, so you can fetch them in CI and drop them into your rules directory. They are starting points: tune the thresholds to your traffic, and add alerts for your own business metrics.
''' + more(("Dashboard", "observability/dashboard"), ("Metrics", "platform/metrics")))

page("observability/choosing-an-apm", "Choosing an APM", "Where to send your data.", '''
Kest emits open formats, so any backend that accepts them works. Pick by what you already run:

| You have | Send traces to | Metrics | Errors |
|---|---|---|---|
| Grafana stack | Tempo (OTLP) | Prometheus / Mimir | Sentry or Grafana |
| Datadog | Datadog Agent's OTLP port | OTLP or Prometheus scrape | Datadog or Sentry |
| New Relic, Honeycomb, Elastic, Dynatrace | their OTLP endpoint | OTLP | their own, or Sentry |
| Nothing yet | Jaeger (free, one container) | Prometheus | Sentry (hosted free tier) or GlitchTip (self-hosted) |

- **Traces:** the `opentelemetry` package exports OTLP over HTTP. Set the endpoint and headers your vendor documents.
- **Metrics:** Prometheus text at `/metrics` is understood by every vendor's agent.
- **Errors:** the Sentry reporter speaks the Sentry protocol; GlitchTip and self-hosted Sentry accept it.

**Verified:** against a local OTLP collector and a fake Sentry server. No vendor's hosted backend has been tested from this repository.
''' + more(("OpenTelemetry", "platform/opentelemetry"), ("Error monitoring", "observability/error-monitoring")))

# ------------------------------------------------------------------ devtools
page("devtools/overview", "Overview", "See the modules, providers and routes of a running application.", '''
```kotlin
app.http(adapter) { useDevtools { token = System.getenv("DEVTOOLS_TOKEN") } }
```

| Endpoint | Returns |
|---|---|
| `GET /_devtools` | a page listing modules and routes |
| `GET /_devtools/graph` | JSON: every module with its imports, exports, controllers and providers (and each provider's scope) |
| `GET /_devtools/routes` | JSON: every route with its served path, handler, and the guards, interceptors, filters and pipes that apply to it |

The route list shows what guards each route really has, so "is this endpoint protected?" is answered from the running application, not from reading code.

**It exposes how the application is built.** Turn it off in production (`enabled = false`) or set a `token`: every request then needs the header `x-devtools-token`. (The page reads the token from `localStorage` key `kest-devtools-token`.)

The graph shows modules and provider lists, not provider-to-provider dependency edges (the wiring is compiled, and constructor parameters are not kept at run time).
''' + more(("CI/CD integration", "devtools/ci-cd"), ("Modules", "core/modules")))

page("devtools/ci-cd", "CI/CD integration", "Catch an unexpected change to the application's structure.", '''
`Devtools.graphJson(container)` writes the module graph as JSON, and `Devtools.routes(...)` the route table. Save them and compare in CI, so a pull request that adds a public endpoint or drops a guard is visible in review.

```kotlin
class StructureTest {
    @Test fun `the module graph and routes have not changed`() {
        val module = Testing.createModule<AppModule>()
        val server = module.startHttp(NettyHttpAdapter(0)) { useDevtools { token = "t" } }
        val routes = server.get("/_devtools/routes", mapOf("x-devtools-token" to "t")).text
        assertEquals(File("src/test/resources/routes.json").readText().trim(), routes.trim())     // update the file when a change is intended
    }
}
```

A failing test with a clear diff is the CI integration: no extra service is needed, and the reviewer sees exactly which routes changed. Publishing the graph to a hosted visualiser is not built.
''' + more(("Overview", "devtools/overview"), ("Testing", "platform/testing")))
