from gen_pages_lib import *

# ---------------- WebSockets
ws = open(os.path.join(ROOT, "messaging/websockets.mdx")).read()
ws_body = ws.split("---", 2)[2]
gateways_body = ws_body.split("## Socket.IO")[0].strip()
sio_body = "## Socket.IO" + ws_body.split("## Socket.IO", 1)[1]
page("websockets/gateways", "Gateways", "Real-time connections: rooms, broadcasting, acknowledgements.", '''
A gateway is declared like a controller: `@WebSocketGateway("/chat")` on a class, no `@Injectable`, listed in the module's **`controllers`**.

```kotlin
@Module(controllers = [ChatGateway::class]) class ChatModule
```

''' + gateways_body + more(("Adapters (Socket.IO)", "websockets/adapters"), ("Guards", "websockets/guards"), ("Server-Sent Events", "http/server-sent-events")))
REDIS_ADAPTER = '''

## Several instances: the Redis adapter

With more than one instance behind a load balancer, `server.broadcast(...)` and `server.to("room").emit(...)` only reach the clients connected to **that** instance. Attach an adapter and they reach every instance:

```kotlin
// build.gradle.kts: implementation("io.kest.framework:websocket-redis")
val app = Kest.run<AppModule>()
app.http(adapter) { useWebSockets() }
app.get<WsServer>().useAdapter(RedisWsAdapter("redis.internal", 6379))
```

A client joins a room on the instance it is connected to; a message to that room, sent from any instance, reaches the members on all of them. The sender (`except = client`) is excluded, and an instance ignores its own message when it comes back, so nobody gets a message twice.

- **Carried across instances:** `broadcast` and `to(room).emit`. **Stays on one instance:** `client.send` (a client has one connection), `server.clients()`, `room.size`.
- **At most once.** Redis pub/sub does not store messages: an instance that loses its Redis connection misses what was sent meanwhile, then reconnects by itself. For messages that must not be lost, use a [queue](/docs/messaging/queues).
- Write your own adapter by implementing `WsAdapter` (`publish`, `subscribe`, `close`) over any message bus.
- **Verified** with two instances and a real Redis, over plain WebSocket. Socket.IO clients use the same server methods, but that combination has not been run separately.
'''
page("websockets/adapters", "Adapters", "Plain WebSocket and Socket.IO v4 on the same gateways.", sio_body.replace("## Socket.IO", "The same gateways speak plain WebSocket and **Socket.IO v4**; you write nothing extra.\n\n## Socket.IO", 1) + REDIS_ADAPTER + more(("Gateways", "websockets/gateways")))
def ws_pipe(slug, title, what, example):
    page(slug, title, f"{title} on WebSocket messages.", f'''
Guards, pipes, interceptors and exception filters apply to gateway handlers (`@SubscribeMessage`) the same way as to HTTP routes: the same classes, attached with the same annotations. {what}

```kotlin
{example}
```

For these handlers the "request" a guard or filter sees is the connection's handshake (its query string, headers and cookies), so a token passed as `?token=...` or in `Authorization` can be checked once, when the client connects. The `ExecutionContext` is the same shape as for HTTP ([Execution context](/docs/fundamentals/execution-context)).

<Callout type="gap" title="Check your case">
This is tested for a guard on a gateway (a refused handshake and a role check) and for pipes on message payloads; interceptors and exception filters use the same pipeline but have fewer WebSocket-specific tests. Errors thrown by a handler are sent to the client as an acknowledgement `{{"error": ...}}` rather than an HTTP status.
</Callout>
''' + more(("Gateways", "websockets/gateways"), ("The request pipeline", "faq/request-lifecycle")))
ws_pipe("websockets/exception-filters", "Exception filters", "A filter turns an exception thrown in a message handler into the reply the client gets.", '@WebSocketGateway("/chat") @UseFilters(ChatErrors::class) class ChatGateway { ... }')
ws_pipe("websockets/pipes", "Pipes", "A pipe validates or transforms the payload before the handler sees it.", '@SubscribeMessage("say") fun say(client: WsClient, @UsePipes(ValidationPipe::class) msg: ChatMessage) { ... }   // ChatMessage carries @NotBlank etc.')
ws_pipe("websockets/guards", "Guards", "A guard decides whether a connection may use a gateway.", '@WebSocketGateway("/secure") @UseGuards(QueryTokenGuard::class) class SecureGateway { ... }   // ws://host/secure?token=...')
ws_pipe("websockets/interceptors", "Interceptors", "An interceptor wraps a message handler: timing, logging, changing the reply.", '@WebSocketGateway("/chat") @UseInterceptors(TimingInterceptor::class) class ChatGateway { ... }')

# ---------------- Microservices
def tr(slug, title, desc, body):
    page(slug, title, desc, body + more(("Overview", "messaging/microservices"), ("Transports compared", "messaging/transports")))
tr("microservices/redis", "Redis", "Messages over Redis pub/sub.", '''
```kotlin
app.connectMicroservice(RedisOptions("redis-host", 6379))                 // a service: handlers answer messages
import(ClientsModule.register { client("CACHE", RedisOptions("redis-host", 6379)) })   // in the caller\'s module  // a caller
val total: Int? = client.send("sum", listOf(1, 2, 3))
```
Requests use a reply channel per request; events are published to the pattern's channel. The subscriber **reconnects with a growing pause (0.2 s to 3 s) and subscribes again** after a Redis restart (tested). Use Redis for simple setups; it has no persistence of messages: a service that is down misses them.
''')
tr("microservices/mqtt", "MQTT", "Messages over an MQTT broker (devices, IoT).", '''
```kotlin
app.connectMicroservice(MqttOptions("tcp://broker:1883", username = "svc", password = "..."))
import(ClientsModule.register { client("EVENTS", MqttOptions("tcp://broker:1883")) })   // in the caller\'s module
```
Requests use a reply topic. The connection is automatic-reconnect and **subscriptions are made again on every reconnect** (the session is clean, so the broker forgets them). Good for devices and low-bandwidth links.
''')
tr("microservices/nats", "NATS", "Low-latency request/reply over NATS.", '''
```kotlin
app.connectMicroservice(NatsOptions("nats://nats:4222", queue = "orders"))                   // queue: instances of one service share the work
import(ClientsModule.register { client("ORDERS", NatsOptions("nats://nats:4222")) })   // in the caller\'s module
```
Uses NATS request/reply. Give the instances of a service the same `queue` so each message goes to one of them. The client library reconnects and resubscribes by itself.
''')
tr("microservices/rabbitmq", "RabbitMQ", "Durable queues with RabbitMQ.", '''
```kotlin
app.connectMicroservice(RmqOptions("amqp://user:pass@rabbit:5672", queue = "orders", prefetch = 10, deadLetterExchange = "orders.dlx"))
import(ClientsModule.register { client("ORDERS", RmqOptions("amqp://user:pass@rabbit:5672", queue = "orders")) })   // in the caller\'s module
```
Requests use a `replyTo` queue and a correlation id; the reply queue has a name the client chose, so it **comes back under the same name** after a broker restart. Connection and topology recovery are automatic. `prefetch` limits unacknowledged messages per consumer.
''')
tr("microservices/kafka", "Kafka", "A durable log with replay, over Kafka.", '''
```kotlin
app.connectMicroservice(KafkaOptions("kafka:9092", groupId = "orders-service", fromBeginning = false))
import(ClientsModule.register { client("ORDERS", KafkaOptions("kafka:9092")) })   // in the caller\'s module
```
Requests use a reply topic with a correlation header. **A consumer group that has never read a topic starts at the end** (like NestJS `fromBeginning: false`), so requests sent before the service existed are not replayed; pass `fromBeginning = true` for event processing that needs history. A group with committed offsets resumes where it stopped, and rejoins after a broker restart.
''')
page("microservices/custom-transporters", "Custom transporters", "Add a transport of your own.", '''
A transport is two small interfaces. Messages travel as JSON **envelope strings**; the transport only moves them.

```kotlin
class AmqpLikeServer : MicroserviceTransport {
    override val name = "mine"
    override fun listen(patterns: Set<String>, handler: (String) -> String?) {
        // subscribe to each pattern; for every message string call handler(msg):
        //   a request returns the reply envelope to send back; an event returns null
    }
    override fun close() { ... }
}

class AmqpLikeClient : ClientTransport {
    override val name = "mine"
    override fun connect() { ... }
    override fun request(pattern: String, id: String, dataJson: String, timeout: Duration, headers: Map<String, String>): String = ...   // wait for the reply or throw TimeoutException
    override fun publish(pattern: String, dataJson: String, headers: Map<String, String>) { ... }
    override fun close() { ... }
}

app.microservice(AmqpLikeServer())
```

The envelope helpers (`Envelope.parse(text)`) and the router do the rest: handler lookup, the guard/pipe/interceptor/filter pipeline and encoding. The shared contract test (`TransportContractTest`) runs the same checks against every built-in transport; run it against yours.
''' + more(("Transports compared", "messaging/transports")))
def msvc_pipe(slug, title, text):
    page(slug, title, f"{title} on message handlers.", text + "\n\nThe handler's headers are the message's headers (or gRPC metadata), so a token can ride in a header and be checked by a guard exactly as for HTTP.\n" + more(("Overview", "messaging/microservices"), ("The request pipeline", "faq/request-lifecycle")))
msvc_pipe("microservices/exception-filters", "Exception filters", 'An exception thrown by a `@MessagePattern` handler becomes an error reply (`RpcException` carries a status). Attach an `ExceptionFilter` with `@UseFilters` to shape it, or let the default answer: `{"err": {"message": ..., "status": ...}}` that `client.send` raises as an `RpcException`.\n\n```kotlin\n@UseFilters(PaymentErrors::class) @MessagePattern("charge") fun charge(req: ChargeRequest): Receipt = ...\n```')
msvc_pipe("microservices/pipes", "Pipes", 'Payloads are decoded into your parameter type, and `ValidationPipe` checks its constraint annotations, so a bad message is rejected before the handler runs.\n\n```kotlin\n@MessagePattern("sum") fun sum(@UsePipes(ValidationPipe::class) req: SumRequest): Int = ...\n```')
msvc_pipe("microservices/pre-request-hooks", "Pre-request hooks", 'Anything that must happen before the handler is a **guard**, **pipe** or **interceptor**: they all run on message handlers. For work around every message, register an interceptor for the whole service (`pipeline { useInterceptors(...) }`) instead of repeating it on each handler.\n\n```kotlin\napp.connectMicroservice(TcpOptions(4000)) { useInterceptors(AuditInterceptor::class) }\n```')
msvc_pipe("microservices/guards", "Guards", 'Guards, `@Role` and `@Roles` run on message handlers. The caller identity comes from a header:\n\n```kotlin\n@UseGuards(ServiceTokenGuard::class) @Role("ADMIN") @MessagePattern("admin.reset") fun reset() = "done"\n```')
msvc_pipe("microservices/interceptors", "Interceptors", 'Interceptors wrap message handlers: logging, timing, caching, tracing. They see the pattern as the handler name and the message headers as request headers.\n\n```kotlin\n@UseInterceptors(TimingInterceptor::class) @MessagePattern("sum") fun sum(n: List<Int>) = n.sum()\n```')

# ---------------- Reliability (extracted from the combined page)
R = "platform/reliability"
page("reliability/resilience", "Resilience", "Circuit breakers, bulkheads, time limits, fallbacks and retries.", ext(R, "Resilience (`resilience`)") + more(("Going to production", "reference/production")))
page("reliability/idempotency-keys", "Idempotency keys", "Make a retried POST safe.", ext(R, "Idempotency keys (`idempotency`)") + more(("Transactional outbox", "reliability/transactional-outbox")))
page("reliability/transactional-outbox", "Transactional outbox", "Publish in the same transaction as your data.", ext(R, "Transactional outbox (`outbox`)") + more(("Durable workflows", "reliability/durable-workflows")))
page("reliability/durable-workflows", "Durable workflows", "Multi-step processes that survive restarts.", ext(R, "Durable workflows (`workflow`)") + more(("Transactional outbox", "reliability/transactional-outbox")))
page("reliability/distributed-locks", "Distributed locks", "One holder at a time, across instances.", ext(R, "Distributed locks (`locks`, `locks-redis`)") + more(("Task scheduling", "application/task-scheduling")))

# ---------------- Observability
page("observability/manual-instrumentation", "Manual instrumentation", "Your own spans and metrics.", "## Spans\n\n" + '''
```kotlin
@Traced("price-lookup") open fun lookup(sku: String): Price = ...            // a child span around the method (open class and method)
tracing.span("charge-card") { cardGateway.charge(...) }                       // by hand
log.info("trace ${tracing.currentTraceId()}")                                 // put the trace id in a log line
```

## Metrics

''' + ext("platform/metrics", "Your own") + "\n\n## On methods\n\n" + ext("platform/metrics", "Method decorators") + more(("OpenTelemetry", "platform/opentelemetry"), ("Metrics", "platform/metrics")))
page("observability/distributed-tracing", "Distributed tracing", "Follow one request across services.", '''
A request that arrives with a `traceparent` header **continues the caller's trace**; the response carries it back, and outgoing calls pass it on, so one trace covers every service the request touched.

```kotlin
app.http(adapter) { useTracing(tracing) }                                           // a server span per request
HttpClientModule.register { interceptor(TracingClientInterceptor(tracing)) }      // client spans + the header on outgoing calls
```

```mermaid
sequenceDiagram
  participant C as Caller
  participant A as orders (server span)
  participant B as payments (client span, then its server span)
  C->>A: GET /orders/7 (traceparent)
  A->>B: POST /charge (traceparent)
  B-->>A: 200
  A-->>C: 200 (traceparent)
```

Export with OTLP to any compatible backend (Jaeger, Tempo, Honeycomb, Grafana, Datadog, New Relic). `sampleRatio` keeps a share of new traces; a request that arrives with a sampled context is always kept. See [OpenTelemetry](/docs/platform/opentelemetry) for the setup, and note that ORM queries and messaging transports are not traced yet.
''' + more(("OpenTelemetry", "platform/opentelemetry"), ("Error monitoring", "observability/error-monitoring")))
page("observability/mcp-server", "MCP server", "Expose your application to AI assistants as tools and resources.", ext(R, "MCP server (`mcp`)") + more(("MCP overview", "mcp/overview"), ("Observability overview", "observability/overview")))

# ---------------- FAQ
page("faq/http-adapter", "HTTP adapter", "Which engine, and how to switch.", '''
Netty is the default for production, the JDK server for tests and small services. Switching changes one line:

```kotlin
app.http(NettyHttpAdapter(8080)) { ... }
app.http(JdkHttpAdapter(8080)) { ... }
```

Routes, guards, pipes and filters are identical. Differences: HTTP/2, WebSocket, Socket.IO and the `@NonBlocking` fast path are Netty-only. See [HTTP adapters](/docs/http/http-adapters).
''')
page("faq/keep-alive-connections", "Keep-Alive connections", "How long idle connections stay open.", '''
HTTP/1.1 connections are kept alive by default, which saves a handshake for each request. The Netty engine closes a connection that has been **idle** (no reads or writes) for `idleTimeoutSeconds` (60 by default; `0` never closes idle connections):

```kotlin
NettyHttpAdapter(8080, idleTimeoutSeconds = 120)
```

Set it **longer than your load balancer's idle timeout** (for example, AWS ALB closes idle connections after 60 s by default), so the balancer, not your server, closes first; otherwise a balancer can send a request on a connection the server has just closed, causing occasional 502s. WebSocket connections are exempt (they sit idle by design).
''')
page("faq/global-path-prefix", "Global path prefix", "Put every route under /api.", '''
```kotlin
app.http(adapter) { setGlobalPrefix("/api", exclude = listOf("/health", "/metrics")) }
```

`GET /users` becomes `GET /api/users`; the excluded paths stay where they are. With [versioning](/docs/http/versioning) the prefix comes first: `/api/v1/users`.
''')
page("faq/raw-body", "Raw body", "Read the exact bytes of a request.", '''
Take the request object: `request.body` is the unparsed `ByteArray`. This is what you need to verify a webhook signature, which is computed over the exact bytes.

```kotlin
@Post("/hooks/payments")
fun hook(@Request req: HttpRequest): String {
    verifier.verify({ req.header(it) }, req.body)            // the bytes as received, before any parsing
    val event = Json.parseObject(String(req.body))
    ...
}
```

The body is limited by `maxBodyBytes` (10 MB by default); a larger one is refused with `413`.
''' + more(("Webhooks", "http/webhooks")))
page('faq/https-and-multiple-servers', 'HTTPS & multiple servers', 'TLS in the application, several servers in one process, and an admin port.', r'''**The questions:** *How do I serve HTTPS? Can I also listen on a plain port? Can one application run several servers, such as a public API and an admin port?*

Yes to all three. Every `app.http(...)` call starts one server on the same container, so the servers share the services, the database pools and the shutdown.

## HTTPS in the application

Give the Netty adapter an SSL context, and it serves HTTPS on its port. Read the file names from configuration:

```kotlin
val tls = SslContextBuilder.forServer(
    File(config.getOrThrow("tls.cert")),          // the certificate, with its chain (PEM)
    File(config.getOrThrow("tls.key")),           // its private key (PEM)
).build()

app.http(NettyHttpAdapter(port = config.get("https.port", 8443), sslContext = tls), configure = shared)
```

Keep both files out of the code: put their paths in `.env` or in your platform's secret store. For **HTTP/2 over TLS** build the context with `http2TlsContext(cert, key)` and set `http2 = true`.

For a local trial, `scripts/dev-cert.sh` (in the example application) creates a self-signed certificate for `localhost` with `openssl`. Browsers and `curl` do not trust it, so use `curl -k https://localhost:8443/shop/`. A certificate from Let's Encrypt or your own CA works the same way.

## Several servers in one application

Each `app.http(...)` call has its own adapter, port, middleware and settings. Put the settings you share in one value:

```kotlin
val shared: HttpConfig.() -> Unit = {
    usePipes(ValidationPipe::class)
    useJwks(container.get(JwtService::class))
    serveStatic("/static", config.get("static.dir", "public"))
}

app.http(NettyHttpAdapter(port = 8080), configure = shared)                              // plain HTTP
app.http(NettyHttpAdapter(port = 8443, sslContext = tls), configure = shared)            // HTTPS, the same routes
```

Both servers answer with the same controllers and the same providers. A request to either port is handled by the same code.

### An admin port

Every server gets **every controller**, so a server cannot be limited to some routes by configuration alone. To give a port only a few paths, restrict it with a middleware that answers `404` for everything else:

```kotlin
val adminPaths = setOf("/", "/admin/status")

app.http(NettyHttpAdapter(port = config.get("admin.port", 9090))) {
    useMiddleware(Middleware { request, next ->
        if (request.path in adminPaths) next(request)
        else throw HttpException(HttpStatus.NOT_FOUND, "Not on the admin port")
    })
}
```

A request for `/shop/` on the admin port gets `404`, as if the route did not exist. The port is still the same application, so keep it on a private network or behind a firewall as well.

### A plain port that redirects to HTTPS

A second server whose only job is to send people to HTTPS answers every request with a redirect:

```kotlin
app.http(NettyHttpAdapter(port = 8080)) {
    useMiddleware(Middleware { request, _ ->
        val host = (request.header("host") ?: "localhost").substringBefore(":")
        HttpResponse(301, mapOf("location" to "https://$host:8443${request.path}"))
    })
}
```

## Or terminate TLS outside the application

Most deployments put a **load balancer, ingress or reverse proxy** in front (nginx, Caddy, a cloud load balancer). It holds the certificates, renews them and speaks HTTPS to the world, while Kest listens on plain HTTP inside the private network. This is simpler to operate, with one place for certificates, and is the common choice. Make sure the proxy forwards the original host and scheme (`X-Forwarded-Host`, `X-Forwarded-Proto`), and that Kest's idle timeout is longer than the proxy's ([Keep-Alive connections](/docs/faq/keep-alive-connections)).

## Checklist

- Certificates expire: automate renewal, and reload or restart after it.
- Send [security headers](/docs/security/security-headers), including HSTS.
- Never serve cookies with `secure = false` on a public site.
- Keep an admin port off the public network.

## Read more

- [Static files](/docs/recipes/serve-static)
- [Security headers](/docs/security/security-headers)
- [HTTP adapters](/docs/http/http-adapters)
- [Going to production](/docs/reference/production)''')
page("faq/hybrid-application", "Hybrid application", "HTTP and message transports in one process.", ext("messaging/microservices", "Hybrid applications") + more(("Microservices overview", "messaging/microservices")))
page("faq/request-lifecycle", "Request lifecycle", "What happens to a request, in order.", '''
```mermaid
flowchart TD
  A[Request arrives] --> B[Middleware]
  B --> C[Routing]
  C --> D[Guards]
  D --> E[Interceptors, before]
  E --> F[Pipes and parameter binding]
  F --> G[Handler]
  G --> H[Interceptors, after]
  H --> I[Response]
  D -. exception .-> X[Exception filters]
  F -. exception .-> X
  G -. exception .-> X
  X --> J[Controller advice, then the default error]
  J --> I
```

1. **Middleware** (global, then for the matching routes) sees every request, even a 404.
2. **Guards** (global, controller, handler) allow or refuse.
3. **Interceptors** (global, controller, handler) run before the handler.
4. **Pipes** transform and validate each bound parameter.
5. The **handler** runs on a virtual thread (or the I/O thread when `@NonBlocking`).
6. **Interceptors** see the result on the way out.
7. An **exception** anywhere goes to the exception filters (handler, controller, global), then controller advice, then the default JSON error.

''' + ext("architecture", "Life of an HTTP request") + more(("The request pipeline", "faq/request-lifecycle")))
page("faq/common-errors", "Common errors", "The start-up and build errors you will meet, and what they mean.", '''
## `ProviderNotFoundException: No provider registered for X`
Something asked for `X` and no module provides it. Add it to the `providers` of a module that is imported, or, if it is built from configuration (a database, a secret), import the module that creates it: `import(OrmModule.forRoot { ... })`.

## `[ksp] A (in M) needs B, but it is not visible in M`
The build-time check found that `A` depends on `B` and no module in `M`'s imports provides it. Export `B` from the module that owns it (`exports = [B::class]`) and import that module, or list `B` in `M`'s own `providers`.

If `B` is registered at start-up by a dynamic module (a `forRoot` you call in `Kest.run`), the build cannot see it. The framework's own services, `ConfigService`, `JwtService` and `HttpClients`, are marked `@Provided` and need nothing. For your own service, mark its class `@Provided`, or inject it with `by inject<B>()` instead of the constructor.

## `Annotation argument must be a compile-time constant` (in `@Module(imports = [...])`)
`imports` takes module classes only, and the processor reads it when the code compiles. A dynamic module such as `JwtModule.forRoot { ... }` is a call, so it cannot go there. Register it in `Kest.run` instead: `Kest.run<AppModule> { import(JwtModule.forRoot { ... }) }`. See [Dynamic modules](/docs/fundamentals/dynamic-modules).

## `DuplicateProviderException: More than one provider registered`
Two modules provide the same type. Remove one, or give one a different token.

## `CircularDependencyException: A -> B -> A`
Break the cycle with `by inject()` on one side ([Circular dependency](/docs/fundamentals/circular-dependency)).

## `@Entity X must be a data class`
The generated mapper uses the constructor and `copy()`. Make the entity a `data class` (or a Java record/class).

## `@Entity X needs exactly one @Id property`
Mark one constructor property `@Id`. (An annotation on a base class's property is not inherited: put it on the entity's own constructor property.)

## `@Locked` / `@Retry` / `@Transactional` does nothing
Method decorators work through a generated subclass: the class **and the method must be `open`**, and the call must come from another bean (a call to `this.method()` bypasses it).

## `The schema declares scalar X but nothing implements it`
Register it in the GraphQL options with `scalar(...)`, or use one of the ready-made ones (`DateTime`, `Date`, `Long`, `BigDecimal`, `UUID`, `JSON`).

## `InvalidPagingException: Cannot sort by 'x'`
The sort named something that is not a stored property of the entity. The message lists the sortable ones. From HTTP it is a `400`.

## Database tests skipped, or `Connection is not available`
Connection pools leaked across tests, or the database's connection limit was reached. Close the `Orm` after each test class and raise `max_connections` on the test database.

## `No provider registered for io.kest.http.Codec`
Import a JSON module: `imports = [JacksonJsonModule::class]`.
''' + more(("Circular dependency", "fundamentals/circular-dependency"), ("Going to production", "reference/production")))
page("faq/version-compatibility", "Version compatibility", "What Kest is built and tested with.", '''
| | Version |
|---|---|
| JDK | **21 or newer** (virtual threads); built and tested on 21 |
| Kotlin | 2.3.21, with KSP 2.3.13 |
| Gradle | 9.9.1 (the wrapper in the repository); Gradle 9 needs Kotlin 2.3 or newer to publish |
| Netty | 4.2 |
| Jackson | 2.18 (when using `json-jackson`) |
| graphql-java | 22.3 |
| Databases tested | PostgreSQL 16, MySQL 8.0, MongoDB 7 (replica set) |
| Brokers tested | Redis 7, NATS 2.10, MQTT (Mosquitto 2), RabbitMQ 3.13, Kafka |

The processor is a Kotlin Symbol Processing (KSP) plugin, so the build is Gradle with the Kotlin and KSP plugins applied, including for Java sources ([Using Kest from Java](/docs/guides/java)). All Kest artifacts share one version through the `bom`.
''' + more(("Getting started", "getting-started"), ("Using Kest from Java", "guides/java")))
print("p4 done")
