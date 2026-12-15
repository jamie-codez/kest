import os
from gen_pages_lib import *
for slug in ["messaging/microservices", "messaging/transports"]:
    f = os.path.join(ROOT, slug + ".mdx")
    if os.path.exists(f) and MARK not in open(f).read(): os.remove(f)

page("messaging/microservices", "Overview", "Let services talk to each other through messages instead of HTTP calls.", '''
A large system is often several **services** (orders, payments, shipping). They need to talk. You can use HTTP, but a **message-based** style has advantages: the services do not need to know each other's address, a message can wait while a service restarts, and one message can reach many services. `microservices` is `@nestjs/microservices`: services talk by sending **messages** through a **transport** (a message broker, or a TCP connection).

Two kinds of message:

| Kind | Meaning | You get |
|---|---|---|
| **Message** (request/reply) | "compute this and answer me" | a reply (or an error) |
| **Event** (fire and forget) | "this happened" | nothing; any number of services may react |

```mermaid
flowchart LR
  O[Orders service] -- "send('charge', order)  → reply" --> P[Payments service]
  O -- "emit('order.created', order)" --> B((Broker))
  B --> M[Mail service]
  B --> S[Stock service]
```

## Handling messages

```kotlin
@Injectable
class MathHandlers {
    @MessagePattern("sum") fun sum(numbers: List<Int>): Int = numbers.sum()                       // request/reply
    @MessagePattern("greet") fun greet(name: String, ctx: MessageContext) = "hello $name via ${ctx.transport}"
    @EventPattern("order.created") fun onOrder(e: OrderCreated) { /* no reply */ }               // event
    @Role("ADMIN") @MessagePattern("admin.reset") fun reset() = "done"
}
```

A handler is a normal method on a provider. Its **pattern** (`"sum"`) is the message's name. Handlers are found at build time (the same `@Discoverable` mechanism as `@Cron`). The parameter is the **payload**, decoded with the application's codec (and validated if you use a pipe); a `MessageContext` parameter gives the transport and pattern.

Start serving with a transport (see [Transports compared](/docs/messaging/transports)):

```kotlin
val app = Kest.run<AppModule>(args)
app.connectMicroservice(TcpOptions(4000))       // or RedisOptions, NatsOptions, KafkaOptions, RmqOptions, MqttOptions
```

## Calling

```kotlin
import(ClientsModule.register { client("SHOP", TcpOptions(4000)) })   // in the caller\'s module     // one client per service you call
val total: Int? = client.send("sum", listOf(1, 2, 3))           // waits for the reply (10 s by default); null when the handler returned null
client.emit("order.created", OrderCreated("o1"))                // fire and forget
```

`send<T>(pattern, data, timeout, headers)` waits for the answer and throws **`RpcException`** if the handler failed (with its `status`) or nobody answered in time (status **408**). `ClientProxy.headers["authorization"] = "Bearer ..."` adds headers to every message.

## The pipeline applies

Guards, `@Role`, interceptors, filters and pipes run on message handlers **exactly as on HTTP routes**: [Guards](/docs/microservices/guards), [Pipes](/docs/microservices/pipes), [Interceptors](/docs/microservices/interceptors), [Exception filters](/docs/microservices/exception-filters). What a guard sees as request headers are the message's headers (or gRPC metadata), so a token can ride along with the message.

## Starting a microservice

NestJS `NestFactory.createMicroservice` is `createMicroservice`: a container without HTTP, listening on one transport.

```kotlin
fun main() {
    val service = createMicroservice<AppModule>(TcpOptions(port = 4000))   // or KafkaOptions, RmqOptions, NatsOptions, MqttOptions, RedisOptions
    service.listen()
    service.await()                                                        // returns after close(), e.g. on SIGTERM
}
```

Every transport has an options class (NestJS `MicroserviceOptions`), with the settings you would give NestJS: hosts, ports, the consumer group, the queue, retry attempts and delays for the first connection, and the handler retry for events.

## Hybrid applications

One container serves HTTP and one or more microservice transports at once, sharing providers. Connect the transports, then start them all, as NestJS's `connectMicroservice` and `startAllMicroservices` do:

```kotlin
val app = Kest.run<AppModule>(args)
app.connectMicroservice(RedisOptions("redis", 6379))
app.connectMicroservice(TcpOptions(port = 4000))
app.startAllMicroservices()
app.http(NettyHttpAdapter(8080))
```

## Clients, asynchronous calls and registration

`ClientsModule.register { client("SHOP", TcpOptions(4000)) }` gives you a `ClientProxy` by name. `ClientsModule.registerAsync { resolver -> ... }` builds the clients from the container, for example from configuration. A proxy offers `send` (blocking), `ask` (suspends, so a coroutine waits without holding a thread), `sendAsync` (a future) and `emit` (fire and forget). A pattern can be a string or an object, `mapOf("cmd" to "sum")`, matched by content as in NestJS.

```kotlin
val total: Int? = shop.ask("sum", listOf(1, 2, 3))           // in a suspend function
shop.emit("order.placed", OrderPlaced("o1", 42))
```

## Request/reply or events?

- **Request/reply** when the caller needs the answer to continue (check the price, charge the card). The caller waits, and a slow or dead service shows up as a timeout: protect it with [resilience](/docs/reliability/resilience).
- **Events** when the sender does not care who reacts (an order was placed). Use the [transactional outbox](/docs/reliability/transactional-outbox) so the event is never lost or sent for a rolled-back change.

## When the broker restarts

A server and a client that are already connected carry on by themselves when the broker restarts; nothing needs restarting. This is tested against the real brokers: each is restarted with `docker restart` while a server and client are connected.

| Transport | How it recovers |
|---|---|
| Redis | the subscriber reconnects with a growing pause (0.2 s up to 3 s) and subscribes again |
| NATS | the client library reconnects and resubscribes |
| MQTT | automatic reconnect, and subscriptions are made again on every reconnect (the session is clean, so the broker forgot them) |
| RabbitMQ | automatic connection and topology recovery; messages that were not acknowledged come back, marked as redelivered; the reply queue has a name the client chose, so it comes back under the same name |
| Kafka | the consumer is supervised: if it fails it is closed and created again, and resumes from its last committed offset |

Requests made while the broker is down fail with a timeout (408) rather than waiting for ever, so retry in the caller (`@Retry`).

## Concurrency and delivery

For what each transport promises, what a handler can see about its message, and how failures are retried and dead-lettered, see [Delivery and dead letters](/docs/microservices/delivery).

Each message is handled on its own virtual thread, so handlers run in parallel and must be thread-safe. Delivery depends on the transport: TCP and the request/reply brokers answer each request once; Kafka, RabbitMQ and MQTT are **at least once** when the handler fails and the message is redelivered, so make handlers **idempotent** ([Idempotency keys](/docs/reliability/idempotency-keys)).

<Callout type="gap" title="Limits">
- **Streaming responses**: on the message-broker transports a request gets **one** reply; there is no stream of replies (gRPC streams, see [gRPC](/docs/messaging/grpc)).
- **Cluster failover**: recovery is tested by restarting a **single** broker under a connected server and client, not by failing over inside a broker cluster, and messages sent while the broker is down are not queued by the client: they time out.
- **Interop with NestJS**: the TCP and Redis wire formats follow NestJS's, but the services were never run against a real NestJS peer.
- **Serializers**: the wire format is the NestJS envelope in JSON; a custom serializer per transport is not in this release.
- **gRPC stubs**: `GrpcClient` calls a service by its name and method name, with your own message classes. Generated typed stubs are not in this release.
- Errors in handlers are reported to [error monitoring](/docs/observability/error-monitoring) (`source=microservice`); trace context is not propagated through brokers yet.
</Callout>
''' + more(("Transports compared", "messaging/transports"), ("Hybrid application", "faq/hybrid-application"), ("gRPC", "messaging/grpc")))

page("messaging/transports", "Transports compared", "Choose how your services' messages travel.", '''
A **transport** is the road the messages travel on: a plain TCP connection, or a message **broker** (a server that receives messages and delivers them). Your handlers do not change when you switch: you change the module you import and the connection options.

| Package | Server | Client | Reply mechanism |
|---|---|---|---|
| `microservices` | `TcpServer(port)` | `TcpClient(host, port)` | the same connection |
| `microservices-redis` | `RedisServer` | `RedisClient` | a reply channel per request |
| `microservices-nats` | `NatsServer` | `NatsClient` | NATS request/reply |
| `microservices-mqtt` | `MqttServer` | `MqttClientTransport` | a reply topic |
| `microservices-rabbitmq` | `RabbitServer` | `RabbitClient` | `replyTo` queue and correlation id |
| `microservices-kafka` | `KafkaServer` | `KafkaClient` | a reply topic with a correlation header |
| `microservices-grpc` | `app.grpc(port, schema)` | `GrpcClient` | the call itself, see [gRPC](/docs/messaging/grpc) |

`app.connectMicroservice(options)` and `app.startAllMicroservices()` start serving; `ClientsModule.register { client(name, options) }` calls. Each options class takes the broker's address and group or queue names; see each page.

One contract (request and reply, events, errors, guards, roles, interceptors, filters, pipes) runs against **every** transport with real brokers, so they behave the same.

```mermaid
flowchart LR
  C[ClientProxy.send] -->|pattern + payload + headers| T[(Transport)]
  T --> S[Server]
  S --> P[Guards, pipes, interceptors, filters]
  P --> H["@MessagePattern handler"]
  H -->|reply| T
  T --> C
```

## Which one?

| Choose | When |
|---|---|
| **TCP** | two services you control, nothing else to run |
| **Redis** | you already run Redis and want something simple (no message persistence) |
| **NATS** | low-latency request/reply, many small messages, queue groups for load sharing |
| **RabbitMQ** | reliable queues, routing, work distribution with acknowledgements |
| **Kafka** | a durable log you can **replay**, very high volume, event streams |
| **MQTT** | devices and low-bandwidth links |
| **gRPC** | typed calls with a `.proto` contract, streaming, many languages |

When unsure, start with what your team already operates. Nothing in your handlers is tied to the choice.

**Where a new service starts reading (Kafka).** A consumer group that has never read a topic starts at the **end**, like NestJS's `fromBeginning: false`, so requests and events sent before the service existed are not replayed (replaying old requests would answer callers that are long gone). Pass `fromBeginning = true` for event processing that needs history.

<Callout type="note" title="Restarts are tested">
Each broker is restarted under a connected server and client, and both carry on without being restarted. See [Overview](/docs/messaging/microservices).
</Callout>

<Callout type="gap" title="Not verified">
Failover inside a broker cluster; running against a NestJS peer; and TLS or authentication options beyond what each client library accepts as connection settings.
</Callout>
''' + more(("Overview", "messaging/microservices"), ("Custom transporters", "microservices/custom-transporters")))

SERVICE_CODE = """@Injectable
class OrderHandlers(private val orders: OrderRepository) {
    @MessagePattern("orders.find") fun find(id: String): Order? = orders.find(id)              // a request: the reply goes back to the caller
    @EventPattern("orders.placed") fun onPlaced(e: OrderPlaced) { orders.markPlaced(e.id) }    // an event: nothing comes back
}

@Module(imports = [JacksonJsonModule::class], providers = [OrderHandlers::class, OrderRepository::class])
class OrdersModule"""

CALLER_CODE = """@Injectable
class OrderClient(private val clients: Clients) {
    fun find(id: String): Order? = clients["ORDERS"].send<Order>("orders.find", id)   // a request: waits for the reply
    fun placed(e: OrderPlaced) = clients["ORDERS"].emit("orders.placed", e)           // an event: nothing comes back
}

@Module(imports = [JacksonJsonModule::class], providers = [OrderClient::class])
class ApiModule"""

def transport_body(dep, service_opts, caller_opts, table, extra=""):
    return (
        "## Install\n\n```kotlin\ndependencies {\n    implementation(\"com.github.jamie-codez.kest:" + dep + "\")\n}\n```\n\n"
        "## Configure\n\n" + table + "\n\n"
        "## Declare the service\n\nThe handlers are the same for every transport. In the service's own process:\n\n```kotlin\n" + SERVICE_CODE + "\n```\n\n"
        "Start it. `listen()` starts the transport and `await()` keeps the process running:\n\n"
        "```kotlin\nfun main() {\n    createMicroservice<OrdersModule>(" + service_opts + ").listen().await()\n}\n```\n\n"
        "## Call it from another service\n\nThe caller registers a named client for the same transport, once, and injects `Clients`:\n\n"
        "```kotlin\n" + CALLER_CODE + "\n\n"
        "Kest.run<ApiModule> {\n    import(ClientsModule.register { client(\"ORDERS\", " + caller_opts + ") })\n}\n```\n"
        + extra)

def broker(slug, title, what, how, dep, service_opts, caller_opts, table, notes, choose, extra=""):
    page(slug, title, what, how.strip() + "\n\n" + transport_body(dep, service_opts, caller_opts, table, extra) + "\n" + notes.strip() + "\n\n## When to choose it\n\n" + choose.strip() + "\n\n"
         "Your handlers are the same on every transport: see [Overview](/docs/messaging/microservices). Compare all of them in [Transports compared](/docs/messaging/transports).\n"
         + more(("Overview", "messaging/microservices"), ("Transports compared", "messaging/transports")))

HYBRID_TCP = """

## Hybrid: HTTP and messages in one process

A web application that also serves messages starts the transport next to its HTTP server:

```kotlin
val app = Kest.create<OrdersModule>()
app.connectMicroservice(TcpOptions(port = 4000, host = "0.0.0.0"))   // as many transports as you need
app.startAllMicroservices()
```
"""

broker("microservices/tcp", "TCP", "Use plain TCP between services, with no broker to run.",
 "**TCP** is the default transport: a service listens on a port and its callers connect to it directly. There is nothing to install beyond Kest, which makes it the simplest way to start, and it is what the examples and tests use.",
 "microservices", 'TcpOptions(port = 4000, host = "0.0.0.0")', 'TcpOptions(4000, "orders-host")',
 "| Option | Default | Meaning |\n|---|---|---|\n| `port` | required | the port the service listens on (the caller uses it to connect) |\n| `host` | `0.0.0.0` | the address to listen on (server) or to connect to (client) |\n| `retryAttempts` | `0` | how many times a failed connection is retried |\n| `retryDelay` | 1 second | the pause between those retries |",
 """## What the transport guarantees

- Requests and their replies travel on the connection between the two services; the reply is matched to its request.
- Events are fire and forget: the handler runs, and the caller gets nothing back.
- **Nothing is stored.** A message sent while the service is down is not delivered. For messages that must wait, use a broker transport such as [RabbitMQ](/docs/microservices/rabbitmq) or [Kafka](/docs/microservices/kafka).
- A caller that cannot connect retries as `retryAttempts` and `retryDelay` say.""",
 "Two services you control and nothing else to run: development, small systems, and the first version of a split. Move to a broker when messages must wait for a service that is down, or when several consumers must share the work.",
 HYBRID_TCP)

broker("microservices/redis", "Redis", "Use Redis pub/sub as the transport.",
 "**Redis** is a fast in-memory server, and its *publish/subscribe* feature can carry messages. If you already run Redis for caching or sessions, this transport needs nothing new.",
 "microservices-redis", 'RedisOptions(host = "redis", port = 6379, password = System.getenv("REDIS_PASSWORD"))', 'RedisOptions("redis", 6379)',
 "| Option | Default | Meaning |\n|---|---|---|\n| `host` | `localhost` | the Redis server |\n| `port` | `6379` | its port |\n| `password` | none | the password, if the server requires one |\n| `handlerRetry` | none | retries for event handlers (requests are never retried) |",
 """## What the transport guarantees

- Requests use a **reply channel per request**; events are published to the pattern's channel.
- The subscriber **reconnects with a growing pause (0.2 s to 3 s) and subscribes again** after a Redis restart (tested).
- **Pub/sub does not store messages.** If a service is down or disconnected when a message is published, it never receives it. For work that must not be lost, use a [queue](/docs/messaging/queues) (on Redis, durable) or RabbitMQ or Kafka.
- Every subscriber to a pattern gets the message: with several instances of one service **each** handles events. (NATS queue groups and Kafka consumer groups share the work instead.)""",
 "Simple setups, development, notifications where a lost message is acceptable. Not for must-not-lose work.")

broker("microservices/nats", "NATS", "Use NATS for fast request/reply and load sharing.",
 "**NATS** is a small, very fast message server with request/reply built in. It is popular in microservice systems because it is simple to run and has very low latency.",
 "microservices-nats", 'NatsOptions(url = "nats://nats:4222", queue = "orders")', 'NatsOptions("nats://nats:4222")',
 "| Option | Default | Meaning |\n|---|---|---|\n| `url` | `nats://localhost:4222` | the server (or several, comma separated) |\n| `queue` | none | the queue group: instances that share a name share the work |\n| `retryAttempts` | `0` | retries for the first connection |\n| `retryDelay` | 1 second | the pause between those retries |\n| `handlerRetry` | none | retries for event handlers |",
 """## What the transport guarantees

- Requests use NATS's own **request/reply**.
- Give the instances of a service the same **`queue`** name: each message then goes to **one** of them (load balancing). Without it, every instance would receive every message.
- The client library **reconnects and resubscribes** by itself after a restart (tested).
- Core NATS does not store messages: a message sent while no subscriber is connected is lost (for persistence NATS has JetStream, which this transport does not use).""",
 "Low-latency calls between services, many small messages, simple operations.")

broker("microservices/mqtt", "MQTT", "Use MQTT, the lightweight protocol of devices.",
 "**MQTT** is a very light publish/subscribe protocol designed for **devices** (sensors, vehicles, phones) and unreliable or low-bandwidth networks. Brokers include Mosquitto and EMQX.",
 "microservices-mqtt", 'MqttOptions(url = "tcp://broker:1883", username = "svc", password = System.getenv("MQTT_PASSWORD"))', 'MqttOptions("tcp://broker:1883")',
 "| Option | Default | Meaning |\n|---|---|---|\n| `url` | `tcp://localhost:1883` | the broker (`ssl://` for TLS) |\n| `username`, `password` | none | the broker's credentials |\n| `retryAttempts` | `0` | retries for the first connection |\n| `retryDelay` | 1 second | the pause between those retries |\n| `handlerRetry` | none | retries for event handlers |",
 """## What the transport guarantees

- Requests use a **reply topic**.
- The connection reconnects automatically and **subscriptions are made again on every reconnect** (the session is clean, so the broker forgets them).
- Messages are handled **at least once** at the quality levels used; make handlers idempotent.
- Use authentication (`username`, `password`) and TLS (`ssl://`) on any broker reachable from outside.

## Payloads and the MQTT context

A handler's payload is decoded into its parameter's type, whatever it is: a list, an object (decoded into a data class), or one field of the payload with `@Payload("field")`. To learn which topic a message came in on, and its quality of service and retain flag, ask for the context: with `@Ctx` or `@Context` on the parameter, or by declaring the parameter as `MqttContext`.

```kotlin
data class NotificationQuery(val userId: String = "", val limit: Int = 20)
data class Notification(val id: String = "", val text: String = "")

@Handler
class NotificationHandler {
    // the payload is a list of ids; @Ctx gives the MQTT context of the message
    @MessagePattern("getNotifications")
    fun getNotifications(@Payload() ids: List<Int>, @Ctx() context: MqttContext): List<Notification> =
        ids.map { Notification("n$it", "notification $it from ${context.topic} at qos ${context.qos}") }

    // the payload is an object, decoded into the DTO; the context is asked for by its type
    @MessagePattern("searchNotifications")
    fun searchNotifications(@Payload() query: NotificationQuery, context: MqttContext): List<Notification> =
        listOf(Notification(query.userId, "up to ${query.limit} for ${context.topic}"))
}
```

The caller sends the same payloads. It gets the reply typed, as on every transport:

```kotlin
@Injectable
class NotificationClient(private val clients: Clients) {
    fun getNotifications(ids: List<Int>): List<Notification>? = clients["NOTIFY"].send<List<Notification>>("getNotifications", ids)
    fun search(query: NotificationQuery): List<Notification>? = clients["NOTIFY"].send<List<Notification>>("searchNotifications", query)
}
```

The context is a property of the **incoming message**, so it is only available to the handler that receives it. The caller does not get the broker's context back, and the reply is the handler's return value.""",
 "IoT, devices, mobile, links with poor connectivity. For service-to-service traffic inside a data centre, NATS, RabbitMQ or Kafka are usually better.")

broker("microservices/rabbitmq", "RabbitMQ", "Use RabbitMQ for reliable queues.",
 "**RabbitMQ** is a mature message broker built around **queues**: a message waits in a queue until a consumer takes it and acknowledges it. It is a good fit when messages must not be lost and work should be shared fairly.",
 "microservices-rabbitmq", 'RmqOptions(uri = "amqp://user:pass@rabbit:5672", queue = "orders", prefetch = 10, deadLetterExchange = "orders.dlx")',
 'RmqOptions("amqp://user:pass@rabbit:5672", queue = "orders")',
 "| Option | Default | Meaning |\n|---|---|---|\n| `uri` | `amqp://guest:guest@localhost:5672` | the broker |\n| `queue` | required | the queue this service consumes; the caller names the same queue |\n| `prefetch` | `10` | unacknowledged messages per consumer, so a slow handler is not flooded |\n| `deadLetterExchange` | none | where messages that failed for good are routed (without it they are dropped) |\n| `requeueOnFailure` | `false` | put a failed message back on the queue instead (a poison message then loops) |\n| `retryAttempts`, `retryDelay` | `0`, 1 second | retries for the connection, and event handlers |",
 """## What the transport guarantees

- Requests use a **`replyTo` queue and a correlation id**; the reply queue has a name the client chose, so it **comes back under the same name** after a broker restart.
- **Connection and topology recovery are automatic.**
- A message is acknowledged after its handler has finished and its answer has been published. A handler that fails for good sends the message to the dead-letter exchange.
- Messages are **at least once**: a handler that fails or a service that dies mid-message causes redelivery (marked `redelivered` in the context). Make handlers idempotent.
- All instances of a service use the same `queue`: each message goes to one of them.""",
 "Reliable work distribution, task queues between services, when you need acknowledgements and persistence.")

broker("microservices/kafka", "Kafka", "Use Kafka for a durable, replayable stream of events.",
 "**Kafka** is a distributed **log**: messages are appended to a *topic* and kept for days or forever. Consumers read at their own pace and can **replay** history. It handles very high volume and is the usual backbone for event streaming.",
 "microservices-kafka", 'KafkaOptions(brokers = "kafka:9092", groupId = "orders-service", fromBeginning = false)', 'KafkaOptions("kafka:9092")',
 "| Option | Default | Meaning |\n|---|---|---|\n| `brokers` | `localhost:9092` | the bootstrap servers |\n| `groupId` | `kest-service` | the consumer group: instances of one service share a group and so the work |\n| `fromBeginning` | `false` | a group that has never read a topic starts at its end; `true` starts at the first message |\n| `deadLetterSuffix` | `.dlq` | a failed event is copied to the topic with this suffix |\n| `retryAttempts`, `retryDelay` | `0`, 1 second | retries for the first connection, and for event handlers |",
 """## What the transport guarantees

- Requests use a **reply topic with a correlation header**.
- A service reads as part of a **consumer group** (`groupId`); instances of one service share the work, and each group sees every message.
- **A consumer group that has never read a topic starts at the end** (like NestJS `fromBeginning: false`), so requests sent before the service existed are not replayed. Pass `fromBeginning = true` for event processing that needs the history.
- A failed event is retried, then copied to `<topic><deadLetterSuffix>` and committed, so one bad message cannot block its partition.
- The consumer group rejoins after a broker restart (tested for a single broker; cluster failover is not tested).
- Delivery is **at least once**: make handlers idempotent.""",
 "Event streaming, analytics pipelines, audit logs, anything where you want to keep and replay events. For simple request/reply it is heavier than NATS or RabbitMQ.")


page("microservices/guards", "Guards", "Protect message handlers.", '''
[Guards](/docs/concepts/guards), `@Role` and `@Roles` run on message handlers exactly as they do on HTTP routes. A message has no HTTP headers, so the caller's credentials travel in **message headers**. The guard reads them with `ctx.request.header(...)`, the same call it makes for an HTTP request.

## A guard that checks a token in a message header

```kotlin
@Injectable
class TokenGuard : Guard {
    private val principals = mapOf(
        "admin-token" to SimplePrincipal("ops", setOf("ADMIN")),
        "user-token" to SimplePrincipal("alice", setOf("USER")),
    )

    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        val token = ctx.request.header("x-token") ?: throw UnauthorizedException("token required")
        ctx.principal = principals[token] ?: throw UnauthorizedException("invalid token")
        return true
    }
}

@Injectable
@UseGuards(TokenGuard::class)
class OrdersService {
    @MessagePattern("orders.list") fun list(): List<String> = listOf("1042", "1043")

    @Role("ADMIN") @MessagePattern("orders.refund")
    fun refund(orderId: String): String = "refunded $orderId"
}
```

## Calling it

```kotlin
val client = ClientProxy(TcpClient("orders.internal", 4000), { codec }, Duration.ofSeconds(5))   // codec: the Codec from your container

// default headers go out with every message, like a bearer token on an HTTP client
client.headers["x-token"] = "user-token"

client.send<List<String>>("orders.list")       // ["1042", "1043"]
client.send<String>("orders.refund", "1042")   // RpcException, status 403: refunding needs ADMIN
```

For a single call, pass the headers to `send` instead: `client.send<String>("orders.refund", "1042", headers = mapOf("x-token" to "admin-token"))`.

| The message | What the caller gets |
|---|---|
| no `x-token` header | `RpcException` with `status` 401 |
| an unknown token | `RpcException` with `status` 401 |
| `user-token` on `orders.refund` | `RpcException` with `status` 403, because of `@Role("ADMIN")` |
| `admin-token` on `orders.refund` | `"refunded 1042"` |

## One guard for every handler

```kotlin
val running = app.connectMicroservice(TcpOptions(4000)) {
    useGuards(TokenGuard::class)          // every @MessagePattern and @EventPattern handler of this service
}
```

## Events have no reply

An `@EventPattern` handler has no caller to answer, so a refused event cannot send a 401 or 403 back. Decide in the guard what a refused event means for your system: log it, or park it for review.

## Testing it

`examples/microservices-tests/src/test/kotlin/ms/PipelineTest.kt` runs this flow over TCP: a call with no token, a call with the wrong role, the default header, and an ADMIN call.

Anything that can publish to the broker can send messages, so also **secure the broker** (credentials, network rules, TLS), and give each service only the topics it needs.
''' + more(("Overview", "messaging/microservices"), ("Guards", "concepts/guards")))

page("microservices/pipes", "Pipes", "Validate message payloads.", '''
A message's payload is decoded into your parameter type, then a [pipe](/docs/concepts/pipes) runs on it before the handler. `ValidationPipe` checks the constraint annotations on the type, so a bad message is rejected **before** your code sees it. The same pipe guards HTTP requests: see [Validation](/docs/http/validation).

## Validate a payload

```kotlin
import io.kest.validation.NotBlank
import io.kest.validation.Size

class RegisterDto(@NotBlank val name: String = "", @Size(min = 3) val code: String = "")

@Injectable
class UsersService {
    @MessagePattern("users.register")
    fun register(dto: RegisterDto): String = "registered ${dto.name}"
}
```

Turn the pipe on for every handler of the service:

```kotlin
val running = app.connectMicroservice(TcpOptions(4000)) {
    usePipes(ValidationPipe::class)
}
```

Or for one handler. `@UsePipes` goes on the handler (or its class), not on a parameter:

```kotlin
@UsePipes(ValidationPipe::class)
@MessagePattern("users.register")
fun register(dto: RegisterDto): String = "registered ${dto.name}"
```

## What the caller gets

```kotlin
try {
    client.send<String>("users.register", RegisterDto(name = "", code = "x"))
} catch (e: RpcException) {
    println(e.status)    // 400: the name is blank and the code is shorter than 3 characters
}
```

## A custom pipe

A pipe receives each argument after it is read and converted. Return the value to pass on, or throw an `HttpException` to reject the message:

```kotlin
@Injectable
class TrimStrings : Pipe {
    override fun transform(value: Any?, meta: ArgumentMetadata): Any? =
        if (meta.type.classifier == String::class) (value as? String)?.trim() else value
}

@UsePipes(TrimStrings::class)
@MessagePattern("users.find")
fun find(name: String): String = "found $name"
```

Calling `find` with `"  alice "` gives the handler `"alice"`.

## Test it

`DocsPipesInterceptorsTest` in `examples/microservices-tests/src/test/kotlin/ms/` runs the per-handler `ValidationPipe`, the custom pipe, and the interceptors on this page, over TCP.

## Events

An `@EventPattern` handler has no caller to answer, so a rejected event cannot send an error back. Validate events too, and decide in the handler what a bad event means for your system.

## Don't trust the sender

Your other services are yours, but a bug or an old version can send anything. A pipe is the place to check that a message has the shape you expect.
''' + more(("Overview", "messaging/microservices"), ("Pipes", "concepts/pipes")))

page("microservices/interceptors", "Interceptors", "Time, log or cache message handlers.", '''
[Interceptors](/docs/concepts/interceptors) wrap a message handler. They run before it, call `next.handle()` to run it, and see what it returns or throws. For a message, `ctx.handler` is the handler's name and `ctx.request` carries the message's headers.

## Time every call

```kotlin
@Injectable
class TimingInterceptor : Interceptor {
    private val log = Logger("Messages")
    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? {
        val started = System.nanoTime()
        try { return next.handle() }
        finally { log.log("${ctx.handler} took ${(System.nanoTime() - started) / 1_000_000} ms") }
    }
}

@Injectable
class OrdersService {
    @UseInterceptors(TimingInterceptor::class)
    @MessagePattern("orders.total")
    fun total(orderIds: List<String>): Int = orderIds.size * 10
}
```

## Change the result

An interceptor can return something other than the handler's value. This one adds a suffix to every reply:

```kotlin
@Injectable
class Shout : Interceptor {
    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? =
        (next.handle() as String) + "!"
}

@UseInterceptors(Shout::class)
@MessagePattern("greet")
fun greet(name: String) = "hi $name"
```

The caller of `client.send<String>("greet", "alice")` gets `"hi alice!"`.

## Answer without running the handler

Returning without calling `next.handle()` skips the handler. A cache uses it:

```kotlin
@Injectable
class ResultCache : Interceptor {
    private val cache = ConcurrentHashMap<String, Any>()

    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? {
        cache[ctx.handler]?.let { return it }                     // a hit: the handler does not run
        return next.handle()?.also { cache[ctx.handler] = it }     // a miss: run it, keep the result
    }
}
```

The context carries no payload, so this caches one answer per handler. To cache per argument, keep the cache in the handler.

## Turn a failure into an error the caller understands

```kotlin
@Injectable
class TranslateErrors : Interceptor {
    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? =
        try { next.handle() }
        catch (e: IllegalArgumentException) { throw RpcException(e.message ?: "bad input", status = 422) }
}
```

## Everywhere in the service

```kotlin
val running = app.connectMicroservice(TcpOptions(4000)) {
    useInterceptors(TimingInterceptor::class)
}
```

Good uses: a metric per pattern (count and duration, see [Metrics](/docs/platform/metrics)), an audit line, a per-pattern timeout. For the errors a caller should see with a specific status, see [Exception filters](/docs/microservices/exception-filters).

`PipelineTest` (`examples/microservices-tests/src/test/kotlin/ms/PipelineTest.kt`) runs an interceptor that appends `!` end to end, and `DocsPipesInterceptorsTest` in the same folder runs the examples on this page: the result cache, the error translation, and `Shout`.
''' + more(("Overview", "messaging/microservices"), ("Interceptors", "concepts/interceptors")))

page("microservices/exception-filters", "Exception filters", "Shape the error a caller receives.", '''
An exception thrown by a `@MessagePattern` handler becomes an **error reply**. `RpcException` carries a status. The default answer is `{"err": {"message": ..., "status": ...}}`, which `client.send` raises as an `RpcException`:

```kotlin
@MessagePattern("charge") fun charge(req: ChargeRequest): Receipt {
    if (req.cents <= 0) throw RpcException("amount must be positive", 400)       // the caller gets this message and status
    return gateway.charge(req)
}

// the caller
try { client.send<Receipt>("charge", ChargeRequest(0)) } catch (e: RpcException) { println("${e.status}: ${e.message}") }
```

| Thrown in the handler | The caller gets |
|---|---|
| `RpcException(msg, status)` or an `HttpException` | that message and status |
| anything else | `Internal server error`, status 500; the real error is logged and sent to [error monitoring](/docs/observability/error-monitoring) |
| no answer in time (caller side) | `RpcException` with status 408 |

Attach an `ExceptionFilter` with `@UseFilters` to shape errors yourself (translate a domain exception into a status):

```kotlin
@UseFilters(PaymentErrors::class) @MessagePattern("charge") fun charge(req: ChargeRequest): Receipt = ...
```

See [Exception filters](/docs/concepts/exception-filters). For **events** there is no caller to answer: a failing event handler is logged and reported, and (depending on the broker) the message may be redelivered.
''' + more(("Overview", "messaging/microservices"), ("Exception filters", "concepts/exception-filters")))

page("microservices/pre-request-hooks", "Pre-request hooks", "Run something before every message.", '''
Anything that must happen **before the handler** is a [guard](/docs/microservices/guards), [pipe](/docs/microservices/pipes) or [interceptor](/docs/microservices/interceptors): they all run on message handlers. For work around **every** message, register an interceptor (or guard or pipe) for the whole service instead of repeating it on each handler:

```kotlin
app.connectMicroservice(TcpOptions(4000)) { useInterceptors(AuditInterceptor::class) }
```

Typical hooks: authenticate (a guard reading the `authorization` message header), validate (`ValidationPipe`), measure, or put a request id from a message header into a [`RequestContext`](/docs/recipes/async-local-storage) so logs line up.

```kotlin
@Injectable
class CorrelationInterceptor : Interceptor {
    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? =
        RequestContext.runSuspending(mapOf("requestId" to (ctx.request.header("x-request-id") ?: UUID.randomUUID().toString()))) { next.handle() }
}
```

The handler's headers are the message's headers (or gRPC metadata), so a token or a correlation id can ride in a header and be read by the hook exactly as for HTTP.
''' + more(("Overview", "messaging/microservices"), ("Interceptors", "microservices/interceptors")))

page("microservices/custom-transporters", "Custom transporters", "Add a message system Kest does not support.", '''
Built-in transports cover TCP, Redis, NATS, MQTT, RabbitMQ, Kafka and gRPC. If you use something else (a cloud queue, an in-house bus) you can add a transport. It is **two small interfaces**: messages travel as JSON **envelope strings**, and the transport only *moves* them. Kest handles everything else: finding the handler, the guard/pipe/interceptor/filter pipeline, encoding and replies.

```kotlin
class MyBusServer : MicroserviceTransport {
    override val name = "mine"
    override fun listen(patterns: Set<String>, handler: (String) -> String?) {
        // subscribe to each pattern; for every message string call handler(msg):
        //   a request returns the reply envelope to send back; an event returns null
    }
    override fun close() { /* disconnect */ }
}

class MyBusClient : ClientTransport {
    override val name = "mine"
    override fun connect() { /* open the connection */ }
    override fun request(pattern: String, id: String, dataJson: String, timeout: Duration, headers: Map<String, String>): String = TODO("send, then wait for the reply or throw TimeoutException")
    override fun publish(pattern: String, dataJson: String, headers: Map<String, String>) { /* fire and forget */ }
    override fun close() { }
}

app.microservice(MyBusServer())
val client = ClientProxy(MyBusClient()) { app.get(Codec::class) }
```

## What you implement

| Interface | Methods | Job |
|---|---|---|
| `MicroserviceTransport` (server) | `listen(patterns, handler)`, `close()` | receive messages for the patterns; give each to `handler(messageText)`; for a request, send back the string it returns |
| `ClientTransport` (caller) | `connect()`, `request(...)`, `publish(...)`, `close()` | send a request and **wait for the matching reply** (by `id`), or throw `TimeoutException`; or just publish an event |

The envelope helpers (`Envelope.parse(text)`) and the router do the rest.

## Test it

The shared contract test (`TransportContractTest`) runs the **same checks** against every built-in transport (request/reply, events, errors, guards, roles, interceptors, filters, pipes). Run it against yours: if it passes, your transport behaves like the others.

## Hints

- Make the client **reconnect** after the broker restarts, and re-subscribe on every reconnect.
- Never wait forever for a reply: honour `timeout`.
- Carry `headers` end to end so guards work.
''' + more(("Transports compared", "messaging/transports"), ("Overview", "messaging/microservices")))

page("microservices/delivery", "Delivery and dead letters", "What each transport promises, what a handler can see, and how failures are retried.", '''
Every message reaches a handler through a transport, and a transport decides how much it promises. Kest makes the promise explicit in the code: a transport acknowledges a message **after** the handler has finished and its answer has been published, and a message whose handler failed for good is **rejected**, not dropped.

| Transport | Delivery | When a message is acknowledged |
|---|---|---|
| TCP, Redis, NATS, MQTT | at most once, or at least once where the broker keeps the message | nothing to acknowledge in the protocol; a reply is the answer for requests |
| Kafka | at least once | the offset is committed after the handler finished. A failed event goes to the dead-letter topic `<topic>.dlq`, then its offset is committed |
| RabbitMQ | at least once | `basicAck` after the handler and the reply. A failed message is rejected: to the dead-letter exchange if the queue has one, else dropped |

Requests are always answered: a handler that throws answers the caller with an error (status 500, or the status of an `HttpException` or `RpcException`). Only **events** are retried, because nobody is waiting for them.

```kotlin
val options = KafkaOptions(brokers = "kafka:9092", groupId = "billing",
    handlerRetry = HandlerRetry(attempts = 3, delay = Duration.ofSeconds(2)))   // an event is tried three times, two seconds apart
```

```kotlin
// RabbitMQ: failed messages are dead-lettered, not requeued (requeueing a poison message loops forever)
val options = RmqOptions("amqp://guest:guest@rabbit:5672", queue = "billing", deadLetterExchange = "billing.dlx")
```

## What a handler can see

Add a parameter of a context type and the transport gives it to you. It is matched by type, so you do not name anything:

| Transport | Context | What it tells you |
|---|---|---|
| Kafka | `KafkaContext` | topic, partition, offset, key, headers |
| RabbitMQ | `RmqContext` | queue, delivery tag, whether it was redelivered (after a crash), message id |
| NATS | `NatsContext` | subject, queue group |
| MQTT | `MqttContext` | topic, QoS, retained |
| Redis | `RedisContext` | channel, reply channel |
| any | `MessageContext` | the pattern and the transport name |

```kotlin
@EventPattern("order.placed")
fun onPlaced(order: OrderPlaced, ctx: KafkaContext) {
    audit.record(order.id, source = "${ctx.topic}/${ctx.partition}@${ctx.offset}")
}

@MessagePattern("sum")
fun sum(@Payload("items") items: List<Int>, @Ctx ctx: MessageContext): Int = items.sum()     // @Payload takes one property of the payload
```

## Object patterns

A pattern can be an object, as in NestJS: `@MessagePattern("""{"cmd":"sum"}""")`. It is matched by content, so `{"cmd":"sum","v":1}` and `{"v":1,"cmd":"sum"}` are the same pattern. Clients send `proxy.send(mapOf("cmd" to "sum"), data)`.

## Errors

`RpcException(message, status, error)` answers a caller with a status and an error object, which comes back as sent: `RpcException("quantity must be positive", 422, mapOf("field" to "quantity"))`. A timeout on the caller's side is `RpcException` with status 408. A connection that drops during a request fails that request with 503, and the next call reconnects.

## Reconnecting

`TcpOptions`, `KafkaOptions`, `RmqOptions`, `NatsOptions` and `MqttOptions` take `retryAttempts` and `retryDelay` for the first connection, so a service can start before its broker. The TCP client reconnects on the next call after a dropped connection. Redis and MQTT reconnect by themselves, and NATS does too.

<Callout type="gap" title="Not yet">
- A message that arrives while no instance of a service is listening is lost on NATS and Redis, which do not store messages. Use RabbitMQ or Kafka for that.
- Kafka and NATS are tested by the contract suite when their brokers are running; the RabbitMQ and MQTT delivery rules are tested against real brokers.
</Callout>
''' + more(("Transports compared", "messaging/transports"), ("Overview", "messaging/microservices"), ("Resilience", "reliability/resilience")))

page("microservices/nestjs-parity", "NestJS microservices parity", "Which NestJS microservice features Kest has, and where they are.", '''
Kest follows the NestJS microservices model. This table lists each NestJS feature, what Kest has in its place, and where to read about it.

| NestJS | Kest | Status |
|---|---|---|
| `NestFactory.createMicroservice(AppModule, options)` | `createMicroservice<AppModule>(options)`, then `listen()` and `await()` | done |
| `app.connectMicroservice()` and `app.startAllMicroservices()` (hybrid) | `connectMicroservice(options)`, `startAllMicroservices()`, `http(...)` | done |
| `Transport.TCP`, `Transport.REDIS`, `Transport.NATS`, `Transport.MQTT`, `Transport.KAFKA`, `Transport.RMQ` | `TcpOptions`, `RedisOptions`, `NatsOptions`, `MqttOptions`, `KafkaOptions`, `RmqOptions` | done |
| `Transport.GRPC` (server) | `@GrpcMethod`, streams, `grpc(...)` | done |
| `Transport.GRPC` (`ClientGrpc`) | `GrpcClient(host, port, schema, codec)`: `unary`, `serverStream`, `clientStream`, `bidi`, by service and method name | done |
| `url` option of `ClientGrpc` | `GrpcClient.forTarget("kest:///name")` (several hosts, round-robin, hosts can change while clients run) or `dns:///`, with `GrpcNames.update` | done |
| Deadlines on calls | `timeout` on every call, sent as the gRPC deadline; handlers read `GrpcMetadata.remaining()`, and the calls they make inherit it | done |
| gRPC health checking and reflection (not part of NestJS's gRPC transport) | `server.health` on every server; `grpc(port, schema, reflection = true)` | done |
| Custom transport strategy | `MicroserviceTransport` (`listen`, `close`) and `ClientTransport` | done |
| `@MessagePattern`, `@EventPattern` | `@MessagePattern`, `@EventPattern` | done |
| Object patterns (`{ cmd: 'sum' }`) | `@MessagePattern("""{"cmd":"sum"}""")` and `send(mapOf(...))` | done |
| `@Payload()` and `@Payload('field')` | `@Payload` and `@Payload("field")` | done |
| `@Ctx()` and the broker contexts (`KafkaContext`, `RmqContext`, `NatsContext`, `MqttContext`, `RedisContext`) | `@Ctx`, or a parameter of the context type | done |
| `ClientProxy.send`, `emit` | `send`, `ask` (suspend), `sendAsync`, `emit` | done |
| `ClientsModule.register`, `registerAsync` | `ClientsModule.register`, `registerAsync` | done |
| `RpcException` with an error object | `RpcException(message, status, error)` | done |
| Pipes, guards, interceptors and exception filters on handlers | the same pipeline as HTTP, with the message as the request | done |
| `retryAttempts`, `retryDelay` | the same names on each options class | done |
| Kafka `groupId`, `fromBeginning`, `run` options | `groupId`, `fromBeginning`; manual commits, dead-letter topic | done |
| RabbitMQ `noAck`, `prefetchCount`, `queueOptions` | acknowledgement by hand, `prefetch`, dead-letter exchange | done |
| NATS `queue` | `queue` | done |
| `serializer` and `deserializer` per transport | not yet: the envelope is the NestJS JSON format | gap |
| `getService` (generated typed stubs for gRPC clients) | calls by service and method name; no generated stubs | gap |
| Graceful shutdown (`enableShutdownHooks`) | done: `close()` stops every transport and the container, and the JVM shutdown hook calls it | done |
| Testing with a microservice in a test module | `Testing.createModule`, `createMicroservice` on a free port | done |

Beyond NestJS: supervised consumers and workers that restart when they crash, a heartbeat watchdog, and actors whose mailboxes survive a crash. See [Supervision](/docs/reliability/supervision).
''' + more(("Delivery and dead letters", "microservices/delivery"), ("Overview", "messaging/microservices"), ("Transports compared", "messaging/transports")))
