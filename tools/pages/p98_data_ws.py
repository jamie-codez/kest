import os
from gen_pages_lib import *
for slug in ["data/databases"]:
    f = os.path.join(ROOT, slug + ".mdx")
    if os.path.exists(f) and MARK not in open(f).read(): os.remove(f)

page("data/databases", "Overview", "Connect to one or several databases and bind entities to them.", '''
Kest has its own ORM (object-relational mapper): you describe your data as Kotlin classes (**entities**), and repositories give you methods to save and find them, without writing SQL for the common cases. The same entity model works on **PostgreSQL, MySQL and MongoDB**.

```mermaid
flowchart LR
  E["@Entity data class Order"] --> R["@Repository interface OrderRepository"]
  R --> D[(PostgreSQL / MySQL / MongoDB)]
  S[OrderService] --> R
```

## Connect

Name each connection once in the module that sets up the ORM, then bind entities and repositories to it:

```kotlin
import(OrmModule.forRoot {
    postgres("main", pgUrl, user, password)                    // "main" is just a name you choose
    mysql("reports", myUrl, user, password)
    mongo("events", mongoUri, database = "events")
})

@Entity("orders", connection = "main")   data class Order(...)
@Entity("daily_totals", connection = "reports") data class DailyTotal(...)
@Entity("audit_log", connection = "events") data class AuditEntry(...)

@Repository interface OrderRepository : CrudRepository<Order, String>                       // uses the entity's connection: main
@Repository("reports") interface ReportRepository : CrudRepository<Order, String>           // the same entity in another database
```

Most applications have **one** database and never write `connection =` at all (the connection called `default` is used). Several connections are for real needs: a read replica, a reporting database, an event store.

Or inject by entity and data source, with no interface (see [Persistence (ORM)](/docs/data/orm)):

```kotlin
class Reports(@InjectRepository(Order::class, "reports") val orders: Repository<Order>, @InjectRepository(AuditEntry::class, "events") val audit: MongoRepository<AuditEntry>)
```

**Which connection does a repository use?** In this order: `@Repository("name")`, else the entity's `connection`, else `default`. A relation uses its target entity's connection unless it names another (`@OneToMany(Event::class, "orderId", connection = "events")`).

## Where to go from here

| You want | Read |
|---|---|
| define entities, save, find, derived queries | [Persistence (ORM)](/docs/data/orm) |
| link entities (one-to-one, one-to-many, many-to-one, many-to-many) | [Relations](/docs/data/relations) |
| several changes that succeed or fail together | [Transactions](/docs/data/transactions) |
| change the schema safely over time | [Migrations](/docs/data/migrations) |
| lists in pages, cursors | [Pagination](/docs/data/pagination) |
| a typed query builder | [Ktorm](/docs/data/ktorm) for Kotlin (the DSL-typed implementation); [Drizzle](/docs/data/drizzle) for TypeScript |
| collect changes and flush | [Persistence (ORM)](/docs/data/orm), units of work |
| a document database | [MongoDB](/docs/data/mongodb) |
| cache expensive reads | [Caching](/docs/platform/cache) |

## How it works (briefly)

One generated mapper serves SQL and MongoDB, and the same contract test runs against all three databases. The mapping is generated **at build time** by the processor, so there is no runtime reflection over your entities. Relations across databases load with batched queries and filters resolve in steps; cascades and `EXISTS` filters use one database when both sides share it.

`health-orm` adds a [health indicator](/docs/platform/health) per connection, so readiness reflects database availability.

## Good practice

- Keep database settings (URL, user, password) in [configuration](/docs/core/configuration) and secrets in the environment.
- Close connections on shutdown (the module does) and avoid creating the ORM in tests without `module.close()`: leaked pools make later tests fail.
- Use migrations, not automatic schema changes, in production.
''' + more(("Persistence (ORM)", "data/orm"), ("Migrations", "data/migrations"), ("Transactions", "data/transactions")))

page("data/mongodb", "MongoDB", "Use a document database with the same entities and repositories.", '''
**MongoDB** stores **documents** (JSON-like objects) in **collections**, instead of rows in tables. It suits data that is naturally nested or has varying shape: event logs, content, catalogues. In Kest it is a datastore plugin behind the **same entity model** as PostgreSQL and MySQL: the annotations, the repository interface, derived finders, relations, soft delete and pagination work the same way. Add `orm-mongo` and name a connection:

```kotlin
import(OrmModule.forRoot {
    mongo("events", System.getenv("MONGO_URI"), database = "events")
})

@Entity("audit_log", connection = "events")                       // "audit_log" is the collection name
data class AuditEntry(
    @Id @Generated val id: String? = null,                         // null when new; MongoDB's _id is generated
    val actor: String,
    val action: String,
    @CreateDate val at: Instant? = null,                           // filled on insert
)

@Repository interface AuditRepository : CrudRepository<AuditEntry, String> {
    fun findByActor(actor: String): List<AuditEntry>               // derived finder: becomes a MongoDB query
    fun findByActionOrderByAtDesc(action: String, page: Pageable): Page<AuditEntry>
}

@Injectable
class Audit(@InjectRepository(AuditEntry::class, "events") private val log: MongoRepository<AuditEntry>) {
    fun record(actor: String, action: String) = log.save(AuditEntry(actor = actor, action = action))
}
```

The same code against PostgreSQL would differ only in the connection line.

## What maps how

- `@Id` maps to `_id`; a generated `String` id is an ObjectId-style value generated on the client.
- `@Index` and `@Unique` create MongoDB indexes; a duplicate write throws `DuplicateKeyException`. `@Version` gives optimistic locking.
- **Migrations** create collections and indexes, see [Migrations](/docs/data/migrations).
- Cursor and offset [pagination](/docs/data/pagination), the typed [query DSL](/docs/data/drizzle) and soft delete work as on SQL.

## Differences you must know

- **Transactions** (`@Transactional`) need a **replica set**, which is MongoDB's own rule. A single standalone server cannot do them. (The test setup starts a one-node replica set.)
- `@Column(select/insert/update)` flags and column **transformers** are SQL-only: MongoDB stores the converted value but ignores those three flags.
- **Relations** to entities in another database work with batched loading ([Overview](/docs/data/databases)). There are no joins: related data is loaded with extra queries, in batches.

## SQL or MongoDB?

| Choose SQL (PostgreSQL) when | Choose MongoDB when |
|---|---|
| data is relational, you need joins and strict constraints | documents are self-contained and nested |
| money, orders, inventory: strong consistency across tables | high-volume logs/events, flexible shape |
| you want powerful reporting queries | you read a whole document at a time |

When unsure, start with PostgreSQL: it also stores JSON (`@Column(type = "jsonb")`) for the flexible parts.
''' + more(("Persistence (ORM)", "data/orm"), ("Several databases", "data/databases"), ("Migrations", "data/migrations")))

page("websockets/gateways", "Gateways", "Two-way, real-time messaging between a browser (or app) and your server.", '''
With HTTP the client asks and the server answers, once. A **WebSocket** is a connection that **stays open**, and either side can send a message at any time. Use it for chat, live dashboards, collaborative editing, games, notifications. In Kest the class that handles WebSocket connections is a **gateway**.

A gateway is declared like a controller: `@WebSocketGateway("/chat")` on a class, no `@Injectable`, listed in the module's **`controllers`**.

```kotlin
@Module(controllers = [ChatGateway::class]) class ChatModule
```

```kotlin
data class ChatMessage(val room: String, val text: String)

@WebSocketGateway("/chat")
class ChatGateway(private val server: WsServer) : OnGatewayConnection, OnGatewayDisconnect {

    override fun handleConnection(client: WsClient) {                        // a client connected
        val name = client.request.query["name"]?.firstOrNull()
        if (name == null) { client.close(4401, "name required"); return }    // refuse the connection
        client.attributes["name"] = name                                       // per-connection state lives here
    }
    override fun handleDisconnect(client: WsClient) { }                       // a client left

    @SubscribeMessage("join")                                                 // a message {"event":"join","data":"lobby"}
    fun join(client: WsClient, room: String) { client.join(room); server.to(room).emit("joined", client.attributes["name"]) }

    @SubscribeMessage("say")
    fun say(client: WsClient, msg: ChatMessage) =
        server.to(msg.room).emit("message", mapOf("from" to client.attributes["name"], "text" to msg.text), except = client)

    @SubscribeMessage("echo") fun echo(text: String): String = text.uppercase()       // the return value is the acknowledgement
}

app.http(NettyHttpAdapter(8080)) { useWebSockets() }
```

## The protocol

Messages are JSON `{"event": "...", "data": ...}`, both ways. A browser client:

```js
const ws = new WebSocket("ws://localhost:8080/chat?name=ann");
ws.onopen = () => ws.send(JSON.stringify({ event: "join", data: "lobby" }));
ws.onmessage = (m) => { const { event, data } = JSON.parse(m.data); console.log(event, data); };
ws.send(JSON.stringify({ event: "say", data: { room: "lobby", text: "hi" } }));
```

A handler's parameters: a `WsClient` parameter is the connection; the **first other** parameter is the message's `data`, decoded (and validated) into its type. A non-null return value is sent back to that client under the **same event name** (an acknowledgement). Bad input gets an `error` message (not JSON, missing `event`, unknown event); an `HttpException` thrown by a handler (or a guard or pipe) is sent as an `exception` message `{ "status": 403, "message": "..." }`; anything unexpected is logged, reported to [error monitoring](/docs/observability/error-monitoring) and sent as `{ "status": 500, "message": "Internal server error" }`.

## Rooms and reaching clients

| | |
|---|---|
| `client.join(room)` / `client.leave(room)` | put a connection in a room or take it out |
| `server.to(room).emit(event, data, except = client)` | everyone in the room (optionally not the sender) |
| `server.broadcast(event, data)` | every connection |
| `client.send(event, data)` | one connection |
| `server.clients()` | the open connections |
| `client.attributes` | per-connection values (user name, id) |
| `client.request` | the handshake: query string, headers, cookies |

```mermaid
flowchart LR
  A[Ann] -- say --> G[Gateway]
  G -- "to(lobby).emit(message)" --> B[Bob]
  G -- "to(lobby).emit(message)" --> C[Cy]
  G -. "except = Ann" .-> A
```

## Concurrency

Each connection's messages are handled **in order**, on a virtual thread; different connections run in parallel. A gateway is shared by all connections, so keep per-connection state in `client.attributes`, not in fields.

## Signing in

A browser's `WebSocket` cannot set headers, so authenticate with a **cookie** (same site), or a short-lived token in the URL (`?token=...`), and check it in `handleConnection` (then `client.close(4401, ...)` to refuse) or in a [guard](/docs/websockets/guards).

## Several instances

Rooms live in one process. Behind a load balancer use the [Redis adapter](/docs/websockets/adapters#several-instances-the-redis-adapter) so a message sent on one instance reaches clients on all of them.

## Testing

Connect with the JDK's `HttpClient.newWebSocketBuilder()` against a test server on port 0, send JSON, and read the replies from a queue (the repository's WebSocket tests do exactly this).
''' + more(("Adapters (Socket.IO)", "websockets/adapters"), ("Guards", "websockets/guards"), ("Server-Sent Events", "http/server-sent-events")))

page("websockets/guards", "Guards", "Control who may use a gateway.", '''
Guards, pipes, interceptors and exception filters work on gateway handlers (`@SubscribeMessage`) the **same way as on HTTP routes**: the same classes, attached with the same annotations. A [guard](/docs/concepts/guards) decides whether a caller may use a handler.

```kotlin
@Injectable
class QueryTokenGuard(private val jwt: JwtService) : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        val token = ctx.request.query["token"]?.firstOrNull() ?: throw UnauthorizedException("token required")
        ctx.principal = jwt.principal(jwt.verify(token))            // a JwtException is a refusal
        return true
    }
}

@WebSocketGateway("/secure") @UseGuards(QueryTokenGuard::class)       // ws://host/secure?token=...
class SecureGateway {
    @SubscribeMessage("whoami") fun whoami(): String = "hello"
    @Role("ADMIN") @SubscribeMessage("admin") fun admin(): String = "admin ok"       // roles work too
}
```

## What the guard sees

For these handlers the "request" is the connection's **handshake**: its query string, headers and cookies. So a token passed as `?token=...`, in a cookie or in `Authorization` can be checked. The `ExecutionContext` is the same shape as for HTTP, so a guard written once works for controllers, gateways and message handlers.

## When it runs

A guard runs **for each message**, before the handler. A refused message gets an `exception` reply to that client (`{ "status": 401, "message": "..." }`); the connection stays open. To **refuse the connection itself** (a client with no valid token should not stay connected), check in `handleConnection`:

```kotlin
override fun handleConnection(client: WsClient) {
    val ok = client.request.query["token"]?.firstOrNull()?.let { runCatching { jwt.verify(it) }.isSuccess } == true
    if (!ok) client.close(4401, "unauthorized")                            // 4000-4999 are free for applications
}
```

Do both: refuse bad connections early, and guard handlers for roles.

## Tested

A guard on a gateway (a refused message and a role check) is tested. Interceptors and exception filters use the same pipeline but have fewer WebSocket-specific tests; check your case.
''' + more(("Gateways", "websockets/gateways"), ("Guards (HTTP)", "concepts/guards"), ("Authentication", "security/authentication")))

page("websockets/pipes", "Pipes", "Validate and convert the data of a message.", '''
A [pipe](/docs/concepts/pipes) works on the **payload** of a message before your handler sees it, as it does for an HTTP body. Use `ValidationPipe` so a bad message is refused with a clear error and your handler only receives valid data.

```kotlin
data class ChatMessage(@field:NotBlank val room: String, @field:Size(min = 1, max = 500) val text: String)

@WebSocketGateway("/chat")
class ChatGateway {
    @SubscribeMessage("say")
    fun say(client: WsClient, @UsePipes(ValidationPipe::class) msg: ChatMessage) { ... }      // ChatMessage carries @NotBlank etc.
}
```

A client that sends `{"event":"say","data":{"room":"","text":""}}` receives:

```json
{ "event": "exception", "data": { "status": 400, "message": "..." } }
```

and the handler does not run. Pipes can also be attached to the whole gateway (`@UsePipes` on the class) or globally (`useWebSockets { ... }` pipeline configuration).

## Notes

- The pipe sees the message payload as a `BODY` argument, with its name and type, so your own `Pipe` (trim, normalise) works the same as for HTTP.
- Always validate: a WebSocket is open to any client, and a handler that trusts its input is a vulnerability.
- Limit message size at the server (the engine's frame limits) as well as validating fields.
''' + more(("Gateways", "websockets/gateways"), ("Pipes", "concepts/pipes"), ("Validation", "http/validation")))

page("websockets/interceptors", "Interceptors", "Wrap message handlers: time them, log them, change their results.", '''
An [interceptor](/docs/concepts/interceptors) wraps a handler call. For WebSocket events it runs before the handler, calls `next.handle()`, and sees the value the handler returns. That value becomes the acknowledgement sent back to the client under the same event name.

## Time every event

```kotlin
@Injectable
class MessageTiming : Interceptor {
    private val log = Logger("WsTiming")
    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? {
        val started = System.nanoTime()
        try { return next.handle() }
        finally { log.debug("${ctx.handler} took ${(System.nanoTime() - started) / 1_000_000} ms") }
    }
}
```

## Limit how fast one caller can send

```kotlin
@Injectable
class MessageRateLimit : Interceptor {
    private class Window(val start: Long, var count: Int)
    private val windows = ConcurrentHashMap<String, Window>()

    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? {
        val who = ctx.principal?.id ?: "anonymous"
        val now = System.currentTimeMillis()
        val window = windows.compute(who) { _, old ->
            if (old == null || now - old.start >= 1_000) Window(now, 1) else old.also { it.count++ }
        }!!
        if (window.count > 5) throw TooManyRequestsException("slow down: 5 messages a second")
        return next.handle()
    }
}
```

The limit is per principal. Without a guard that sets `ctx.principal`, every anonymous client shares one bucket, so put a guard in front of this gateway.

## Use them on a gateway

```kotlin
@Injectable
class TokenGuard : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        val token = ctx.request.query["token"]?.firstOrNull() ?: throw UnauthorizedException("token required")
        ctx.principal = SimplePrincipal(token, if (token == "admin-token") setOf("ADMIN") else setOf("USER"))
        return true
    }
}

@WebSocketGateway("/chat")
@UseGuards(TokenGuard::class)                                    // authenticates the handshake, so ctx.principal is set
@UseInterceptors(MessageTiming::class, MessageRateLimit::class)
class ChatGateway {
    @SubscribeMessage("shout")
    fun shout(text: String): String = text.uppercase()             // the return value is the acknowledgement
}
```

## The client

```js
const ws = new WebSocket("ws://localhost:8080/chat?token=admin-token");
ws.onopen = () => ws.send(JSON.stringify({ event: "shout", data: "hello" }));
ws.onmessage = (m) => { const { event, data } = JSON.parse(m.data); console.log(event, data); };   // "shout" "HELLO"
```

## When a limit is hit

The sender receives an `exception` message, and other clients are unaffected:

```json
{ "event": "exception", "data": { "status": 429, "message": "slow down: 5 messages a second" } }
```

An unexpected error is logged and sent as `{ "status": 500, "message": "Internal server error" }`, and the detail stays on the server.

## Start the WebSocket server

A gateway needs the WebSocket server, which the WebSocket module provides through `forRoot()`. Import it when the application starts, then serve it on your HTTP adapter:

```kotlin
val app = Kest.run<AppModule> { import(WebSocketModule.forRoot()) }
app.http(NettyHttpAdapter(8080)) { useWebSockets() }
```

## Test it

`DocsWebSocketTest` in `examples/platform-tests/src/test/kotlin/plat/DocsExamplesTest.kt` connects a WebSocket client to the gateway above: it checks the acknowledgement, and that the sixth message in one second is refused with status 429.

## Where they attach

The interceptor sees the handshake as its request, the handler name, and the annotations on the handler and gateway, like for HTTP. Attach one to a whole gateway with `@UseInterceptors` on the class, or to a single handler on the method.
''' + more(("Gateways", "websockets/gateways"), ("Interceptors", "concepts/interceptors")))

page("websockets/exception-filters", "Exception filters", "Shape the error a client receives.", '''
When a message handler throws, the gateway answers the sender for you:

| What was thrown | The client receives |
|---|---|
| an `HttpException` (`ForbiddenException`, `BadRequestException`...) | `{"event":"exception","data":{"status":403,"message":"..."}}` |
| something unexpected | `{"event":"exception","data":{"status":500,"message":"Internal server error"}}`, and the real error is logged and sent to [error monitoring](/docs/observability/error-monitoring) |
| an unknown event name | `{"event":"error","data":{"message":"Unknown event 'x'"}}` |
| text that is not JSON, or has no `event` | `{"event":"error","data":{"message":"..."}}` |

The details of an unexpected error never reach the client. Throw the same HTTP exceptions you use in controllers so one vocabulary covers every entry point:

```kotlin
@SubscribeMessage("kick")
fun kick(client: WsClient, userId: String) {
    if ("ADMIN" !in client.attributes["roles"] as Set<*>) throw ForbiddenException("admins only")     // the sender receives status 403
    ...
}
```

Business problems that are *normal* (a name already taken) are often better as a normal **reply message** than as an exception:

```kotlin
@SubscribeMessage("rename") fun rename(client: WsClient, name: String): Map<String, Any> =
    if (names.tryClaim(name)) mapOf("ok" to true) else mapOf("ok" to false, "reason" to "taken")     // the acknowledgement
```

[Exception filters](/docs/concepts/exception-filters) (`@Catch`, `@UseFilters`) use the same pipeline for WebSockets, with fewer WebSocket-specific tests than HTTP.
''' + more(("Gateways", "websockets/gateways"), ("Exception filters", "concepts/exception-filters")))
