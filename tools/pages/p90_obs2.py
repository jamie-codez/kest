from gen_pages_lib import *

page("observability/overview", "Overview", "Know what your application is doing in production, and why.", '''
When something goes wrong at 3 a.m. you need to answer, quickly: **is it broken, where, and why?** Observability is having the data to answer that without guessing. It rests on four kinds of data, and each answers a different question:

| Data | Looks like | Answers | Kest page |
|---|---|---|---|
| **Metrics** | numbers over time | "Is something wrong? How bad?" (error rate, latency, memory) | [Metrics](/docs/platform/metrics) |
| **Traces** | the path of one request across services | "*Where* is it slow or failing?" | [OpenTelemetry](/docs/platform/opentelemetry), [Distributed tracing](/docs/observability/distributed-tracing) |
| **Logs** | lines of text | "*What* happened, in detail?" | [LGTM stack](/docs/observability/lgtm-stack) |
| **Errors** | grouped exceptions with stack traces | "What crashed, and who was affected?" | [Error monitoring](/docs/observability/error-monitoring) |

Plus two more things that are not data but act on it: **health checks** (is this instance fit to receive traffic?) and **alerts** (wake a human when a metric crosses a line).

```mermaid
flowchart TD
  U[A user's request] --> A[Your application]
  A --> M[Metrics: 1423 requests, 2% errors]
  A --> T[Trace: 212 ms = 40 DB + 150 payments]
  A --> L[Logs: card gateway timeout]
  A --> E[Error: GatewayTimeout, 37 users]
  M --> AL{Alert rule}
  AL -->|error rate above 5%| H[A human is paged]
  H --> D[Dashboard] --> T --> L
```

## Start small, in this order

1. **Health checks** and **error monitoring** (a few lines each). You learn when it is down and what crashed.
2. **Metrics** and the built-in **dashboard**. You see traffic, errors and latency.
3. **Alerts** on error rate and latency ([Production rules](/docs/observability/production-rules)). You are told instead of having to look.
4. **Logs and traces** together in Grafana, the [LGTM stack](/docs/observability/lgtm-stack), as soon as you have more than one service or one bug you cannot explain.

```kotlin
// step 1 and 2 in one place
Kest.run<AppModule> { import(SentryModule.forRoot { dsn = System.getenv("SENTRY_DSN") }, MetricsModule.forRoot { jvm = true }) }
app.http(adapter) {
    useHealth("/health/ready") { ormConnections(orm) }
    useMetrics()
    useMetricsDashboard()
}
```

## Words you will meet

- **Instrumentation:** code that produces observability data. Kest instruments HTTP, queues, schedules and more for you; you add your own (`@Traced`, a counter).
- **Collector:** a service that receives data from many applications and forwards it to storage (OpenTelemetry Collector, Grafana Alloy).
- **Cardinality:** how many different values a label has. Keep it low ([Metrics](/docs/platform/metrics)).
- **SLO:** a target you promise, such as "99.9% of requests succeed". Alerts are best tied to one.
- **Sampling:** keeping only a fraction of traces to save cost.

See [Choosing an APM](/docs/observability/choosing-an-apm) for where to send the data.
''' + more(("Health checks", "platform/health"), ("Going to production", "reference/production")))

page("observability/sdk", "SDK", "Instrument your own code: logs, metrics, traces and errors, side by side.", '''
Kest does not ship a vendor SDK of its own. It gives you four small APIs that map onto open standards, so there is nothing to lock you in. Here they are together, in one realistic service:

```kotlin
@Injectable
class CheckoutService(
    private val orders: OrderRepository,
    private val gateway: PaymentGateway,
    private val metrics: MetricsRegistry,
    private val tracing: Tracing,
    private val sentry: SentryReporter,
) {
    private val log = Logger("Checkout")
    private val paid = metrics.counter("checkout_paid_total", "Orders paid", "method")
    private val failed = metrics.counter("checkout_failed_total", "Payments that failed", "reason")
    private val latency = metrics.histogram("checkout_payment_seconds", "Time to charge a card")

    fun pay(order: Order, user: User): Receipt = tracing.span("checkout.pay") {                    // a TRACE span
        log.log("charging order ${order.id} (trace ${tracing.currentTraceId()})")                  // a LOG line, with the trace id
        try {
            val receipt = latency.time { gateway.charge(order) }                                    // a METRIC: how long it took
            paid.inc(order.method)                                                                  // a METRIC: one more paid order
            receipt
        } catch (e: CardDeclined) {
            failed.inc("declined")                                                                  // expected: count it, do not alert on it
            throw e
        } catch (e: Exception) {
            failed.inc("error")
            sentry.capture(e, tags = mapOf("method" to order.method), extra = mapOf("orderId" to order.id), user = mapOf("id" to user.id))   // an ERROR report
            throw e
        }
    }
}
```

| You want to | Use | Details |
|---|---|---|
| write a line about what happened | `Logger("Name").log / warn / error` | [Logging](/docs/application/logging); ship them with [Loki or OTLP](/docs/observability/lgtm-stack) |
| count things, time things, measure levels | `MetricsRegistry.counter / gauge / histogram`, `@Timed`, `@Counted` | [Metrics](/docs/platform/metrics) |
| see where time goes in a request | `tracing.span("name") { }`, `@Traced` | [Manual instrumentation](/docs/observability/manual-instrumentation) |
| be told about a failure | `sentry.capture(e, tags, extra, user)`; unhandled errors are automatic | [Error monitoring](/docs/observability/error-monitoring) |
| send errors somewhere else | `ErrorReporter` (HTTP) and `ErrorHooks.add` (everything else) | [Error monitoring](/docs/observability/error-monitoring#your-own-reporter) |

## Guidelines that keep instrumentation useful

- **Instrument decisions and boundaries**, not every line: calls to other systems, payments, retries, fallbacks.
- **One request id, everywhere.** The trace id in the log line is what links a log to a trace. Put it in your log messages, or ship logs with the `lgtm` sinks which add it for you.
- **Do not log secrets or personal data** (passwords, card numbers, tokens). Logs live longer than you think and are read by many people.
- **Expected failures are metrics, unexpected ones are errors.** A declined card is a normal outcome: count it. A timeout from the gateway is a bug or an outage: report it.
- **Keep it cheap.** A counter costs nanoseconds, a span a little more. All of it is queued and sent in the background, so it never slows a response.
- **Test it.** Metrics are plain objects: assert `paid.value("card") == 1.0`. Traces can use an in-memory exporter ([OpenTelemetry](/docs/platform/opentelemetry)).
''' + more(("Overview", "observability/overview"), ("Error monitoring", "observability/error-monitoring")))

page("observability/manual-instrumentation", "Manual instrumentation", "Add your own spans and metrics.", '''
Kest already traces every HTTP request and counts it. **Manual instrumentation** is adding the parts only you know about: *how long did the price calculation take*, *how many items were in the cart*.

## Spans

A span is a named, timed step inside a trace. Wrap the step:

```kotlin
@Injectable
class PricingService(private val tracing: Tracing, private val rules: RuleEngine) {

    fun price(cart: Cart): Money = tracing.span("pricing.calculate") {        // child of the current request's span
        val base = tracing.span("pricing.base") { rules.basePrice(cart) }
        val discounts = tracing.span("pricing.discounts") { rules.discounts(cart) }
        base - discounts
    }
}
```

An exception thrown inside marks the span as failed (with the exception recorded) and is rethrown, so error handling does not change. In the trace viewer the spans nest under `GET /cart/price` and you see which part took the time.

Add detail to the current span with the OpenTelemetry API, for example the number of items:

```kotlin
io.opentelemetry.api.trace.Span.current().setAttribute("cart.items", cart.items.size.toLong())
```

Or wrap a whole method with an annotation (the class and the method must be `open`, see [method decorators](/docs/core/decorators)):

```kotlin
@Traced("price-lookup") open fun lookup(sku: String): Price = ...
```

Put the trace id in a log line so the two can be linked: `log.info("slow quote (trace ${tracing.currentTraceId()})")`.

## Metrics

```kotlin
@Injectable
class Orders(private val metrics: MetricsRegistry) {
    private val placed = metrics.counter("orders_placed_total", "Orders placed", "channel")
    private val value = metrics.histogram("order_value_dollars", "Order value", doubleArrayOf(10.0, 50.0, 100.0, 500.0))
    init { metrics.gauge("orders_open", "Open orders") { openOrders().toDouble() } }          // read at each scrape

    fun place(o: Order) { placed.inc("web"); value.observe(o.total) }
}
```

`counter`, `gauge` (set, `inc`, `dec`), `histogram` (`observe`, `time { }`), a callback gauge, and `collector` for a family computed at scrape time. Asking for the same name twice returns the same metric; a name used for a different kind is an error, and so is a wrong number of label values. See [Metrics](/docs/platform/metrics) for what the three kinds mean and how to name and label them.

## On methods

```kotlin
@Injectable
open class Checkout {
    @Timed("checkout_seconds") @Counted("checkout_calls_total") open fun pay(order: Order) { ... }
}
```

`@Timed` observes the duration into a histogram with the labels `class`, `method`, `outcome` (`ok` or `error`); `@Counted` counts calls with the same labels. Both need an `open` class and method.

## Which one do I use?

| I want to know... | Use |
|---|---|
| how many times, per minute | a counter |
| how long it takes, as percentiles | a histogram (or `@Timed`) |
| a current level (queue length) | a gauge |
| why *this one* request was slow | a span |
''' + more(("OpenTelemetry", "platform/opentelemetry"), ("Metrics", "platform/metrics"), ("SDK", "observability/sdk")))

page("observability/distributed-tracing", "Distributed tracing", "Follow one request across many services.", '''
When one user action touches several services (the website calls *orders*, which calls *payments* and *inventory*), a log line in each service does not tell you which belong together. **Distributed tracing** gives the whole action one **trace id** and passes it from service to service, so you can see the complete path and where the time went.

```mermaid
sequenceDiagram
  participant U as Browser
  participant O as orders
  participant P as payments
  participant I as inventory
  U->>O: POST /orders
  Note over O: trace 4bf9..., span A
  O->>P: POST /charge  (traceparent: 4bf9...-A)
  Note over P: trace 4bf9..., span B (child of A)
  P-->>O: 200
  O->>I: POST /reserve (traceparent: 4bf9...-A)
  I-->>O: 200
  O-->>U: 201
```

The id travels in an HTTP header, **`traceparent`**, defined by the W3C Trace Context standard (so a Kest service can join a trace started by a Java, Node or Go service, and the other way round).

## Turn it on in each service

```kotlin
Kest.run<AppModule> { import(OpenTelemetryModule.forRoot { serviceName = "orders"; otlpEndpoint = "http://tempo:4317" }) }
app.http(adapter) { useTracing(tracing) }                                           // a server span per request, continues the caller's trace
HttpClientModule.register { interceptor(TracingClientInterceptor(tracing)) }        // client spans + the header on outgoing calls
```

The first line gives each service its own **name** in the trace viewer; the middleware **reads** `traceparent` on the way in; the client interceptor **writes** it on the way out. A request without the header starts a new trace.

## Reading a trace

In Grafana, Jaeger or any viewer a trace is a waterfall: each bar is a span, nested under its parent, its length is its duration. Look for the **longest bar with no children** (that is where time is spent), for **red** spans (errors), and for **gaps** (time spent waiting in a queue or on the network between services).

## What is and is not propagated

| Boundary | Propagated? |
|---|---|
| HTTP in (server span) | yes |
| HTTP out with the traced client | yes |
| Queue jobs, message brokers, WebSockets, scheduled jobs | **not yet**: a job starts a new trace. Pass the trace id in the message yourself (`tracing.currentTraceId()`) and log it, to link them by hand |

## Sampling

Tracing every request is expensive at scale. `sampleRatio = 0.1` keeps 10% of new traces. The decision is made at the first service and **passed along**, so a trace is kept complete or dropped completely. To always keep errors you need *tail sampling*, which is done in an OpenTelemetry Collector, not in the application.

## Troubleshooting

- **Two services, two separate traces:** the caller did not use the traced client (no `traceparent` sent), or a proxy removed the header.
- **No traces at all:** check `otlpEndpoint` (gRPC port 4317, not 4318), and that the application flushed (spans are exported in batches every few seconds).
''' + more(("OpenTelemetry", "platform/opentelemetry"), ("LGTM stack", "observability/lgtm-stack"), ("Manual instrumentation", "observability/manual-instrumentation")))

page("observability/dashboard", "Dashboard", "A live page of request rates, errors and latency, with no other server needed.", '''
```kotlin
app.http(adapter) {
    useMetrics()
    useMetricsDashboard(path = "/_dashboard", service = "shop-api")
}
```

Open `http://localhost:8080/_dashboard`. You get seven numbers and a table, refreshed every three seconds:

| Card | Means | Worry when |
|---|---|---|
| **Requests/s** | traffic in the last few seconds | it drops to 0 unexpectedly, or spikes |
| **5xx rate** | share of requests that failed on the server | above a few percent |
| **p50** | half of the requests were faster than this | rises: everything is slower |
| **p95** | 95 of 100 requests were faster | rises while p50 stays flat: a *few* requests are slow |
| **p99** | the slowest 1 in 100 | a very long tail means a slow dependency or lock |
| **In flight** | requests being handled right now | keeps growing: requests pile up faster than you finish them |
| **Total** | requests since start | |

Below is a table of routes with their request and 5xx counts, busiest first; a route with failures is highlighted. This points you to the endpoint to look at first.

```mermaid
flowchart LR
  B[Browser tab /_dashboard] -- "every 3 s" --> M["GET /metrics (same app)"]
  B --> C[computes rates and percentiles in the browser]
```

## How it works, and what it is for

The page reads your own `/metrics` text every three seconds and computes the rates **in the browser** from the difference between two reads. The server keeps no extra data and does no extra work. That means:

- It shows **what happened since you opened the page** and only for the instance that answered. Reload and the history is gone.
- It needs nothing installed: use it in development, on a staging box, or to check a deployment right now.
- For **history, several instances and alerts**, use Prometheus and Grafana: the [LGTM stack](/docs/observability/lgtm-stack) generates a Grafana dashboard with the same panels over time.

The percentiles are read from the histogram **buckets**, so they are bucket upper bounds (for example "p95 = 250 ms" means "at most 250 ms"), accurate enough to spot trends but not exact.

## Keeping it private

The dashboard shows route names and traffic. Do not expose it publicly: mount it only when wanted (`if (System.getenv("ENV") != "production") useMetricsDashboard()`), or put it behind your network or a reverse proxy that requires a login.

## Alert rules from the same place

`GET /_dashboard/alerts.yml` returns ready-made Prometheus alert rules for this service: see [Production rules](/docs/observability/production-rules).
''' + more(("Metrics", "platform/metrics"), ("Production rules", "observability/production-rules"), ("LGTM stack", "observability/lgtm-stack")))

page("observability/production-rules", "Production rules", "Alerts that wake someone up only when it matters.", '''
A dashboard needs someone looking at it. An **alert** looks for you: when a number crosses a line for long enough, it sends a message to Slack, email or a pager. The art is to alert on **what users feel** (errors, slowness, being down), not on every technical blip, or people learn to ignore the alerts.

```mermaid
flowchart LR
  A[Your app /metrics] --> P[Prometheus<br/>evaluates rules every minute]
  P -->|rule is true for 5 min| AM[Alertmanager]
  AM -->|severity=page| PD[PagerDuty / phone]
  AM -->|severity=ticket| S[Slack channel]
```

## Generate the rules

```kotlin
File("alerts.yml").writeText(ProductionRules.yaml(
    service = "shop-api", errorRatio = 0.05, p95Seconds = 1.0, inFlight = 200, forDuration = "5m"))
```

Or fetch them from a running service: `GET /_dashboard/alerts.yml` (see [Dashboard](/docs/observability/dashboard)). Put the file next to `prometheus.yml` and list it under `rule_files`:

```yaml
# prometheus.yml
rule_files: ["alerts.yml"]
alerting:
  alertmanagers: [{ static_configs: [{ targets: ["alertmanager:9093"] }] }]
```

## The four alerts

| Alert | Fires when | Why it matters | Severity |
|---|---|---|---|
| `ShopApiHighErrorRate` | more than 5% of requests are 5xx for 5 minutes | users are getting errors | **page** |
| `ShopApiSlowRequests` | p95 latency above 1 s for 5 minutes | the site feels broken even though it "works" | ticket |
| `ShopApiDown` | Prometheus cannot scrape the service for 2 minutes | the process is gone or unreachable | **page** |
| `ShopApiRequestsPilingUp` | over 200 requests in flight for 2 minutes | requests arrive faster than they finish: a stuck dependency or exhausted pool | ticket |

The `for: 5m` part means the condition must hold for five minutes, so a single bad second does not wake anyone. `ShopApiDown` expects your Prometheus **job name** to equal the service name.

## Route alerts to people (Alertmanager)

```yaml
route:
  receiver: slack
  routes:
    - matchers: [severity="page"]
      receiver: pagerduty
receivers:
  - name: slack
    slack_configs: [{ channel: "#alerts", api_url: "https://hooks.slack.com/services/..." }]
  - name: pagerduty
    pagerduty_configs: [{ routing_key: "..." }]
```

## Make them yours

These are starting points. Tune the numbers to your normal traffic (a service that always has 2% errors needs a different line), and add alerts for what your business needs: payments failing, the [outbox](/docs/reliability/transactional-outbox) dead-letter count above zero, the queue backlog growing.

```yaml
- alert: OutboxDeadLetters
  expr: outbox_dead_total > 0
  for: 1m
  annotations: { summary: "Messages gave up: look at outbox.deadLetters()" }
```

(Export `outbox_dead_total` with a gauge on `outbox.deadCount()`, see [Metrics](/docs/platform/metrics).)

## Good alerts

- Every alert should need **a human to do something**. If it fires and nobody acts, delete it.
- Write down **what to do** (a runbook link in the annotation).
- **Page** for user-visible, urgent problems; **ticket** (a Slack message) for the rest.
- Alert on **symptoms** (errors, latency) rather than causes (CPU at 80%): high CPU with happy users is not an emergency.
''' + more(("Dashboard", "observability/dashboard"), ("Metrics", "platform/metrics"), ("Error monitoring", "observability/error-monitoring")))

page("observability/mcp-server", "MCP server", "Let AI assistants use your application's data and actions safely.", '''
## What is MCP?

**MCP (the Model Context Protocol)** is an open standard that lets an AI assistant (Claude, an IDE agent, a custom agent) use tools that *you* provide. Instead of the assistant guessing, it can ask your application: *"find product A1"*, *"how many orders are late?"*, *"restock this item"*. Your application stays in control: it decides what is offered, who may call it and what each call can do.

```mermaid
sequenceDiagram
  participant AI as AI assistant
  participant K as Your Kest app (MCP server)
  AI->>K: tools/list
  K-->>AI: find_product, restock, low-stock resource ...
  AI->>K: tools/call find_product {sku: "A1"}
  K-->>AI: { "sku": "A1", "stock": 7 }
```

An MCP server offers three things:

| Primitive | Meaning | Example |
|---|---|---|
| **Tool** | an action the AI can *call* | `find_product(sku)`, `restock(sku, amount)` |
| **Resource** | data the AI can *read* at a fixed address | `inventory://low-stock` |
| **Prompt** | a reusable, ready-made question | `restock_plan(category)` |

## Build one in three steps

**1. Mark methods of your normal services.** The method's parameters become the tool's inputs, its description tells the AI when to use it:

```kotlin
@Injectable
class Inventory(private val repo: ProductRepository) {

    @McpTool("find_product", "Looks a product up by its SKU. Returns null when there is none.", readOnly = true)
    fun find(sku: String): Product? = repo.findBySku(sku)

    @McpTool("restock", "Adds stock to a product. Changes data.", destructive = false)
    fun restock(sku: String, amount: Int, note: String?): String { repo.add(sku, amount); return "restocked $sku by $amount" }

    @McpResource("inventory://low-stock", "Products running low", "application/json")
    fun lowStock(): List<Product> = repo.lowStock()

    @McpPrompt("restock_plan", "Drafts a restock plan")
    fun plan(category: String) = "Plan a restock for $category using the inventory://low-stock resource."
}
```

**2. Import the module** and set the rules:

```kotlin
Kest.run<AppModule> {
    import(McpModule.forRoot {
        name = "inventory"; version = "1.0.0"
        instructions = "Use find_product before restock. Never restock more than 1000 at once."   // shown to the AI
        bearerToken = System.getenv("MCP_TOKEN")                                                    // required: Authorization: Bearer ...
        allowedOrigins = setOf("https://app.example.com")                                           // protects against browser attacks
        authorize = { request -> request.header("x-team") == "ops" }                                // any extra check
    })
}
```

**3. Mount it** in the HTTP server: `app.http(adapter) { useMiddleware(mcp.middleware("/mcp")) }`. Point the assistant at `https://your-host/mcp` with the token.

## Rules for good tools

- **Describe them for a reader who cannot see your code.** The description is the AI's only guide: say what it does, what it returns and when *not* to use it.
- **Mark `readOnly = true`** for tools that only read, and `destructive = true` for ones that delete or cannot be undone; assistants use this to decide when to ask the human first.
- **Optional parameters must be nullable** (`note: String?`). Kotlin default values are not visible to the framework; a non-nullable parameter is required.
- **Validate inside the tool** as you would for an HTTP endpoint: an AI can send wrong values. A tool that throws is reported back to the model as an error (`isError`), so it can correct itself, not as a crash.
- **Least privilege.** Offer only what the assistant needs, scope the token, and put dangerous actions behind your own limits (the `1000` above), not behind the AI's good manners.
- **Return small, useful data**, not whole database rows.
- Also give the same method to your own agents with `@AiTool` ([AI tools](/docs/ai/tools)).

## Testing

```kotlin
val mcp = McpTestClient(module.get<McpServer>())
assertEquals("restocked A1 by 5", mcp.call("restock", mapOf("sku" to "A1", "amount" to 5)).text)
```

See [MCP testing](/docs/mcp/testing). Details of the protocol support are in [Transports](/docs/mcp/transports) (HTTP only; no stdio).
''' + more(("MCP overview", "mcp/overview"), ("Primitives", "mcp/primitives"), ("AI tools", "ai/tools")))

page("observability/choosing-an-apm", "Choosing an APM", "Where to send your data.", '''
An **APM** (application performance monitoring) tool stores and shows your traces, metrics, logs and errors. Kest emits **open formats**, so you can choose any backend, and change your mind later without touching application code.

| You have | Traces to | Metrics | Logs | Errors |
|---|---|---|---|---|
| **Grafana stack** (self-hosted or Grafana Cloud) | Tempo (OTLP) | Prometheus / Mimir | Loki | Sentry or GlitchTip |
| **Datadog** | the Datadog Agent's OTLP port | OTLP or Prometheus scrape | OTLP | Datadog or Sentry |
| **New Relic, Honeycomb, Elastic, Dynatrace** | their OTLP endpoint | OTLP | OTLP | their own, or Sentry |
| **Nothing yet** | Jaeger (one free container) | Prometheus | the console + `docker logs` | Sentry's hosted free tier |

| Kest side | Protocol | Page |
|---|---|---|
| traces | OTLP (gRPC) | [OpenTelemetry](/docs/platform/opentelemetry) |
| metrics | Prometheus text at `/metrics`, **or** OTLP push | [Metrics](/docs/platform/metrics) |
| logs | Loki push, **or** OTLP | [LGTM stack](/docs/observability/lgtm-stack) |
| errors | Sentry protocol | [Error monitoring](/docs/observability/error-monitoring) |

## How to decide

- **Start with what your team already runs.** The best tool is the one people open.
- **Open source and self-hosted** (the Grafana stack) costs servers and attention, not licence fees; **hosted** services cost per volume but need no operating. Grafana Cloud offers both with the same protocols.
- **Watch the bill, not just the features:** log volume and metric cardinality are what hosted tools charge for. Ship `WARN` and above if logs are expensive; keep labels low-cardinality; sample traces.
- **Use a Collector** (OpenTelemetry Collector or Grafana Alloy) once you have many services: applications send to it, and it forwards, filters and samples. Changing backends then means changing one config file.

## Honest status

Verified in this repository: a real Grafana Loki, Prometheus, Tempo and Grafana (the [LGTM stack](/docs/observability/lgtm-stack)). Not tested: any vendor's **hosted** backend (Datadog, New Relic, Honeycomb...). The protocols are standard, so it should work with their OTLP endpoints and API-key headers, but check with a small test first.
''' + more(("OpenTelemetry", "platform/opentelemetry"), ("LGTM stack", "observability/lgtm-stack")))
