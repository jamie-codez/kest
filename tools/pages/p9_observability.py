import os
from gen_pages_lib import *
# these four were written by hand; from now on they are generated here
for slug in ["platform/health", "platform/metrics", "platform/opentelemetry", "observability/error-monitoring"]:
    f = os.path.join(ROOT, slug + ".mdx")
    if os.path.exists(f) and MARK not in open(f).read(): os.remove(f)

# ====================================================================== health
page("platform/health", "Health checks", "Tell the load balancer and Kubernetes whether this instance can serve traffic.", '''
A **health check** is a URL that answers one question: *is this instance OK?* Whoever runs your application (Kubernetes, a load balancer, a monitoring tool) calls it every few seconds. It answers `200` when healthy and `503` when not, and the caller acts: it stops sending traffic to the sick instance, or restarts it.

```kotlin
app.http(adapter) {
    useHealth("/health") {
        check("database") { orm.connection("main").ping() }          // throws or returns false = down
        memoryHeap(800_000_000)                                      // down when more than 800 MB of heap is in use
        disk("/", maxUsedFraction = 0.9)                             // down when the disk is more than 90% full
        httpPing("payments", "https://pay.example/status")           // down unless it answers with a status below 500
    }
}
```

```
GET /health   ->  200
{ "status": "ok", "info":    { "database": { "status": "up" }, "disk": { "status": "up", "usedFraction": 0.41 } },
  "error": {}, "details": { ... } }

GET /health   ->  503     (the database is down)
{ "status": "error", "error": { "database": { "status": "down", "message": "Connection refused" } }, ... }
```

The route skips your global guards, so probes need no token. It is not cached.

## The two questions: *alive* and *ready*

Kubernetes (and most platforms) ask two different things, and mixing them up causes outages:

| Probe | Question | If it fails | What to check |
|---|---|---|---|
| **liveness** | "Is the process stuck beyond repair?" | the instance is **restarted** | almost nothing: just that the process answers |
| **readiness** | "Can it serve requests *right now*?" | the instance gets **no traffic** (but is not restarted) | the database, caches, required services |

Do **not** put the database in the liveness check. If the database has a ten-minute outage, every instance would be restarted over and over, which makes recovery slower. Use two endpoints:

```kotlin
app.http(adapter) {
    useHealth("/health/live") { }                                              // no checks: answers 200 while the process runs
    useHealth("/health/ready") {
        ormConnections(orm)                                                    // one check per configured database connection (package health-orm)
        check("redis") { redis.ping() }
    }
}
```

```yaml
# Kubernetes
livenessProbe:  { httpGet: { path: /health/live,  port: 8080 }, periodSeconds: 10, failureThreshold: 3 }
readinessProbe: { httpGet: { path: /health/ready, port: 8080 }, periodSeconds: 5,  failureThreshold: 2 }
startupProbe:   { httpGet: { path: /health/ready, port: 8080 }, periodSeconds: 2,  failureThreshold: 60 }   # waits for slow start-up
```

## Writing your own check

```kotlin
useHealth("/health/ready") {
    check("queue-backlog") {                    // return false or throw to be down
        queue.waiting("emails") < 10_000
    }
    indicator {                                  // build the whole result, with details
        val lag = consumer.lagSeconds()
        HealthIndicatorResult("consumer-lag", lag < 60, mapOf("lagSeconds" to lag))
    }
}
```

A check that throws is reported as *down* with the exception message, it never crashes the endpoint. Keep checks **fast** (a few hundred milliseconds): a probe that takes longer than its timeout counts as a failure. Checks run one after the other on each request, so many slow checks add up.

## Good practice

- **Check dependencies you cannot work without.** A broken *optional* dependency (a recommendation service) should degrade a feature, not take the instance out of rotation.
- Keep the endpoint **cheap and safe to call often**: a ping query, not a count over a big table.
- **Do not expose details publicly.** The body lists dependency names and error messages. Put the health port behind your network, or serve only the status to the outside.
- Call a health report from code with `HealthCheckService.check { ... }`, for example to refuse to start a job when a dependency is down.

## Testing

`HealthCheckService.check { check("x") { false } }.ok` is `false` and does not need a server.
''' + more(("Resilience", "reliability/resilience"), ("Metrics", "platform/metrics"), ("Going to production", "reference/production")))

# ====================================================================== metrics
page("platform/metrics", "Metrics", "Numbers about your running application: how many, how fast, how full.", '''
Logs tell you **what happened** to one request. **Metrics** tell you **how the whole application is doing** over time: requests per second, how many fail, how slow the slowest ones are, how much memory is used. They are tiny (a number and a timestamp), cheap to store for months, and they are what you draw on a dashboard and alert on.

```mermaid
flowchart LR
  A[Your app<br/>counters, gauges, histograms] -- "GET /metrics every 15 s" --> P[(Prometheus)]
  P --> G[Grafana dashboards]
  P --> AL[Alerts]
```

Your application only **keeps the numbers** and shows them at `GET /metrics`; a server called **Prometheus** comes to read them regularly (this is called *scraping*) and stores the history. Or, if you cannot be scraped, the application can [push](/docs/platform/opentelemetry#sending-metrics-with-otlp) them instead.

## Turn it on

```kotlin
Kest.run<AppModule> { import(MetricsModule.forRoot { jvm = true }) }
app.http(adapter) { useMetrics(registry) }          // GET /metrics, and measures every request
```

Open `http://localhost:8080/metrics` and you will see plain text like:

```
http_requests_total{method="GET",route="/users/{id}",status="200"} 1423
http_request_duration_seconds_bucket{method="GET",route="/users/{id}",le="0.05"} 1390
jvm_memory_used_bytes{area="heap"} 183500000
```

## The three kinds of metric

| Kind | Real-life picture | Goes | Example |
|---|---|---|---|
| **Counter** | a car's odometer | only up | requests served, orders placed, errors |
| **Gauge** | a fuel gauge or thermometer | up and down | requests in flight right now, queue length, open connections |
| **Histogram** | a tally of how many fell into each range | each value is dropped in a bucket | how long requests took, order values |

You do not look at a counter's raw value (it only grows). You look at its **rate**: "requests *per second* over the last 5 minutes". A histogram lets you ask for **percentiles**: "95% of requests took less than 120 ms" (the *p95*). Averages hide slow requests; percentiles show them.

## What is measured for you

| Metric | Labels |
|---|---|
| `http_requests_total` | `method`, `route`, `status` |
| `http_request_duration_seconds` (histogram) | `method`, `route` |
| `http_requests_in_flight` | |
| `jvm_memory_used_bytes`, `jvm_memory_max_bytes` | `area` |
| `jvm_threads_live`, `jvm_threads_peak`, `jvm_classes_loaded` | |
| `jvm_gc_collections_total`, `jvm_gc_pause_seconds_total` | `gc` |
| `process_uptime_seconds`, `process_cpu_usage`, `system_load_average`, `system_cpu_count` | |

`route` is the path with ids folded to `{id}` (numbers, UUIDs and long hex strings), so the label stays small however many records you have. Scrapes of `/metrics` itself are not counted.

## Your own

Measure what your business cares about, not just the technology:

```kotlin
@Injectable
class Orders(private val metrics: MetricsRegistry) {
    private val placed = metrics.counter("orders_placed_total", "Orders placed", "channel")
    private val value = metrics.histogram("order_value_dollars", "Order value", doubleArrayOf(10.0, 50.0, 100.0, 500.0))
    init { metrics.gauge("orders_open", "Open orders") { openOrders().toDouble() } }          // read at each scrape

    fun place(o: Order) { placed.inc("web"); value.observe(o.total) }
}
```

`counter`, `gauge` (set, `inc`, `dec`), `histogram` (`observe`, `time { }`), a callback gauge, and `collector` for a family computed at scrape time. Asking for the same name twice returns the same metric; a name used for a different kind is an error, and so is a wrong number of label values.

## Method decorators

```kotlin
@Injectable
open class Checkout {
    @Timed("checkout_seconds") @Counted("checkout_calls_total") open fun pay(order: Order) { ... }
}
```

`@Timed` observes the duration into a histogram with the labels `class`, `method`, `outcome` (`ok` or `error`); `@Counted` counts calls with the same labels. Both need an `open` class and method, see [method decorators](/docs/core/decorators).

## Naming and labels (this is where people go wrong)

- **Names:** `snake_case`, a unit suffix, and `_total` on counters: `orders_placed_total`, `checkout_duration_seconds`, `queue_depth`. Use base units (seconds, bytes), never milliseconds.
- **Labels split one metric into many series.** `orders_placed_total{channel="web"}` and `{channel="app"}` are two series, which is good: you can sum or compare them.
- **Never use an unbounded value as a label:** a user id, an email, a full URL, an order id. Each distinct value creates a new series stored forever; a million users make a million series and bring Prometheus down. This is called a *cardinality explosion*. Labels should have **tens** of values, not thousands. Put ids in logs and traces instead.

## Reading them in Prometheus (PromQL)

| You want | Query |
|---|---|
| requests per second | `sum(rate(http_requests_total[5m]))` |
| share of failures | `sum(rate(http_requests_total{status=~"5.."}[5m])) / sum(rate(http_requests_total[5m]))` |
| p95 latency | `histogram_quantile(0.95, sum by (le) (rate(http_request_duration_seconds_bucket[5m])))` |
| busiest routes | `topk(5, sum by (route) (rate(http_requests_total[5m])))` |
| heap in use | `jvm_memory_used_bytes{area="heap"}` |

## Getting the numbers into Prometheus

```yaml
# prometheus.yml
scrape_configs:
  - job_name: shop-api
    metrics_path: /metrics
    scrape_interval: 15s
    static_configs: [{ targets: ["shop-api:8080"] }]
```

For a whole ready-made stack (Prometheus, Grafana, Loki, Tempo) see the [LGTM stack](/docs/observability/lgtm-stack). For a quick look without any server, use the built-in [dashboard](/docs/observability/dashboard). Alert rules are in [Production rules](/docs/observability/production-rules).

## Testing

Create a `MetricsRegistry()` in the test, run the code, and assert `counter.value("web")` or search `registry.expose()` for the line. 3200 requests from 16 threads are counted exactly in the test suite.
''' + more(("OpenTelemetry", "platform/opentelemetry"), ("LGTM stack", "observability/lgtm-stack"), ("Dashboard", "observability/dashboard")))

# ====================================================================== opentelemetry
page("platform/opentelemetry", "OpenTelemetry", "Traces, metrics and logs in the open standard every monitoring tool understands.", '''
**OpenTelemetry** (OTel) is the industry standard for observability data. It defines three kinds of data and one wire format (**OTLP**) that Grafana, Datadog, New Relic, Honeycomb, Elastic and nearly every other tool accept, so you are not tied to a vendor.

| Signal | Answers | Kest |
|---|---|---|
| **Traces** | "where did the time go in *this* request, across services?" | `Tracing`, `useTracing`, `@Traced` (below) |
| **Metrics** | "how is the system doing?" | [`OtlpMetricsExporter`](#sending-metrics-with-otlp), or Prometheus scraping ([Metrics](/docs/platform/metrics)) |
| **Logs** | "what happened?" | [`OtlpLogSink`](#sending-logs-with-otlp) |

## Tracing

A **trace** is the story of one request. It is made of **spans**: one per step (the HTTP request, a database call, a call to another service), each with a start time, a duration and a parent. Drawn out, you see exactly which step was slow:

```
GET /orders/7                                    [=================== 212 ms ===================]
  OrderService.load                                [=== 40 ms ===]
  POST payments/charge  (client span)                              [============ 150 ms ============]
     POST /charge       (server span in the payments service)         [========= 138 ms =========]
```

```kotlin
Kest.run<AppModule> {
    import(OpenTelemetryModule.forRoot { serviceName = "orders"; otlpEndpoint = "http://collector:4317"; sampleRatio = 0.25 })
}
val tracing = app.get(Tracing::class)
app.http(adapter) { useTracing(tracing) }
```

| Option | |
|---|---|
| `serviceName`, `serviceVersion` | the resource attributes: how this service is named in the trace viewer |
| `otlpEndpoint` | OTLP over gRPC, e.g. `http://localhost:4317` (the collector, Tempo, Jaeger) |
| `exporter` | any `SpanExporter` instead (console, an in-memory one for tests) |
| `immediate` | export each span as it ends instead of in batches |
| `sampleRatio` | the share of **new** traces kept; a request that arrives with a sampled context is always kept |

**Sampling** decides how many traces you keep. At 1.0 every request is traced (fine in development, costly under load). `0.05` keeps 5% of new traces. Because the decision is made once at the start and passed along, a trace is either complete across all services or absent, never half.

### What you get

- A **server span** for each request, named like `GET /users/{id}`, with `http.request.method`, `url.path`, `http.route`, `http.response.status_code`, and errors recorded. The `/metrics` and `/health` paths are not traced.
- A `traceparent` header on the request **continues the caller's trace**; the response carries `traceparent` back.
- Outgoing calls become **client spans** and pass the context on:

```kotlin
HttpClientModule.register { interceptor(TracingClientInterceptor(tracing)) }
```

- `@Traced("price-lookup") open fun lookup(...)` wraps a method in a child span (an `open` class and method, see [method decorators](/docs/core/decorators)); an exception marks it failed.
- By hand: `tracing.span("name") { ... }`, `tracing.tracer`, and `tracing.currentTraceId()` to put in log lines.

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

## Sending metrics with OTLP

Normally Prometheus **scrapes** `/metrics`. Use OTLP when it cannot reach you (a short-lived job, a serverless function, a firewall) or when your backend takes OTLP (Grafana Cloud, Datadog, an OpenTelemetry Collector). `OtlpMetricsExporter` **pushes** the same registry:

```kotlin
// package: lgtm
val exporter = OtlpMetricsExporter(
    registry = MetricsRegistry.default, endpoint = "http://collector:4318",   // OTLP over HTTP, the exporter adds /v1/metrics
    serviceName = "orders", environment = "production", version = "1.4.2",
    interval = Duration.ofSeconds(15),
).start()
```

Counters go out as cumulative sums, gauges as gauges and histograms as explicit-bucket histograms, so rates and percentiles computed by the backend match what a scrape would give. Prometheus itself accepts OTLP when started with `--enable-feature=otlp-write-receiver`: use the endpoint `http://prometheus:9090/api/v1/otlp`. `exporter.close()` pushes once more, which is what a short job wants before it exits. `exporter.failures` counts pushes that were refused.

## Sending logs with OTLP

```kotlin
Logger.overrideLogger(OtlpLogSink("http://collector:4318", serviceName = "orders", environment = "production"))
```

Every log line becomes an OTLP log record with its level, the logger name (`Orders`), exception details, and **the trace and span id of the request that wrote it**. In Grafana you click from a slow trace to the exact log lines of that request, and the other way round. Lines still go to the console. Sending happens in the background from a bounded queue, so logging never waits for the network; when the collector is down the oldest lines are dropped (`sink.dropped`).

Grafana Loki accepts OTLP logs at `http://loki:3100/otlp`.

## Putting the trace id in your own logs

```kotlin
log.info("charging order ${order.id} (trace ${tracing.currentTraceId()})")
```

## Verified against real servers

The tracing was tested with an in-memory exporter, and **against a real Grafana Tempo** (a request's trace is found by searching for its service). The OTLP log sink was tested against a real Grafana Loki and the OTLP metrics exporter against a real Prometheus: the values written arrive with their labels. Not built: tracing of ORM queries and messaging transports, and baggage.
''' + more(("LGTM stack", "observability/lgtm-stack"), ("Metrics", "platform/metrics"), ("Manual instrumentation", "observability/manual-instrumentation")))

# ====================================================================== LGTM
page("observability/lgtm-stack", "LGTM stack (Grafana)", "Logs, traces and metrics in Grafana, from one module.", '''
**LGTM** is the Grafana open-source observability stack. Each letter is a tool, and each answers one question:

| | Tool | Stores | Question |
|---|---|---|---|
| **L** | **Loki** | logs | "what did the application say?" |
| **G** | **Grafana** | nothing: it draws | "show me everything in one place" |
| **T** | **Tempo** | traces | "where did this request spend its time?" |
| **M** | **Mimir** (or **Prometheus**) | metrics | "how is it doing over time?" |

```mermaid
flowchart LR
  subgraph app[Your Kest application]
    L[logs] ; T[traces] ; M[metrics /metrics]
  end
  L -- push --> Loki
  T -- OTLP --> Tempo
  Prom[Prometheus] -- scrape --> M
  Loki --> Grafana
  Tempo --> Grafana
  Prom --> Grafana
```

The `lgtm` package connects your application to all four with one module, and generates the files to run the stack on your machine.

## 1. Add the module

```kotlin
Kest.run<AppModule> {
    import(LgtmModule.forRoot {
        serviceName = "shop-api"
        environment = "production"
        version = "1.4.2"
        lokiUrl = "http://loki:3100"             // logs are pushed here; blank = not shipped
        tempoEndpoint = "http://tempo:4317"      // spans are exported here (OTLP gRPC); blank = not exported
    })
}

app.http(adapter) { useLgtm() }                  // /metrics for Prometheus, and a span for every request
```

That is all. From now on:

- every request is a **trace** (continuing the caller's, if it sent a `traceparent`);
- every log line (`Logger("x").log(...)`) goes to Loki **with the trace id** of the request that wrote it;
- `GET /metrics` serves the HTTP and JVM metrics for Prometheus to scrape.

| Option | |
|---|---|
| `serviceName`, `environment`, `version` | how this service is labelled everywhere |
| `lokiUrl`, `lokiLabels` | Loki's address; extra labels (keep them few: each distinct value is a new log stream) |
| `tempoEndpoint`, `sampleRatio` | Tempo's OTLP address; the share of new traces kept |
| `otlpMetricsEndpoint`, `metricsPushInterval` | **push** metrics over OTLP instead of being scraped (Mimir, Grafana Cloud, an OTel Collector) |
| `minLogLevel` | the lowest level shipped (default `LOG`; use `WARN` to ship less) |
| `registry` | which `MetricsRegistry` to expose (the shared default) |

## 2. Run the stack locally

```kotlin
LgtmStack.writeTo(File("observability"), service = "shop-api", appPort = 8080)
```

```
docker compose -f observability/docker-compose.yml up -d
open http://localhost:3000          # Grafana: the "shop-api (Kest)" dashboard is already there
```

This writes a `docker-compose.yml` (Prometheus, Loki, Tempo, Grafana), the Prometheus and Tempo configuration, the Grafana **data sources** (already linked so that a log line's `trace_id` opens the trace in Tempo, and a trace opens its logs), and a **dashboard** with request rate, 5xx ratio, p50/p95/p99 latency, requests by status, requests in flight, busiest routes, JVM memory, your logs and your recent traces.

Use the files as a starting point for development and testing. A production stack needs persistent storage, authentication and sizing: follow the Grafana documentation, or use Grafana Cloud (point the same options at its URLs, with its credentials in `headers`).

## 3. A walk-through: find out why a request was slow

1. In the dashboard, the **latency** panel shows p99 jumped to 3 s at 14:05.
2. Open the **Recent traces** panel and pick a slow trace: the waterfall shows the call to `payments` took 2.9 s.
3. Click the span's **Logs** link: Grafana opens Loki filtered to this request's `trace_id`, and you read "card gateway timeout, retrying".

Metrics told you *that* something was wrong, the trace *where*, and the logs *why*.

## Just the pieces

You do not have to use the module. Each part works alone:

```kotlin
Logger.overrideLogger(LokiLogSink("http://loki:3100", labels = mapOf("service" to "shop-api", "env" to "prod")))   // logs to Loki
Logger.overrideLogger(OtlpLogSink("http://collector:4318", "shop-api"))                                       // logs over OTLP
OtlpMetricsExporter(registry, "http://collector:4318", "shop-api").start()                                    // metrics over OTLP
File("shop.json").writeText(GrafanaDashboard.json("shop-api"))                                                // just the dashboard
```

Use `CompositeLogSink(console, loki)` to send logs to several places.

## Guarantees and limits

- **Logging never slows a request.** Lines are queued and sent in the background in batches. If Loki is down or slow, the **oldest** queued lines are dropped, never the request; `lokiSink.dropped` and `failed` count what was lost.
- **Delivery is at most once.** Observability data is worth having, not worth blocking for.
- Call `container.get(LgtmService::class).flush()` before a short-lived job exits so the last lines are sent. Closing the container does it too.
- **Verified against real servers:** logs through Loki's push API and its OTLP endpoint, metrics through Prometheus' OTLP receiver, a request's trace found in Tempo, and the generated dashboard accepted by a real Grafana (the tests run with `tools/test-infra.sh up obs`). The generated docker-compose file itself was not started end to end.
''' + more(("OpenTelemetry", "platform/opentelemetry"), ("Metrics", "platform/metrics"), ("Production rules", "observability/production-rules")))

# ====================================================================== sentry
page("observability/error-monitoring", "Error monitoring", "Find out about errors in production before your users tell you.", '''
Every exception nobody handled becomes a `500` response and is written to the log. In production nobody reads the log all day, so you add an **error monitor**: a service that collects every error, groups the same error together, shows the stack trace and how many users it hit, and notifies you. **Sentry** is the best known; GlitchTip and self-hosted Sentry speak the same protocol.

## Turn it on

```kotlin
Kest.run<AppModule> {
    import(SentryModule.forRoot {
        dsn = System.getenv("SENTRY_DSN")                    // https://<key>@<host>/<project>; blank in development sends nothing
        environment = "production"
        release = "1.4.2"
        tags = mapOf("team" to "payments")         // added to every event
        sampleRate = 1.0                           // the fraction of errors sent
    })
}
```

That is all for HTTP: every unhandled exception is sent with its stack trace (oldest call first, application frames marked), the request method, URL and headers, the environment and release.

## What is reported automatically, and from where

| Where the error happens | Reported? | Tags you get |
|---|---|---|
| An HTTP controller (unhandled, becomes a 500) | yes | the request: method, URL, headers (credentials removed) |
| A **GraphQL** resolver that throws something unexpected | yes | `source=graphql`, `path=/orders/total` |
| A **queue job** that failed its last attempt | yes | `source=queue`, `queue=emails`, `job=welcome`, `attempts=3` |
| A **scheduled task** (`@Cron`, `@Interval`) that threw | yes | `source=schedule`, `job=nightly-invoices` |
| An **event listener** (`@OnEvent` async) that threw | yes | `source=event`, `event=order.paid` |
| A **message-broker handler** (`@MessagePattern`, `@EventPattern`) | yes | `source=microservice`, `pattern=orders.create` |
| A **WebSocket** message handler | yes | `source=websocket`, `event=chat.send` |
| An **outbox message** that gave up (dead letter) | yes | `source=outbox`, `topic=order.created` |
| A **workflow** that failed | yes | `source=workflow`, `workflow=onboarding`, `run=...` |
| A **CQRS saga** command that failed | yes | `source=cqrs`, `saga=...` |
| `HttpException`s (404, 400, 403, validation) | **no**: they are the caller's mistake | change `ignore` to include them |
| Something you caught and handled with a filter or advice | no: you handled it | call `capture` if you still want to know |

In Sentry you filter by tag: *show me everything with `source:queue`*.

## Examples in each part of an application

**A queue job.** Nothing to write. When the last retry fails, it appears in Sentry with the queue and job name:

```kotlin
@Processor("emails")
class EmailProcessor(private val mail: Mailer) {
    @Process("welcome") fun welcome(data: WelcomeEmail) { mail.send(data.to, "welcome") }      // throws: Sentry gets it after the last attempt
}
```

**A scheduled task:**

```kotlin
@Injectable class Nightly(private val invoices: InvoiceService) {
    @Cron("0 0 2 * * *", name = "nightly-invoices") fun run() { invoices.sendAll() }     // an exception here: source=schedule, job=nightly-invoices
}
```

**Something you caught yourself** but still want to know about, with detail and the affected user:

```kotlin
@Injectable
class Checkout(private val sentry: SentryReporter, private val gateway: PaymentGateway) {
    fun pay(order: Order, user: User): Receipt = try {
        gateway.charge(order)
    } catch (e: GatewayTimeout) {
        sentry.capture(e,
            tags = mapOf("gateway" to "stripe", "plan" to user.plan),             // short labels you search by
            extra = mapOf("orderId" to order.id, "amountCents" to order.total),   // free-form detail shown on the event
            user = mapOf("id" to user.id, "email" to user.email))                 // Sentry counts how many users were hit
        Receipt.pending(order)                                                     // and you still answer the customer sensibly
    }
}
```

**A message-broker handler** needs nothing: an exception inside `@MessagePattern("orders.create")` is sent with `pattern=orders.create`, and the caller gets a generic 500 reply.

## Protecting your users' data

- **Credentials are removed.** `Authorization`, `Cookie`, `Set-Cookie`, `X-Api-Key` and `Proxy-Authorization` are never sent (`redactedHeaders` changes the list).
- **Clean anything else in `beforeSend`**, which can edit or drop an event: `beforeSend = { event -> event.remove("request"); event }`, or return `null` to drop it.
- **The client never sees the message** of an unexpected error, only "Internal server error".

## It cannot slow or break your application

Events go through a **bounded queue** to a background sender. If Sentry is slow or down, requests are answered at once, the failure is counted (`reporter.failed`) and the oldest queued events are dropped (`reporter.dropped`, `queueSize` default 100). On shutdown Kest waits up to two seconds to send what is waiting.

## Your own reporter

Send errors anywhere (Slack, email, a database). For HTTP errors implement `ErrorReporter`; for the other components register an `ErrorHooks` sink:

```kotlin
@Injectable
class SlackReporter(private val slack: SlackClient) : ErrorReporter {
    override fun report(error: Throwable, request: HttpRequest?) {
        slack.postAsync("#alerts", "${request?.method} ${request?.path}: ${error.message}")       // do not block: queue the work
    }
}

ErrorHooks.add { error, source, tags -> slack.postAsync("#alerts", "[$source] ${tags} ${error.message}") }   // queue, schedule, events, GraphQL ...
```

A reporter must not throw and should not block; if it throws, the exception is ignored and nothing else changes.

## Not covered

Breadcrumbs, performance traces and user feedback are not sent: use [OpenTelemetry](/docs/platform/opentelemetry) for traces. Tested against a fake Sentry server (the envelope format, redaction, queue limits), not against sentry.io itself.
''' + more(("Production rules", "observability/production-rules"), ("Exception filters", "concepts/exception-filters"), ("LGTM stack", "observability/lgtm-stack")))
