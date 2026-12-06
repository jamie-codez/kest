from gen_pages_lib import *

RUN = "./gradlew :examples:tutorials:test --tests '{pkg}.*'"
SRC = "examples/tutorials/src"

def tutorial(slug, title, desc, pkg, what, files, code, proves, notes=""):
    body = f"""
## What you build

{what}

## The code

Everything is in `{SRC}/main/kotlin/{pkg.replace('.', '/')}/`.

{files}

{code}

## What the test proves

{proves}
{notes}
## Run it

```bash
{RUN.format(pkg=pkg)}
```

The test starts the application on a random port and talks to it over real HTTP. It needs no external service unless the tutorial says so.
"""
    page(f"tutorials/{slug}", title, desc, body + more(("Tutorials overview", "tutorials/overview"), ("Validation", "http/validation"), ("Security", "security/authentication")))

page("tutorials/overview", "Tutorials", "Nineteen NestJS tutorials rebuilt with Kest, each a runnable package with a test that runs it over HTTP, sockets or a broker.", f"""
Each tutorial follows a NestJS tutorial: the same application, built with Kest. Every one is a package under `examples/tutorials/src/main/kotlin/tutorials/` with a test under `src/test/kotlin/tutorials/` that runs it. 
| # | Tutorial | Package | Needs |
|---|---|---|---|
| 1 | [REST API with JWT](/docs/tutorials/rest-jwt) | `restjwt` | nothing (in-memory H2) |
| 2 | [Google sign-in](/docs/tutorials/google-login) | `googlelogin` | nothing |
| 3 | [MongoDB CRUD](/docs/tutorials/mongodb-crud) | `mongocrud` | MongoDB replica set on port 57017 |
| 4 | [GraphQL API](/docs/tutorials/graphql-api) | `graphql` | nothing |
| 5 | [E-commerce backend](/docs/tutorials/ecommerce) | `ecommerce` | nothing |
| 6 | [Multi-tenant SaaS](/docs/tutorials/multi-tenant) | `tenants` | nothing |
| 7 | [Project board with live updates](/docs/tutorials/project-board-sse) | `pm` | nothing |
| 8 | [Realtime chat](/docs/tutorials/realtime-chat) | `chat` | nothing |
| 9 | [Booking system](/docs/tutorials/booking) | `booking` | nothing |
| 10 | [Background jobs](/docs/tutorials/background-jobs) | `jobs` | nothing |
| 11 | [File uploads](/docs/tutorials/file-uploads) | `uploads` | nothing |
| 12 | [Payments with signed webhooks](/docs/tutorials/payments-webhooks) | `payments` | nothing |
| 13 | [AI chat backend](/docs/tutorials/ai-chat) | `aichat` | nothing (a scripted model) |
| 14 | [MCP server](/docs/tutorials/mcp-server) | `mcp` | nothing |
| 15 | [RabbitMQ microservices](/docs/tutorials/rabbitmq-services) | `rabbit` | RabbitMQ on port 55672 |
| 16 | [Databases with typed options](/docs/tutorials/databases) | `databases` | MySQL 53306, PostgreSQL 55432, MongoDB 57017 |
| 17 | [Feature modules in one import](/docs/tutorials/services-module) | `servicesmodule` | Redis on port 56379 |
| 18 | [Event-driven microservices](/docs/tutorials/event-driven-microservices) | `eventdriven` | Redis on port 56379 |
| 19 | [Modular monolith](/docs/tutorials/modular-monolith) | `modularmonolith` | nothing |

Start the test containers with `tools/test-infra.sh up brokers` (RabbitMQ, Redis) and `tools/test-infra.sh up db` (PostgreSQL, MySQL, MongoDB). A tutorial whose service is not running is skipped, and the test output says why.

## Where NestJS and Kest differ

The tutorials keep the NestJS structure: a module, controllers, providers, guards and pipes. Three things are simpler on purpose:

- **Databases.** Where NestJS uses PostgreSQL, the SQL tutorials use H2 in memory with Ktorm, so they run anywhere. Only the JDBC URL changes for PostgreSQL.
- **Tests.** Each tutorial has a test that walks the whole flow over HTTP or a socket, rather than a unit test per class.
""")

tutorial("rest-jwt", "REST API with JWT", "Sign up, log in, refresh tokens, and a notes API where each user sees only their own notes.", "tutorials.restjwt",
 "A notes API. Users sign up and log in and get an access token and a refresh token. Every notes route needs a valid access token, and a user can only read and delete their own notes. A refresh token is not accepted as an access token.",
 """- `NotesApi.kt`: the tables (Ktorm), the stores, `CurrentUser` (a parameter decorator that reads the signed-in user), the `AuthController` and the `NotesController`, and the module.
- `src/test/kotlin/tutorials/restjwt/NotesApiTest.kt`: the end-to-end test.""",
 """```kotlin
@Public @Post("/login")
fun login(@Body dto: LoginDto): TokenPair { ... }

@Controller("/notes")
class NotesController(private val notes: NoteStore) {
    @Get fun list(@CurrentUser user: Long): List<NoteView> = notes.list(user)
    @Delete("/{id}") fun remove(@CurrentUser user: Long, @PathParam("id") id: Long): Map<String, Boolean> { ... }
}
```

The guard is installed once for the application (`useGuards(JwtAuthGuard::class)`); routes marked `@Public` are the exceptions. Passwords are stored as PBKDF2 hashes from `PasswordHasher`.""",
 """- A bad email, a short password, or a duplicate email on sign-up gives 400, 400 and 409.
- Wrong passwords give 401; the right ones give tokens.
- A request without a token is 401; a note is 404 for another user.
- Refresh returns a new pair (201, since it is a POST); an access token cannot be used to refresh.
- Every response carries the security headers.""",
 "\n> `POST` routes answer 201 by default, as in NestJS. That is why login and refresh return 201 here too.\n")

tutorial("google-login", "Google sign-in", "The client signs in with Google; the API verifies Google's ID token and issues its own tokens, linking accounts by email.", "tutorials.googlelogin",
 "An API that accepts a Google ID token from the client, verifies it, creates or links the app user for that email, and returns the app's own tokens. The tutorial reuses the token service of the REST tutorial.",
 """- `GoogleLogin.kt`: the tables, `GoogleIdTokenVerifier` (checks the RS256 signature, issuer and audience), `AccountStore.signIn` (links by email), `GoogleAuthController` and the module.
- `src/test/kotlin/tutorials/googlelogin/GoogleLoginTest.kt`: signs tokens with a local RSA key.""",
 """```kotlin
@Controller("/auth")
class GoogleAuthController(private val verifier: GoogleIdTokenVerifier, private val accounts: AccountStore) {
    @Public @Post("/google")
    fun google(@Body dto: GoogleDto): TokenPair = accounts.signIn(verifier.verify(dto.idToken)).let { tokens.pair(it) }
}
```""",
 """- A token signed by someone else's key, issued to another app, expired, or for an email Google has not verified is refused with 401.
- Signing in again with the same Google account gives the same app user.
- A second Google account with the same verified email is linked to the same app user.
- A different email is a different user.""",
 "\n> In production the public key is Google's published certificate. The test uses a local key in its place, which is why the verifier takes the key as a parameter.\n")

tutorial("mongodb-crud", "MongoDB CRUD", "A product catalogue in MongoDB: create, list, read, partial update and delete, with the ORM's repository.", "tutorials.mongocrud",
 "A product catalogue stored in MongoDB. Products are created, listed, read, changed in part and deleted over HTTP. The repository is generated from an interface, so the service never writes a query.",
 """- `ProductCatalog.kt`: the `@Entity`, the `@Repository` interface, the service, the controller and the `OrmModule` configuration.
- `src/test/kotlin/tutorials/mongocrud/ProductCatalogTest.kt`: the HTTP test. It skips when no MongoDB is listening on port 57017.""",
 """```kotlin
@Entity("products")
data class Product(@Id @Generated val id: String? = null, val name: String, val sku: String, val priceCents: Long, val active: Boolean = true)

@Repository("products")
interface ProductRepository : CrudRepository<Product, String>

fun mongoCatalogOptions(uri: String) = OrmModule.forRoot {
    synchronize = true
    mongo("products", uri, database = "kest_tutorials")
}
```

`PATCH` reads the product, copies in the fields that were sent, and writes the whole document back.""",
 """- Create returns 201 with the generated id; the price and name are stored.
- A partial update changes only the fields sent and keeps the rest.
- A new product appears in the list; a deleted one is 404 and cannot be deleted twice.
- A blank name and a negative price are refused with 400.""",
 "\n> The replica set (`?replicaSet=rs0`) is needed for transactions. The tutorial's `mongo(...)` setting turns them on by default.\n")

tutorial("graphql-api", "GraphQL API", "A GraphQL API built from plain resolver classes: the schema is generated from them, with a nested field and a mutation.", "tutorials.graphql",
 "A recipes API. Queries list recipes by tag and read one recipe with its author, a mutation adds a recipe, and another deletes one. Nothing is written as SDL by hand: the schema is generated from the resolvers and the data classes.",
 """- `RecipesApi.kt`: the data classes, the store, the `@Resolver` class, the module and the HTTP setup.
- `src/test/kotlin/tutorials/graphql/RecipesApiTest.kt`: the schema check and the queries over HTTP.""",
 """```kotlin
@Resolver
class RecipeResolver(private val store: RecipeStore) {
    @QueryParam fun recipes(tag: String?): List<Recipe> = store.all(tag)
    @QueryParam fun recipe(id: String): Recipe? = store.find(id)
    @Mutation fun addRecipe(input: NewRecipeInput): Recipe = store.add(input)
    @ResolveField("Recipe") fun author(recipe: Recipe): Author? = store.author(recipe.authorId)
}
```

`useGraphQL { maxDepth = 6; maxComplexity = 200 }` limits how deep and how large a query may be. A business error is thrown as `BadRequestException`, so the client sees its message; any other exception is reported as an internal error without its details.""",
 """- `SdlGenerator.generate` produces `type Query`, `type Recipe`, the input type and the mutation signature.
- `recipes(tag:)` filters; `recipe(id:)` returns null for an unknown id, and nested `author` is resolved.
- A new recipe can be queried; a deleted one is null afterwards.
- A blank title is returned as an error with the message `A recipe needs a title`.""",
 "\n> Known gap: a constructor parameter with a Kotlin default value is still marked required in the generated input type. The tutorial sends every input field for that reason. See the [what is not built yet](/docs/reference/gaps) page.\n")

tutorial("ecommerce", "E-commerce backend", "A catalogue and a checkout that takes stock and writes the order in one transaction, so a short line leaves nothing behind.", "tutorials.ecommerce",
 "A shop backend. Products are listed and added, and a checkout turns a basket into an order: it totals the lines, takes the stock and writes the order. If any line cannot be filled, nothing is written and no stock moves.",
 """- `Shop.kt`: the tables, the `ShopService` with the transactional checkout, the controller and the module.
- `src/test/kotlin/tutorials/ecommerce/ShopTest.kt`: the checkout test over HTTP.""",
 """```kotlin
fun checkout(items: List<LineDto>): OrderView = db.useTransaction {
    val lines = items.map { item ->
        val taken = db.update(Products) {
            set(it.stock, it.stock - item.quantity)
            where { (it.id eq item.productId) and (it.stock greaterEq item.quantity) }
        }
        if (taken == 0) throw ConflictException("Not enough stock for product ${item.productId}")
        ...
    }
    ...
}
```

The stock update is conditional, so two checkouts cannot take the same last item. The `useTransaction` block rolls back when an exception leaves it.""",
 """- A checkout of 2 kettles and 1 mug is 201 with the right total, and the stock falls by the amounts bought.
- A checkout with one line short is 409, and the stock of the line that could be filled is unchanged.
- An unknown product is 404; a zero quantity and an empty basket are 400.
- Stock never goes negative.""")

tutorial("multi-tenant", "Multi-tenant SaaS", "One application for many customers: each request names its tenant, data is scoped to it, and the plan limits what it may hold.", "tutorials.tenants",
 "A widgets API used by several customers (tenants). The tenant comes from the `x-tenant` header. A tenant sees only its own widgets, a widget of another tenant is not found even by its id, and the plan sets how many widgets a tenant may hold.",
 """- `Tenants.kt`: the tables, the `@CurrentTenant` parameter decorator, the `WidgetService` (every query is scoped by tenant) and the controller.
- `src/test/kotlin/tutorials/tenants/TenantsTest.kt`: two tenants on one application.""",
 """```kotlin
@ParamDecorator(TenantResolver::class)
annotation class CurrentTenant

@Get("/{id}")
fun one(@CurrentTenant tenant: String, @PathParam("id") id: Long): WidgetView = widgets.get(tenant, id)
```

`get` filters by tenant and id together, so a foreign id produces the same 404 as an unknown one.""",
 """- A request without `x-tenant` is 400; an unknown tenant is 404.
- Each tenant lists only its own widgets; the header is case-insensitive.
- A free-plan tenant stops at two widgets (403); a pro-plan tenant holds three.
- Another tenant's widget id is 404 for read and for delete.
- Deleting a widget frees a place on the plan.""")

tutorial("project-board-sse", "Project board with live updates", "A project board that streams every change over server-sent events, and replays what a reconnecting client missed.", "tutorials.pm",
 "A project and its tasks. Creating or moving a task pushes an event to everyone watching the board. A browser that reconnects sends `Last-Event-ID` and gets the events it missed before the live ones.",
 """- `ProjectBoard.kt`: the store with its event log and listeners, the controller with the SSE endpoint, and the module.
- `src/test/kotlin/tutorials/pm/ProjectBoardTest.kt`: a client that reads the event stream.""",
 """```kotlin
@Get("/{id}/events")
fun events(@PathParam("id") id: String, @Header("last-event-id", defaultValue = "0") lastId: Long): ResponseStream {
    board.project(id)   // refuse an unknown project here, before the stream has started
    return SseStream { out ->
        val (missed, queue) = board.subscribe(id, lastId)
        try {
            missed.forEach { out.send(ServerSentEvent(encode(it), it.type, it.seq.toString())) }
            while (true) { ... queue.poll(15, TimeUnit.SECONDS) ... out.comment("keep-alive") }
        } finally { board.unsubscribe(id, queue) }
    }
}
```

The check for the project happens before the stream opens, because once the status line is sent the handler can no longer answer 404.""",
 """- Creating a task and moving it each arrive as an event, with `event:` and `id:` lines.
- A client that reconnects with `Last-Event-ID` first receives the two changes it missed, in order.
- An unknown project is 404 before any event is sent.
- A status other than todo, doing or done is refused.""")

tutorial("realtime-chat", "Realtime chat", "A WebSocket chat: people join with their name, rooms receive messages, and the sender is not echoed.", "tutorials.chat",
 "A chat over WebSockets. A connection names itself in the query string and is placed in the lobby. Messages go to a room, to everyone in it except the sender. Other people hear when someone joins or leaves.",
 """- `Chat.kt`: the gateway with its connection hooks, the `message` and `join` handlers, and the module.
- `src/test/kotlin/tutorials/chat/ChatTest.kt`: two clients over a real WebSocket.""",
 """```kotlin
@WebSocketGateway("/chat")
class ChatGateway(private val server: WsServer) : OnGatewayConnection, OnGatewayDisconnect {
    override fun handleConnection(client: WsClient) {
        val name = client.request.query["name"]?.firstOrNull()
        if (name.isNullOrBlank()) { client.close(4401, "name required"); return }
        ...
    }

    @SubscribeMessage("message")
    fun message(client: WsClient, msg: ChatMessage) {
        server.to(msg.room).emit("message", mapOf(...), except = client)
    }
}
```

The gateway needs `WebSocketModule.register()` in the application and `useWebSockets()` in the HTTP setup.""",
 """- The second person's arrival is announced to the first.
- A message to the lobby reaches the other person with the sender's name, and is not sent back to the sender.
- After joining another room, a message there does not reach someone who is still in the lobby.
- A connection without a name is closed with code 4401.""",
 "\n> The test waits until each client is in the lobby before connecting the next one. The handshake returns before the server has run `handleConnection`, so without the wait the order of the two arrivals is not fixed.\n")

tutorial("booking", "Booking system", "Rooms that can be booked for a time, where two bookings may never overlap and a cancelled slot is free again.", "tutorials.booking",
 "Rooms and bookings. A booking has a start and an end; it is refused when it overlaps another booking of the same room. A booking may start the moment another ends. A booking can be cancelled.",
 """- `Bookings.kt`: the tables, the seed rooms, the `BookingService` with the overlap check, and the controllers.
- `src/test/kotlin/tutorials/booking/BookingsTest.kt`: the rules over HTTP.""",
 """```kotlin
synchronized(lock) {
    db.useTransaction {
        val clash = db.from(Bookings).select().where {
            (Bookings.roomId eq roomId) and (Bookings.startsAt less dto.endsAt) and (Bookings.endsAt greater dto.startsAt)
        }.totalRecords
        if (clash > 0) throw ConflictException("The room is already booked for part of that time")
        ...
    }
}
```

The overlap rule is: an existing booking clashes when it starts before the new one ends and ends after the new one starts.""",
 """- Half an hour into a booked slot is 409; a booking that starts when another ends is 201.
- The same time in another room is free.
- An end before the start is 400; an unknown room is 404.
- After a cancel, the same slot can be booked again; a second cancel is 404.

The lock makes the check and the insert one step inside this process. Across several instances, a unique constraint on the room and the time range is the check that holds; the tutorial does not cover that.""")

tutorial("background-jobs", "Background jobs", "A request returns at once while a worker builds the report: retries on failure, and a scheduled task that only enqueues work.", "tutorials.jobs",
 "A reports API. A request is accepted with 202 and queued. A worker builds the report in the background, retrying a failed attempt. A scheduled task runs every 50 ms on its own clock.",
 """- `Jobs.kt`: the store, the `@Processor` worker, the service that enqueues, the `@Interval` task, the controller, and the module.
- `src/test/kotlin/tutorials/jobs/JobsTest.kt`: the queued work and the schedule.""",
 """```kotlin
@Processor("reports", concurrency = 2)
class ReportWorker(private val store: ReportStore) {
    @Process("build")
    fun build(job: ReportJob) { ... }
}

@Injectable
class Housekeeping(...) {
    @Interval(50, name = "housekeeping")
    fun sweep() { ticks.incrementAndGet() }
}
```

The application imports `QueueModule.register { }` and `ScheduleModule.register()`. Without them, `QueueService` and the scheduler are not provided.""",
 """- A request is accepted with 202 and the report becomes ready once the worker has run it.
- The first attempt of a report owned by `flaky` fails, and its retry succeeds.
- The interval task has run at least three times.
- A blank owner is refused before anything is queued; an unknown report is 404.""")

tutorial("file-uploads", "File uploads", "Upload a file with a size limit and a type allow-list, read its details, download the same bytes, and delete it.", "tutorials.uploads",
 "An uploads API. A multipart upload is checked for size and type, then stored through a storage driver under a generated key. The original name is kept as metadata only; the path part is dropped.",
 """- `Uploads.kt`: the upload service, the controller with `@FormFile`, and the module, which configures the storage driver.
- `src/test/kotlin/tutorials/uploads/UploadsTest.kt`: uploads sent as multipart bodies.""",
 """```kotlin
@Post @HttpCode(201)
fun upload(@FormFile("file", maxSize = 1024 * 1024) file: UploadedFile): FileInfo = uploads.save(file)

@Get("/{id}/content")
fun download(@PathParam("id") id: String): HttpResponse { ... }
```

The driver is `LocalStorage` here. Switching to `S3Storage` changes the module, not the service.""",
 """- A text file uploads with 201; its name has no directories in it.
- The download returns the same bytes with the stored content type.
- An executable is refused with 415; a file over 1 MB is refused with 400.
- After delete, the content is 404.""")

tutorial("payments-webhooks", "Payments with signed webhooks", "Create a payment, then accept the provider's webhook only when it is signed, fresh, and applied once.", "tutorials.payments",
 "A payments API. The app creates a payment and waits for the provider to report the outcome by webhook. A webhook is accepted only with a valid signature and a recent timestamp, and an event that arrives twice is applied once.",
 """- `Payments.kt`: the payment ledger with event de-duplication, the signature guard, the webhook controller, and the module.
- `src/test/kotlin/tutorials/payments/PaymentsTest.kt`: signed and forged deliveries.""",
 """```kotlin
@Injectable
class PspWebhookGuard(secret: WebhookSecret) : Guard {
    private val verifier = WebhookVerifier(secret.value)
    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        try { verifier.verify(ctx.request) } catch (e: WebhookVerificationException) { throw UnauthorizedException(...) }
        return true
    }
}

@Post("/psp") @HttpCode(200)
@UseGuards(PspWebhookGuard::class)
fun receive(@Body event: ProviderEvent): Map<String, Any?> = ...
```

The verifier checks the Standard Webhooks signature over the raw body, and the timestamp against a five-minute tolerance.""",
 """- A webhook without a signature, with another secret, with a timestamp an hour old, or with a changed body is 401, and the payment stays as it was.
- A valid webhook marks the payment paid.
- The same event sent again is acknowledged with 200 and not applied again.
- An event type the app does not know is 400.""")

tutorial("ai-chat", "AI chat backend", "A chat endpoint whose agent can call a tool before it answers, with the history kept per conversation.", "tutorials.aichat",
 "A chat backend. Each message is answered by an agent. The agent may call an `@AiTool` method (here an order lookup) and answers from the result. The messages of a conversation are kept, so the next message sees the earlier ones.",
 """- `AiChat.kt`: the order tool, the conversation store, the chat controller, and the module that receives the model.
- `src/test/kotlin/tutorials/aichat/AiChatTest.kt`: a scripted model, so the test needs no API key.""",
 """```kotlin
@Injectable
class OrderTools(private val orders: Orders) {
    @AiTool(name = "order_status", description = "Looks up the status of a customer's order by its id, such as A-100.")
    fun orderStatus(orderId: String): String { ... }
}

@Post("/{id}/messages")
fun send(@PathParam("id") id: String, @Body dto: ChatDto): ChatReply {
    val result = ai.agent(system, maxSteps = 4).run(dto.message, conversations.history(id))
    conversations.save(id, result.messages)
    ...
}
```

In production the model is `AnthropicModel(env("ANTHROPIC_API_KEY"))`. The test passes a `FakeChatModel` with scripted replies.""",
 """- The model asks for `order_status`, the tool's result goes back to it, and the reply comes from that result.
- The second message carries the first one in its history.
- The transcript shows user and assistant messages only; tool results are not shown.
- An empty message is 400.""")

tutorial("mcp-server", "MCP server", "An inventory server for AI assistants: tools to act on, resources to read, a prompt, and a bearer token in front of the endpoint.", "tutorials.mcp",
 "An inventory service that AI assistants can use over the Model Context Protocol. Annotated methods become tools (find a product, restock), a resource (the low-stock list) and a prompt. The endpoint at `/mcp` requires a bearer token.",
 """- `InventoryMcp.kt`: the inventory, the annotated tools, resource and prompt, the MCP module, and the mount on `/mcp`.
- `src/test/kotlin/tutorials/mcp/InventoryMcpTest.kt`: the protocol in-process, and the HTTP endpoint with and without the token.""",
 """```kotlin
@McpTool("restock", "Adds stock to a product. Changes the inventory, so confirm the amount first.")
fun restock(sku: String, amount: Int): String { require(amount in 1..500) { ... } ... }

@McpResource("inventory://low-stock", "Products running low", "application/json", "...")
fun lowStock(): List<Product> = inventory.lowStock()

fun Container.serveInventoryMcp(adapter: io.kest.http.HttpAdapter): RunningServer {
    val mcp = get(McpServer::class)
    return http(adapter) { useMiddleware(mcp.middleware("/mcp")) }
}
```

A tool that throws is reported to the assistant as an error result, so the assistant can correct its call.""",
 """- The assistant sees the two tools, the resource and the prompt, and can call them.
- An amount out of range is an error result, not a change to the stock. An unknown SKU is an error result. An unknown tool is a protocol error.
- Without the bearer token `/mcp` is 401; with it, `initialize` answers 200 with the server name.""")

tutorial("rabbitmq-services", "RabbitMQ microservices", "Two services that talk over RabbitMQ: an HTTP API that asks billing for invoices and tells it about cancellations.", "tutorials.rabbit",
 "An API service and a billing service. The API sends a request to billing and gets an invoice back. It also emits a cancellation event, which billing receives and nothing comes back for. Billing has no HTTP at all; it is only a microservice on a queue.",
 """- `Services.kt`: the billing handlers (`@MessagePattern` and `@EventPattern`), the billing application and its queue, the API controller, and the API module that registers the client.
- `src/test/kotlin/tutorials/rabbit/RabbitServicesTest.kt`: both services on one real broker.""",
 """```kotlin
@Handler
class BillingHandler(private val invoices: Invoices) {
    @MessagePattern("invoice.create")
    fun create(request: InvoiceRequest): Invoice = ...

    @EventPattern("order.cancelled")
    fun cancelled(event: Cancellation) { invoices.cancelled += event.orderId }
}

fun apiApp(uri: String, queue: String): Container = Kest.create<ApiModule> {
    import(ClientsModule.register { client("billing", RmqOptions(uri, queue)) })
}
```

The API reaches billing through the `Clients` registry by name, so the controller does not know the queue.""",
 """- A new order gets an invoice from billing over the queue, numbered by billing.
- An order that fails validation is refused before anything is sent.
- The cancellation event reaches billing's handler.

The test needs RabbitMQ on port 55672 (`tools/test-infra.sh up brokers`). Without it the test is skipped.""")

tutorial("databases", "Databases with typed options", "Configure MySQL, PostgreSQL and MongoDB the way TypeOrmModule.forRoot does, then put every connection in one configurable module.", "tutorials.databases",
 "A datasource written as typed options, with the fields NestJS uses (`type`, `host`, `port`, `username`, `password`, `database`, `synchronize`). Then one configurable module that holds every connection, the block form and the typed form mixed, and is imported by name.",
 """- `Databases.kt`: `PrimaryDatabase` (typed options for MySQL), `AllDatabases` (PostgreSQL, MongoDB and a typed MySQL), and the two application modules that import them.
- `src/test/kotlin/tutorials/databases/DatabasesTest.kt`: each configuration starts its connections.""",
 """```kotlin
@Module object PrimaryDatabase : ConfigurableModule {
    override fun definition() = OrmModule.forRoot(
        DataSourceOptions(DatabaseType.MYSQL, host = "localhost", port = 53306, username = "root", password = "kest",
            database = "kest", synchronize = true, url = "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false"),
    )
}

@Module(imports = [AllDatabases::class]) class AllDatabasesApp
```

An annotation cannot call a function, so the call sits in a `ConfigurableModule` object, and the `@Module` names the object in `imports`. The `url` is only needed for a driver option the fields do not cover.""",
 """- Typed options start a MySQL connection named `default`.
- One configurable module starts the PostgreSQL, MongoDB and MySQL connections together, each under its name.

The test needs the databases of `tools/test-infra.sh up db`. Without them it is skipped.""")

tutorial("services-module", "Feature modules in one import", "Mail, an HTTP client and a Redis-backed queue are configured in one configurable module, and the application imports that one module.", "tutorials.servicesmodule",
 "The NestJS `imports: [MailerModule.forRoot(...), HttpModule..., BullModule.forRoot(...)]` list, written as one configurable object. The application imports the object, and gets all three services.",
 """- `AppServices.kt`: the configurable object, and the application module that imports it.
- `src/test/kotlin/tutorials/servicesmodule/AppServicesTest.kt`: the three services are available after the import.""",
 """```kotlin
@Module object AppServices : ConfigurableModule {
    override fun definition(): DynamicModule = DynamicModule.create(AppServices::class) {
        imports(
            MailerModule.forRoot { host = "localhost"; port = 51025 },
            HttpClientModule.forRoot { baseUrl = "http://localhost:51025" },
            QueueModule.forRoot { store = RedisQueueStore("localhost", 56379, "tutorial:") },
        )
    }
}

@Module(imports = [AppServices::class]) class AppServicesApp
```""",
 """- `MailerService`, `HttpClientService` and `QueueService` are all available from one import.

The test needs Redis on port 56379 (`tools/test-infra.sh up brokers`). Mail and HTTP do not connect at start-up, so they need nothing running.""")

tutorial("event-driven-microservices", "Event-driven microservices", "An API publishes one order event over Redis, and two services that listen for it each react on their own.", "tutorials.eventdriven",
 "Three applications: an HTTP API, an inventory service and a notifications service. The API publishes `order.placed` once. Inventory reserves stock and notifications records a message. Neither service calls the other, and the API does not know who is listening.",
 """- `Shop.kt`: the two event services (`@EventPattern` handlers), the API controller and its module, and the helpers that start each one.
- `src/test/kotlin/tutorials/eventdriven/ShopTest.kt`: one order over HTTP reaches both services.""",
 """```kotlin
@Handler
class InventoryHandler(private val stock: Stock) {
    @EventPattern("order.placed")
    fun reserve(event: OrderPlaced) { stock.reserved += event.orderId }
}

fun apiApp(redis: RedisOptions): Container = Kest.create<ApiModule> {
    import(ClientsModule.register { client("events", redis) })
}
```

Both services listen on the same Redis channel, so each event is delivered to each of them. Adding a third listener needs no change to the API.""",
 """- A `POST /orders` is accepted (202) and the event is published.
- Inventory reserves the order, and notifications records it, within a few seconds.

The test needs Redis on port 56379 (`tools/test-infra.sh up brokers`). Without it the test is skipped.""")

tutorial("modular-monolith", "Modular monolith", "One deployable application made of modules with clear edges: each module exports only what others may use, and billing reacts to orders without importing them.", "tutorials.modularmonolith",
 "Users, Inventory, Orders and Billing in one application. Users and Inventory export their services. Orders imports both, so it can call them. Billing does not import Orders at all: it listens for the `order.placed` event. The only thing that crosses from Orders to Billing is the event.",
 """- `Monolith.kt`: the four modules, each with its providers and exports, and the application that imports them.
- `src/test/kotlin/tutorials/modularmonolith/MonolithTest.kt`: one order over HTTP, with the refusals that come from the other modules.""",
 """```kotlin
@Module(providers = [UserDirectory::class], exports = [UserDirectory::class])
class UsersModule

@Module(
    imports = [UsersModule::class, InventoryModule::class],
    providers = [OrderBook::class, OrderService::class],
    controllers = [OrderController::class],
)
class OrdersModule

@Injectable
class BillingListener(private val invoices: Invoices) {
    @OnEvent("order.placed")
    fun invoice(order: Order) { ... }
}
```

A module can use only the classes it imports from an exporting module. `OrdersModule` can use `UserDirectory` and `StockLedger`, and nothing in `BillingModule` is visible to it, so the boundary is checked when the application builds.""",
 """- An order is created (201), reserves stock, and Billing issues an invoice for it through the event alone.
- An unknown user is refused (404), by the Users module.
- An order for more stock than is left is refused (409), by the Inventory module.

The test needs nothing running.""")
