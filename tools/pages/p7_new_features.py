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
page("recipes/commander", "Commander", "Command-line programs that use your services.", '''
A **command** is a class marked `@Command`, declared like a controller (listed under `controllers` in a module, no `@Injectable`). It gets the same dependency injection as the rest of the application, so a command can use your services and repositories: seed a database, reindex, send a report.

```kotlin
@Command("greet", "Says hello")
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
$ shop help                  # lists every command
$ shop greet --help          # one command
```

`CommandArgs` understands `--name=value`, `--name value`, `--flag`, `-f`, `-abc` (three flags), plain words, and `--` (everything after it is a word):

| | |
|---|---|
| `args.positional` | the words that are not options |
| `args.flag("shout")` | `true` when `--shout` is given |
| `args.option("to")` / `option("to", "default")` | a value or `null` / the default |
| `args.int("limit")` | a whole number, or a clear error |
| `args.required("token")` | the value, or the message `--token is required` |

An exception thrown by a command prints its message and exits with code 1. An unknown command prints the list.

The container is created without starting an HTTP server, so a command starts fast. Use the same `AppModule` for the server and the commands, or a smaller module for a worker.
''' + more(("First steps", "getting-started"), ("Standalone applications", "fundamentals/standalone-applications")))

# ------------------------------------------------------------------ router module
page("recipes/router-module", "Router module", "Put a whole module's routes under a path.", '''
`routeModule` serves every controller of a module below a path, without touching the controllers:

```kotlin
app.http(adapter) {
    setGlobalPrefix("api")
    routeModule(DashboardModule::class, "/dashboard") {          // nested modules add their paths together
        routeModule(UsersModule::class, "/users")
    }
}
```

With `UsersController` at `@Controller("/list")` that gives `GET /api/dashboard/users/list`. The global prefix still comes first.

This lets two modules use the same controller paths: `AdminModule` and `PublicModule` can each have `@Controller("/items")` if they are mounted under `/admin` and `/public`. Duplicate routes are still refused, but the check is per module path (at build time within one module, at start-up across the whole application).

The API reference (`useDocs`), the devtools route list and error messages all show the **served** path, prefix and module path included.
''' + more(("Controllers", "http/controllers"), ("Versioning", "http/versioning")))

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
page("recipes/repl", "REPL", "Try your services from a console.", '''
`Repl` is an interactive console on the running container: call a service method without writing a request or a test.

```kotlin
fun main(args: Array<String>) {
    val app = Kest.create<AppModule>()
    Repl(app).run()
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

| Command | |
|---|---|
| `providers` | the providers in the container |
| `get <Type>` | the instance |
| `call <Type>.<method> [json arguments]` | calls a method; arguments are a JSON array, converted to the parameter types (numbers, strings, enums) |

A method that throws prints `threw ...` and the console carries on. `suspend` functions are not called, and methods are found by name and number of arguments. For anything more, `jshell` or a Kotlin script with `Kest.create<AppModule>()` still works.
''' + more(("Commander", "recipes/commander"), ("Testing", "platform/testing")))

# ------------------------------------------------------------------ hot reload
page("recipes/hot-reload", "Hot reload", "Restart the application when you save a file.", '''
Use Gradle's continuous build: it watches the sources and restarts the application when they change.

```
kest dev                       # ./gradlew -t run
kest dev --project orders      # in a workspace: ./gradlew -t :orders:run
```

A restart takes as long as a build plus a start (a few seconds), because the wiring is generated at compile time. **There is no in-process class reloading**: state in memory is lost on every restart, so keep development data in the database or in files.

Run tests the same way: `./gradlew -t test`.
''' + more(("CLI scripts", "cli/scripts"), ("First steps", "getting-started")))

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
Mark endpoints with `@ApiBearerAuth` (or protect them with `@Authenticated` / `@Roles`), and declare **how** a client authenticates when you turn the docs on:

```kotlin
app.http(adapter) {
    useDocs {
        title = "Shop API"
        security {
            bearer()                                                         // Authorization: Bearer <JWT>
            apiKey("X-API-Key")                                              // a key in a header (location = "query" or "cookie" also work)
            basic()                                                          // Authorization: Basic ...
            oauth2("https://idp.example/authorize", "https://idp.example/token", mapOf("read" to "Read data"))
            openIdConnect("https://idp.example/.well-known/openid-configuration")
        }
    }
}
```

The schemes appear under `components.securitySchemes` in `/docs/openapi.json`, and every secured operation lists them as alternatives (any one is enough). With no `security { }` block a bearer token is assumed.

Postman, Swagger UI and code generators read this and offer the right sign-in. The built-in reference site's **Authorize** button sends a bearer token; the other schemes are described in the export but not yet in its sandbox.
''' + more(("Decorators", "openapi/decorators"), ("Authentication", "security/authentication")))

# ------------------------------------------------------------------ Drizzle / MikroORM
page("data/drizzle", "Drizzle", "A typed query builder, checked by the compiler.", '''
Drizzle is a TypeScript query builder. The Kotlin equivalent is a **typed query DSL** over your entities: conditions use property references, so a typo or a wrong type is a compile error, and values are always bound as parameters (never concatenated into SQL).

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
