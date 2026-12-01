from gen_pages_lib import *

# ====================================================================== webhooks
page("http/webhooks", "Webhooks", "Send signed events to your customers' servers, and verify the ones you receive.", '''
A **webhook** is an HTTP request your server sends to somebody else's server when something happens ("order 7 was paid"). The receiver gives you a URL, you POST a small JSON document to it. Two problems make this harder than it sounds:

1. **The receiver must know the request really came from you.** Anyone can POST to a public URL. So every request is *signed* with a secret that only you and the receiver know.
2. **Networks fail.** The receiver may be down for ten minutes. So you *retry* with growing waits, and give every message an id so the receiver can ignore a duplicate.

Kest does both for sending, and checks the signature for receiving.

## Sending webhooks to your customers

### 1. Create a sender and register it

`WebhookSender` is a plain class. Register it once so any service can inject it:

```kotlin
@Module
class WebhooksModule {
    companion object {
        fun forRoot() = DynamicModule.create(WebhooksModule::class) {
            provide(WebhookSender(WebhookSenderOptions().apply {
                maxAttempts = 6                                   // the first try plus five retries
                timeout = Duration.ofSeconds(10)                  // give up on one request after 10 s
            }))
        }
    }
}

Kest.run<AppModule> { import(WebhooksModule.forRoot()) }
```

### 2. Let a customer subscribe

A subscription is a URL, a secret and the events the customer wants. In a real application you store these in your database (the sender keeps them in memory) and call `subscribe` for each one when the application starts:

```kotlin
val sub = sender.subscribe(
    url = "https://customer.example/hooks/kest",
    secret = "whsec_8f3a...",                 // generate a long random value, show it to the customer ONCE
    "order.*", "invoice.paid",               // event names; "order.*" matches order.created, order.paid ...; no names means everything
)
```

### 3. Publish an event

```kotlin
@Injectable
class CheckoutService(private val sender: WebhookSender, private val orders: OrderRepository) {
    fun pay(orderId: String) {
        val order = orders.markPaid(orderId)
        val results = sender.publish("order.paid", mapOf("id" to order.id, "total" to order.total))
        // results: one Delivery per matching subscription, with every attempt (status code, error, milliseconds)
    }
}
```

The body the customer receives:

```json
{ "id": "evt_9c1e...", "type": "order.paid", "created": 1794400000, "data": { "id": "7", "total": 4200 } }
```

and these headers:

| Header | Meaning |
|---|---|
| `webhook-id` | identifies the message; **the same on every retry**, so the receiver can drop duplicates |
| `webhook-timestamp` | seconds since 1970 when this attempt was signed |
| `webhook-signature` | `v1=` + HMAC-SHA256 of `id.timestamp.body` with the subscription's secret |
| `webhook-event` | the event name |

### How delivery behaves

| The receiver answers | Kest does |
|---|---|
| 200 to 299 | success, stop |
| 408, 425, 429 or 5xx, or no answer | wait (5 s, 30 s, 5 min, 30 min, 2 h) and try again, up to `maxAttempts` |
| any other 4xx (400, 401, 404, 410...) | stop: the receiver said no, retrying will not change that |

Change the waits with `backoff`. Private addresses (`localhost`, `10.x`, `192.168.x`, link-local) are **refused by default**, so a customer cannot make your server call your internal network (this attack is called SSRF); switch it off with `blockPrivateNetworks = false` only in tests. Redirects are not followed.

### Make it survive a crash

`publish` sends from the calling thread, and if your process dies midway the rest of the retries are lost. For important events, write them to the [transactional outbox](/docs/reliability/transactional-outbox) inside the same database transaction as your change, and let its handler call `deliver`:

```kotlin
// when paying: part of the same transaction as markPaid
outbox.publish("webhook.order.paid", mapOf("id" to order.id))

// at startup
OutboxModule.forRoot {
    store = SqlOutboxStore(datastore)
    on("webhook.order.paid") { m ->
        sender.subscriptions().filter { it.wants("order.paid") }.forEach { s ->
            val d = sender.deliver(s, "order.paid", m.payload, messageId = m.id)      // same message id on every retry of the outbox too
            if (!d.success) error("delivery to ${s.url} failed")                       // the outbox retries later and finally parks it as dead
        }
    }
}
```

## Receiving webhooks

When another service (GitHub, Stripe, a partner, another Kest app) calls **you**, check the signature before you trust the request. The check needs the **exact bytes** that were signed, so it runs on the raw body, before any JSON parsing.

```kotlin
@Controller("/hooks")
@UseGuards(GithubGuard::class)
class HooksController {
    @Post("/github") fun github(@Body payload: Map<String, Any?>): String = "ok"
}

@Injectable class GithubGuard : Guard by WebhookGuard(System.getenv("GITHUB_WEBHOOK_SECRET"))
```

`WebhookVerifier` understands three formats and picks by header:

| Sender | Headers it checks |
|---|---|
| Kest and other [Standard Webhooks](https://www.standardwebhooks.com) senders | `webhook-id`, `webhook-timestamp`, `webhook-signature` |
| GitHub | `x-hub-signature-256: sha256=...` |
| Stripe | `stripe-signature: t=...,v1=...` |

```kotlin
val verifier = WebhookVerifier(listOf(newSecret, oldSecret), toleranceSeconds = 300)
try { verifier.verify(request) } catch (e: WebhookVerificationException) { throw UnauthorizedException(e.message) }
```

- **Rotation:** pass the new and the old secret; either one is accepted, so you can change a secret without dropping events.
- **Replay protection:** a request whose timestamp is more than `toleranceSeconds` (5 minutes by default) away from now is refused, so a captured request cannot be replayed next week.
- **Constant-time comparison** is used, so the signature cannot be guessed byte by byte.
- **Be idempotent.** The same `webhook-id` may arrive twice (a retry after your server answered slowly). Store the ids you processed, or use [idempotency keys](/docs/reliability/idempotency-keys).
- **Answer fast** (2xx within a few seconds) and do the real work in a [queue](/docs/messaging/queues).

## Testing

Point a subscription at a `TestServer`, or use a tiny local HTTP server, and set `blockPrivateNetworks = false` and `sleeper = {}` so retries do not wait:

```kotlin
val sender = WebhookSender(WebhookSenderOptions().apply { blockPrivateNetworks = false; sleeper = { } })
sender.subscribe("http://localhost:${receiver.port}/hook", "secret")
val delivery = sender.publish("order.paid", mapOf("id" to 1)).single()
assertTrue(delivery.success); assertEquals(1, delivery.attempts.size)
```
''' + more(("Transactional outbox", "reliability/transactional-outbox"), ("Idempotency keys", "reliability/idempotency-keys"), ("Guards", "concepts/guards")))

# ====================================================================== resilience
page("reliability/resilience", "Resilience", "Keep working when something you depend on is slow or broken.", '''
Your service calls other things: a payment provider, another service, a database replica. Sooner or later one of them gets **slow** or **fails**. Without protection, a slow dependency makes your threads pile up waiting, your service becomes slow too, and the failure spreads to everything that calls you. Resilience annotations stop that. Put them on any method of a provider (the class and method must be `open`).

| Annotation | The problem it solves |
|---|---|
| `@TimeLimit` | a call that never returns holds a thread forever |
| `@Retry` | a call that fails now and then, and works if you try again |
| `@CircuitBreaker` | a dependency that is *down*: stop hammering it, fail fast, recover by itself |
| `@Bulkhead` | one slow dependency using every thread and starving the rest |
| `@Fallback` | when it fails anyway, return something useful instead of an error |

```kotlin
@Injectable
open class ExchangeRates(private val provider: RateProvider, private val cache: RateCache) {

    @TimeLimit(millis = 2_000)                                                  // 4: never wait more than 2 s
    @CircuitBreaker(name = "rates", failureThreshold = 5, openMillis = 30_000)  // 3: after 5 failures in a row, stop calling for 30 s
    @Retry(attempts = 3, delayMillis = 100, multiplier = 2.0, jitter = 0.2)     // 2: try up to 3 times, waiting 100 ms, 200 ms (+/- 20%)
    @Fallback("cachedRate")                                                     // 1: if everything above fails, use the cache
    @Bulkhead(name = "rates", maxConcurrent = 10)                               // 5: at most 10 calls at once
    open fun rate(from: String, to: String): Double = provider.fetchRate(from, to)

    open fun cachedRate(from: String, to: String): Double = cache.last(from, to) ?: throw IllegalStateException("no rate known")
}
```

The annotations wrap each other **from the outside in, in the order they are listed in the source file**: the first one written is the outermost. A common, sensible order from the outside is `@Fallback`, `@CircuitBreaker`, `@Retry`, `@TimeLimit`: the fallback catches whatever escapes, the breaker counts the *final* result of a call (after retries), and each retry is time-limited.

## Time limit

```kotlin
@TimeLimit(millis = 800) open fun lookup(id: String): Customer = crm.find(id)
```

Throws `OperationTimeoutException` when the method takes longer. Handlers run on virtual threads, so waiting is cheap, but a request that waits 60 seconds still ties up a connection, a database transaction, and a user.

## Retry

`@Retry` calls the method again when it fails. Use it for calls to things outside your process: a payment API, a search service, a database that restarts. Every option has a default, so `@Retry` on its own means three tries, waiting about 100 ms and then 200 ms, with 20% jitter.

```kotlin
@Retry(
    attempts = 5,                // tries in all, the first one included
    delayMillis = 2_000,         // wait 2 s before the second try
    multiplier = 2.0,            // then 4 s, 8 s, 16 s (use 1.0 for the same wait every time)
    maxDelayMillis = 30_000,     // never wait longer than 30 s
    jitter = 0.2,                // each wait varies by up to 20% either way
    statuses = [429, 503, 504],  // retry only these HTTP status codes
)
open suspend fun charge(order: Order): Receipt = payments.charge(order)
```

| Option | Default | Meaning |
|---|---|---|
| `attempts` | 3 | tries in all, the first one included |
| `delayMillis` | 100 | the wait before the second try |
| `multiplier` | 2.0 | each wait is this many times the one before |
| `maxDelayMillis` | 10 000 | the longest any single wait gets |
| `jitter` | 0.2 | how far each wait may vary, as a fraction (0.2 = up to 20% either way), so clients that failed together do not retry together |
| `on` | all exceptions | retry only these exception types |
| `stopOn` | none | never retry these, even if they match `on` |
| `statuses` | none | retry only failures that carry one of these HTTP status codes |

What counts as a failure with a status: `HttpStatusException` from the HTTP client, or any exception that implements `HasStatusCode`. With `statuses = [503]`, a 503 is tried again and a 404 is not. Without `statuses`, the other options decide.

Some failures cannot be fixed by trying again. An exception that implements `NotRetryable` is never retried, and an open circuit breaker is one of those. Put `@Retry` outside `@CircuitBreaker` (as in the example above) and a call that finds the circuit open fails at once.

On a `suspend` function the waits are `delay`s, so the coroutine suspends and other work on the same thread continues. The processor generates the retry wrapper for `suspend` methods, so the same annotation works in both styles.

Each retry is logged as a warning, such as `Retry: Payments.charge failed (try 2 of 5): HTTP 503; trying again in 2000 ms`.

Only retry **idempotent** operations (reading, or writing with an [idempotency key](/docs/reliability/idempotency-keys)). Retrying "charge the card" without one can charge twice.

**Migrating from `@RetryWith`:** `@RetryWith` still works but is deprecated. `@Retry` has every option it had. The old core `@Retry(backoff = false)` is now `@Retry(multiplier = 1.0)`, and its `delayMillis` and `on` are unchanged.

## Circuit breaker

Think of the breaker in a fuse box. It has three states:

```
CLOSED --(5 failures in a row)--> OPEN --(30 s)--> HALF_OPEN --(trial call works)--> CLOSED
                                    ^                    |
                                    +--(trial call fails)+
```

- **CLOSED:** calls go through; failures are counted.
- **OPEN:** calls fail **at once** with `CircuitOpenException` (it carries `retryAfter`), without touching the dependency, so it can recover.
- **HALF_OPEN:** `halfOpenCalls` trial calls are let through. One success closes the breaker; one failure opens it again.

```kotlin
@CircuitBreaker(name = "payments", failureThreshold = 5, openMillis = 30_000, halfOpenCalls = 1,
                ignore = [CardDeclined::class])        // a declined card is a normal answer, not a sign that the provider is down
open fun charge(card: Card, cents: Long): Receipt = gateway.charge(card, cents)
```

Give the breaker a `name`: methods that share a name share the state, which is what you want when three methods call the same provider. Read the state for dashboards: `Resilience.states()` returns `{payments=OPEN}`, and `Resilience.breaker("payments")` gives counters (`calls`, `failed`, `rejected`).

## Bulkhead

A ship's bulkheads keep a leak in one compartment from sinking the ship. `@Bulkhead(maxConcurrent = 10)` lets at most 10 calls run at the same time; the 11th waits up to `maxWaitMillis` (0 means it does not wait) and then fails with `BulkheadFullException`. Use one per dependency, so a slow supplier can only use its own 10 slots.

## Fallback

```kotlin
@Fallback("cachedRate", on = [CircuitOpenException::class, IOException::class])
open fun rate(from: String, to: String): Double = ...

open fun cachedRate(from: String, to: String): Double = ...                 // same parameters
open fun cachedRate(from: String, to: String, cause: Throwable): Double = ... // or the same plus the exception, to log it
```

The fallback method must exist on the same class with the same parameters (optionally one more for the exception). Decide what a fallback means for the *business*: an old exchange rate may be fine for a price estimate and wrong for a settlement.

## Handling the errors in HTTP

```kotlin
@Catch(CircuitOpenException::class, BulkheadFullException::class)
class Unavailable : ExceptionFilter {
    override suspend fun catch(exception: Throwable, ctx: ExecutionContext) =
        HttpResponse(503, mapOf("retry-after" to "30"), """{"error":"dependency unavailable"}""".toByteArray())
}
```

## Testing

`Resilience.reset()` clears breaker and bulkhead state between tests. The annotations take millisecond values, so tests are quick; make a method fail on purpose and assert that the 6th call throws `CircuitOpenException`.
''' + more(("Retry and other method decorators", "core/decorators"), ("Idempotency keys", "reliability/idempotency-keys"), ("Metrics", "platform/metrics")))

# ====================================================================== idempotency
page("reliability/idempotency-keys", "Idempotency keys", "Make \"retry\" safe: the same request is carried out once.", '''
A customer taps **Pay**, the connection drops, the app does not know whether it worked, and retries. Without protection you charge twice. **Idempotent** means "doing it twice has the same effect as doing it once". `GET`, `PUT` and `DELETE` already are. `POST` is not, so clients send a unique **`Idempotency-Key`** header (a UUID they make up) with every attempt of the *same* operation, and the server carries it out once.

```
POST /payments                  Idempotency-Key: 5b1e...      -> runs the handler, 201, the response is stored
POST /payments                  Idempotency-Key: 5b1e...      -> replays the stored 201 (header Idempotent-Replayed: true); nothing is charged again
```

## Turn it on

```kotlin
app.http(adapter) {
    useMiddleware(IdempotencyMiddleware(IdempotencyOptions().apply {
        required = true                      // a POST or PATCH without the header is a 400
        ttl = Duration.ofHours(24)           // keys are remembered for a day
        store = myStore                      // see below
    }))
}
```

Nothing changes in your controllers: the middleware sits in front of them.

## What it answers

| Situation | Response |
|---|---|
| First request with this key | your handler runs; the response is stored (2xx, 3xx and 4xx; **5xx are not stored** so a retry gets another chance) |
| Same key, same request, handler finished | the **stored response**, with `Idempotent-Replayed: true`; the handler does not run |
| Same key, first request **still running** | `409 Conflict` with `Retry-After: 1` |
| Same key, but a **different** method, path, query or body | `422`: the key was used for something else (probably a client bug) |
| No key, `required = true` | `400` |
| Key longer than 255 characters | `400` |

"Same request" is decided by a fingerprint of the method, path, query and body, so a client cannot reuse one key for two different payments.

## Who owns a key

By default keys are kept apart **per caller** (`scope` is the `Authorization` header), so user A can never replay, or block, user B's key. Change it to whatever identifies the caller, for example the tenant:

```kotlin
scope = { request -> request.header("x-tenant") ?: "" }
```

## Several instances: use a shared store

`InMemoryIdempotencyStore` (the default) lives in one process. Behind a load balancer the retry may reach another instance, which has never seen the key. Implement `IdempotencyStore` over Redis or your database. The contract is small:

| Method | Must do |
|---|---|
| `begin(key, fingerprint, ttl)` | atomically claim the key; return `true` if you were first (Redis: `SET key value NX PX`) |
| `fingerprint(key)` | the fingerprint saved by `begin`, or `null` |
| `get(key)` | the finished response, or `null` while running |
| `complete(key, response, ttl)` | save the response |
| `abandon(key)` | forget the key (used after a 5xx so a retry can run) |

## Client side

Generate the key **once per operation**, not once per attempt, and keep it until you know the outcome:

```kotlin
val key = UUID.randomUUID().toString()
retry(3) { http.post("/payments", body) { header("Idempotency-Key", key) } }
```

## Idempotency inside your own code

The middleware protects an HTTP endpoint. For a queue consumer or an event handler, de-duplicate on the message id yourself, with a unique constraint:

```kotlin
@OnEvent("order.paid") fun onPaid(e: OrderPaid) {
    if (!processed.insertIfAbsent(e.eventId)) return        // INSERT ... ON CONFLICT DO NOTHING; false when it was already there
    ship(e.orderId)
}
```
''' + more(("Resilience", "reliability/resilience"), ("Webhooks", "http/webhooks"), ("Middleware", "concepts/middleware")))

# ====================================================================== outbox
page("reliability/transactional-outbox", "Transactional outbox", "Never lose an event, never announce something that rolled back.", '''
## The problem

You save an order and then tell the rest of the world:

```kotlin
orders.save(order)                                  // 1. database
kafka.emit("order.created", order)                  // 2. message broker
```

If the process dies **between** 1 and 2, the order exists and nobody was told. If you swap them and the database save fails, you told everybody about an order that does not exist. Two systems (the database and the broker) cannot share one transaction, so one of the two is always at risk.

## The fix

Write the message **into the same database, in the same transaction**, as the order. A separate **relay** reads the table and delivers the messages. Now either both the order and its message exist, or neither does:

```
BEGIN
  INSERT order
  INSERT outbox message ("order.created")      <- same transaction
COMMIT
        ...later, a background relay: SELECT pending messages -> send to Kafka -> mark done
```

## Use it

```kotlin
// startup: where do messages go?
Kest.run<AppModule> {
    import(OutboxModule.forRoot {
        store = SqlOutboxStore(datastore)                       // PostgreSQL or MySQL; creates its table (kest_outbox)
        on("order.created") { m -> kafka.emit("orders", m.payload) }
        on("email.welcome") { m -> mailer.send(Json.parseObject(m.payload)) }
    })
}

// in a service: the message and the data commit together
@Injectable
class OrderService(private val orders: OrderRepository, private val outbox: OutboxService) {
    @Transactional
    fun place(cmd: PlaceOrder): Order {
        val order = orders.save(Order.from(cmd))
        outbox.publish("order.created", mapOf("id" to order.id, "total" to order.total))      // part of the transaction
        return order
    }
}
```

If `place` throws, the transaction rolls back and **no message is recorded**.

## How delivery works

- **At least once.** The relay may deliver a message twice (it crashed after sending but before marking it done). Receivers must tolerate duplicates: use `m.id` as an idempotency key ([Idempotency keys](/docs/reliability/idempotency-keys)).
- **Ordered** by creation within one relay.
- **Retries** with exponential backoff (500 ms, 1 s, 2 s... up to 5 minutes). After `maxAttempts` (8) a message is parked as **DEAD** instead of being retried forever.
- **Several instances** can run relays at the same time: a message is *claimed* with a conditional UPDATE and a lease, so only one instance gets it. If an instance dies holding a claim, the lease (30 s) expires and another takes over.

```kotlin
OutboxModule.forRoot {
    store = SqlOutboxStore(datastore)
    pollMillis = 200          // how often the relay looks
    batchSize = 50
    maxAttempts = 8
    leaseMillis = 30_000
    relay = false             // do not run a relay in THIS process (an API node that only writes; a worker node does the delivering)
}
```

## Look after the dead letters

```kotlin
outbox.pending()              // how many are waiting
outbox.deadCount()            // how many gave up
outbox.deadLetters()          // the messages and the last error of each
outbox.revive(id)             // after you fixed the cause, put one back in the queue
```

Export `pending()` and `deadCount()` as [metrics](/docs/platform/metrics) and alert when the dead count is above zero or the pending count keeps growing: that means the relay or the receiver is stuck.

## Delayed messages

```kotlin
outbox.publish("cart.reminder", mapOf("cart" to id), delayMillis = Duration.ofHours(1).toMillis())
```

## Testing

`InMemoryOutboxStore` (the default) needs no database. Call `outbox.drain()` in a test to run the relay once, synchronously, and assert what your handler received.

**Only the SQL store gives the "same transaction" guarantee**, and only when `publish` runs inside the transaction of the same datastore as your data.
''' + more(("Webhooks", "http/webhooks"), ("Transactions", "data/transactions"), ("Durable workflows", "reliability/durable-workflows")))

# ====================================================================== workflows
page("reliability/durable-workflows", "Durable workflows", "Long processes written as ordinary code that survive crashes and restarts.", '''
## The problem

Some processes take days: *charge the card, wait for the warehouse to approve, ship, wait three days, send a survey.* If you keep that in a thread, a deploy or a crash loses it. If you build it from queues and status columns, the logic is scattered across handlers.

A **durable workflow** is that process written as one function. Kest records the result of every step, and when the process is interrupted (a crash, a deploy, a three-day sleep) it starts the function again from the top and **skips the steps that already finished**, using the recorded results.

## Define and start one

```kotlin
Kest.run<AppModule> {
    import(WorkflowModule.forRoot {
        store = SqlWorkflowStore(datastore)                     // PostgreSQL or MySQL; survives restarts. The default is in memory.

        workflow("order") { ctx ->
            val payment = ctx.step("charge", retries = 3) { payments.charge(ctx.input["card"] as String) }   // runs once, result remembered
            ctx.waitForEvent("approved", timeout = Duration.ofDays(2)) ?: return@workflow "expired"          // parks, holds no thread
            ctx.step("ship") { shipping.create(payment) }
            ctx.sleep("survey-delay", Duration.ofDays(3))                                                    // parks for three days
            ctx.step("survey") { mail.send("survey", ctx.input["email"]) }
            "done"
        }
    })
}

val id = engine.start("order", mapOf("card" to "tok_1", "email" to "a@b.c"))     // returns at once with the run id
engine.signal(id, "approved")                                                    // from a controller, when the warehouse approves
engine.await(id).status                                                          // COMPLETED
engine.result(id)                                                                // "done" (throws WorkflowFailedException if it failed)
```

## The one rule: the code between steps must be deterministic

Because the function is **replayed from the top**, anything outside a `step` runs again on every replay. So:

- Do **side effects** (calling an API, writing to a database, sending mail) **inside `ctx.step(...)`**. They run once; on replay the remembered result is returned.
- Do **not** read the clock, random numbers or the environment outside a step: put them in one. `val now = ctx.step("start") { Instant.now().toString() }` gives the same value on every replay.
- Step names must be **unique** within a workflow and **stable**: renaming a step while runs are in flight makes them redo it.
- Step results are stored as **JSON** (maps, lists, strings, numbers, booleans), and you get the JSON form even on the first run, so the code behaves the same either way. Return ids and small data, not entities.

## The pieces

| | |
|---|---|
| `ctx.step(name, retries, backoffMillis) { }` | run once and remember; on failure retry `retries` more times with a doubling wait, then fail the workflow |
| `ctx.sleep(name, duration)` | park the run; **no thread is held**, so a million sleeping workflows are cheap |
| `ctx.waitForEvent(name, timeout)` | park until `engine.signal(runId, name, data)`; returns the data, or `null` on timeout |
| `ctx.input`, `ctx.runId` | the start arguments and the run's id |
| `engine.start(name, input, id)` | start a run; pass your own `id` to make starting idempotent (an order id) |
| `engine.signal(id, event, data)` | wake a run waiting for `event` |
| `engine.status(id)` / `runs()` | `RUNNING`, `SLEEPING`, `WAITING`, `COMPLETED` or `FAILED`, plus result or error |

## Crashes and several instances

A run is **leased** to one engine at a time (`leaseMillis`, 60 s). If that process dies, the lease expires and another instance picks the run up and replays it. Steps that completed are not repeated; the step that was running when the process died *is* repeated, so make steps **idempotent** (an [idempotency key](/docs/reliability/idempotency-keys) on the payment call).

```kotlin
WorkflowModule.forRoot {
    concurrency = 64        // runs executing at once in this process
    run = false             // this process only STARTS and signals workflows; a worker node executes them
}
```

## A realistic example: onboarding

```kotlin
workflow("onboarding") { ctx ->
    val user = ctx.input["userId"] as String
    ctx.step("welcome-mail") { mail.send(user, "welcome") }
    ctx.sleep("day-2", Duration.ofDays(2))
    val used = ctx.step("check-usage") { usage.hasCreatedProject(user) }
    if (used != true) ctx.step("nudge") { mail.send(user, "need-help") }
    ctx.waitForEvent("upgraded", timeout = Duration.ofDays(14)) ?: ctx.step("downgrade-offer") { mail.send(user, "offer") }
}
```

## Testing

Use the in-memory store and pass a controllable `clock` in the options, then move the clock forward and call `engine.tick()` to run what is due, without sleeping in the test.

## When not to use it

For a task that takes seconds and can simply be retried, use a [queue](/docs/messaging/queues). Workflows are for processes with **waiting** and **several steps that must not repeat**.
''' + more(("Transactional outbox", "reliability/transactional-outbox"), ("Queues", "messaging/queues"), ("Task scheduling", "application/task-scheduling")))

# ====================================================================== locks
page("reliability/distributed-locks", "Distributed locks", "Make sure only one instance does a job at a time.", '''
## The problem

You run three copies of your application. A nightly job "send invoices" is scheduled in all three, so every customer gets three invoices. Or two requests try to pay the same invoice at the same moment. A normal `synchronized` block only protects **one process**. You need a lock that **all instances** share.

## Take a lock

```kotlin
@Injectable
class InvoiceJob(private val locks: LockService, private val invoices: InvoiceService) {

    @Cron("0 0 2 * * *")
    fun nightly() {
        // run it here only if nobody else holds the lock; otherwise do nothing
        locks.ifFree("job:invoices", ttl = Duration.ofMinutes(30)) { invoices.sendAll() }
    }

    fun pay(id: String) = locks.withLock("invoice:$id", ttl = Duration.ofSeconds(30), wait = Duration.ofSeconds(5)) {
        invoices.pay(id)                            // one payment of invoice `id` at a time, across all instances
    }
}
```

| Method | When the lock is taken |
|---|---|
| `tryLock(key, ttl)` | returns the `Lock` or `null` **at once** |
| `lock(key, ttl, wait)` | waits up to `wait`, then throws `LockNotAcquiredException` |
| `withLock(key, ttl, wait) { }` | waits, runs the block, **always releases** |
| `ifFree(key, ttl) { }` | runs the block if free, else returns `null` |

## As an annotation

```kotlin
@Injectable
open class PaymentService {
    @Locked("invoice:{0}", ttlMillis = 30_000, waitMillis = 5_000)            // {0} is the first argument
    open fun pay(invoiceId: String) { ... }

    @Locked("job:cleanup", skipIfLocked = true)                              // a second caller returns immediately
    open fun cleanup() { ... }
}
```

## Choose a store

Without a store, locks work **inside one process only**. For real use share a store between instances:

```kotlin
Kest.run<AppModule> { import(LocksModule.forRoot(RedisLockStore("redis.internal", 6379))) }     // package locks-redis
```

The Redis store takes a lock with `SET key token NX PX ttl` and releases it with a script that **checks the token**, so a holder whose lease already expired can never release the lock of whoever took it next.

## The lease (ttl): why every lock expires

If the process holding a lock crashes, nobody would ever release it. So every lock has a **time to live**. Choose `ttl` a bit longer than the work normally takes. For work that may take longer, **renew** while you work:

```kotlin
locks.lock("report", ttl = Duration.ofSeconds(30)).use { lock ->
    for (chunk in chunks) { process(chunk); if (!lock.renew(Duration.ofSeconds(30))) error("lost the lock") }
}
```

`renew` returns `false` when the lock is no longer yours (it expired and someone else took it): stop working.

## Be honest about the guarantees

- A lock on **one Redis node** is not perfect: if Redis fails over at the wrong moment, two holders can exist briefly. For jobs where a double run is merely wasteful (sending a digest) that is fine. For money, **also** protect the data itself (a unique constraint, a version column, an [idempotency key](/docs/reliability/idempotency-keys)) so a double run is harmless.
- Locks are for **mutual exclusion**, not for ordering or queues. To process items one by one, use a [queue](/docs/messaging/queues).

## Testing

`InMemoryLockStore` is the default, so tests need nothing. Two threads calling `tryLock` with the same key: exactly one gets a lock.
''' + more(("Task scheduling", "application/task-scheduling"), ("Resilience", "reliability/resilience"), ("Durable workflows", "reliability/durable-workflows")))

page("reliability/supervision", "Supervision", "Let it crash: restart what fails, and give up loudly when it keeps failing.", '''
Some failures are not worth handling inside the code that caused them. A connection drops, a library throws something nobody expected, a loop gets stuck. The Erlang answer is to let the failing piece crash and have a **supervisor** decide what to do: restart it, restart its neighbours too, or, if it keeps failing, fail itself and let its own supervisor decide. Kest has that model, and the framework uses it for its own background work.

```kotlin
val queue = Supervisor("emails", Strategy.ONE_FOR_ONE, maxRestarts = 5, withinSeconds = 60, heartbeatTimeoutMillis = 30_000)
    .add(ChildSpec("sender") { ctx ->
        while (true) {
            ctx.heartbeat()                  // tells the watchdog this child is alive
            sendNext()                       // if this throws, the child is restarted
        }
    })
Thread.ofVirtual().start { queue.run() }     // blocks until stop() or until it gives up
```

| Option | Meaning |
|---|---|
| `Strategy.ONE_FOR_ONE` | restart only the child that failed |
| `Strategy.ONE_FOR_ALL` | restart every child when one fails, for children that depend on each other |
| `Strategy.REST_FOR_ONE` | restart the failed child and the ones started after it |
| `Restart.PERMANENT` | restart it whenever it stops, even after a normal return |
| `Restart.TRANSIENT` | restart it only after a crash |
| `Restart.TEMPORARY` | never restart it |
| `maxRestarts`, `withinSeconds` | the restart intensity. Past it, the supervisor stops its children and fails |
| `heartbeatTimeoutMillis` | a child that has not called `heartbeat()` for this long is treated as crashed, and restarted |

**Restart pauses grow.** The first restart waits 50 ms, then 100, 200, and so on up to 10 seconds, so a child that fails at once does not spin the CPU.

**Escalation.** When a supervisor exceeds its restart intensity, it stops its children and throws `SupervisorEscalation`. Put it under a parent with `ChildSpec.supervisor(child)`, and the parent restarts the whole subtree, with its own intensity limit. The tree therefore always has a point where a problem is loud: the top of the tree, which stops the process.

**Actors.** An actor is a state and a message handler, under a supervisor. A message that makes the handler throw crashes the actor, which starts again from its initial state. Its mailbox is kept, so the messages sent to it while it was crashing are still handled:

```kotlin
val counter = supervisor.actor<Int, String>("counter", init = { 0 }, handle = { n, msg ->
    if (msg == "boom") error("crash") else n + 1
})
counter.tell("hit")
```

**What Kest already supervises.** Queue workers, the outbox relay, the workflow scheduler, the Kafka consumer, the TCP accept loop, the Redis subscriber, and every message handler: a crashing handler answers its caller with an error and the service carries on. The process itself is protected too: an exception that escapes a thread is logged and reported, and an out-of-memory error in a worker started by `kest --processes=N` ends that process so the cluster supervisor starts a clean one (see [Concurrency model](/docs/concurrency#several-processes)).

Supervision keeps running work alive, but it does not make a non-idempotent call safe to repeat: use [`@Retry`](/docs/reliability/resilience#retry) for the calls and the [idempotency keys](/docs/reliability/idempotency-keys) for the writes.
''' + more(("Resilience", "reliability/resilience"), ("Concurrency model", "concurrency"), ("Transactional outbox", "reliability/transactional-outbox")))
