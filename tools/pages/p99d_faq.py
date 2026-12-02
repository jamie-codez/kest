from gen_pages_lib import *

page("faq/http-adapter", "HTTP adapter", "Which web server engine to use, and how to switch.", '''
**The question:** *Kest can run on more than one web server. Which should I use, and what changes when I switch?*

An **engine** is the web server library underneath Kest. There are two, and your application code is the same on both: controllers, guards, pipes, filters and middleware do not know which engine runs them ([Platform agnosticism](/docs/fundamentals/platform-agnosticism)).

| | `NettyHttpAdapter` | `JdkHttpAdapter` |
|---|---|---|
| use for | **production** | tests, small tools, services with few dependencies |
| HTTP/2, TLS options | yes | no |
| WebSockets and Socket.IO, GraphQL subscriptions | **yes** | no |
| `@NonBlocking` fast path | yes | no |
| extra dependencies | Netty | none (the JDK's built-in server) |

Switching changes one line:

```kotlin
app.http(NettyHttpAdapter(8080)) { ... }            // production
app.http(JdkHttpAdapter(8080)) { ... }              // tests: JdkHttpAdapter(0) picks any free port
```

Routes, guards, pipes and filters are identical. Differences: HTTP/2, WebSocket, Socket.IO and the `@NonBlocking` fast path are Netty-only. If you use any of those, use Netty everywhere, including in tests, so tests match production.

Both engines pass the same test suite, so choose by features, not by fear of differences. See [HTTP adapters](/docs/http/http-adapters) for every setting (body limit, idle timeout, HTTP/2, TLS) and [Platform agnosticism](/docs/fundamentals/platform-agnosticism) for writing your own.
''' + more(("HTTP adapters", "http/http-adapters"), ("Platform agnosticism", "fundamentals/platform-agnosticism")))

page("faq/keep-alive-connections", "Keep-Alive connections", "How long idle connections stay open, and why it matters.", '''
**The question:** *Why do I sometimes get "connection reset" errors from my load balancer, and what is `idleTimeoutSeconds`?*

Opening a connection (TCP, and TLS on top) takes several round trips. **Keep-alive** keeps a connection open after a response so the next request reuses it, which makes things much faster. HTTP/1.1 connections are kept alive by default. But idle connections cannot stay open forever, so *somebody* closes them: the client, a load balancer, or your server.

The Netty engine closes a connection that has been **idle** (no reads or writes) for `idleTimeoutSeconds` (60 by default; `0` never closes idle connections):

```kotlin
NettyHttpAdapter(8080, idleTimeoutSeconds = 120)
```

## The rule: let the balancer close first

Set the server's idle timeout **longer than your load balancer's idle timeout** (for example, AWS ALB closes idle connections after 60 s by default). Then the balancer closes the connection and knows it is closed. If your server closes **first**, the balancer may still believe the connection is open, send the next request on it, and get a reset: an intermittent `502` or "connection reset" that is hard to reproduce.

```mermaid
sequenceDiagram
  participant LB as Load balancer (idle timeout 60 s)
  participant K as Kest (idle timeout 120 s)
  LB->>K: request (connection reused)
  K-->>LB: response
  Note over LB,K: idle for 60 s
  LB->>LB: closes the connection (it knows)
  Note over K: would have closed at 120 s: nothing is ever sent into a dead connection
```

| Symptom | Likely cause |
|---|---|
| sporadic 502s through a balancer, nothing in the app logs | server idle timeout shorter than the balancer's |
| many connections stay open and use memory | idle timeout too long or `0` with many clients |

Check your platform's idle timeout (ALB, nginx `keepalive_timeout`, Kubernetes ingress) and set Kest above it.
''' + more(("HTTP adapters", "http/http-adapters"), ("Going to production", "reference/production")))

page("faq/global-path-prefix", "Global path prefix", "Put every route under /api (or any prefix).", '''
**The question:** *How do I serve all my routes under `/api`, but keep `/health` at the root?*

```kotlin
app.http(adapter) { setGlobalPrefix("/api", exclude = listOf("/health", "/metrics")) }
```

`GET /users` becomes `GET /api/users`; the excluded paths (and everything below them) stay where they are. With [versioning](/docs/http/versioning) the prefix comes first: `/api/v1/users`.

| Declared | Served as |
|---|---|
| `@Controller("/users")` | `/api/users` |
| `@Controller("/health")` (excluded) | `/health` |
| a route under a [router module](/docs/recipes/router-module) at `/admin` | `/api/admin/...` |

## Why use a prefix

- **One address for API and front end** (`/api/...` is Kest, everything else is your website: see [Next.js](/docs/recipes/nextjs)).
- A reverse proxy can route `/api` to Kest by path alone.
- It keeps API URLs distinct from pages.

## Things to remember

- The documentation site (`/docs`) and other mounted endpoints (`/metrics`) follow the same rule: list them in `exclude` if they should stay at the root (or let them move under the prefix).
- Clients, health probes and monitoring must use the **new** URLs: update load balancer checks (`/health` excluded above keeps them working).
- Set it once, at start-up, in the `http { }` block.
''' + more(("Versioning", "http/versioning"), ("Router module", "recipes/router-module"), ("Next.js", "recipes/nextjs")))

page("faq/raw-body", "Raw body", "Read the exact bytes of a request.", '''
**The question:** *My handler receives parsed JSON. How do I get the original bytes (for example to verify a signature)?*

Parsing and re-encoding JSON can change it (spacing, key order, escaping). A **signature** is computed over the *exact bytes* that were sent, so you must check it against the **unparsed** body. Take the request object: `request.body` is the raw `ByteArray`.

```kotlin
@Post("/hooks/payments")
fun hook(@Request req: HttpRequest): String {
    verifier.verify({ req.header(it) }, req.body)            // the bytes as received, before any parsing
    val event = Json.parseObject(String(req.body))           // now parse them yourself
    ...
    return "ok"
}
```

Use a `@Request req: HttpRequest` parameter **instead of** `@Body`: if you also declare a `@Body`, the framework parses it as well (harmless, but wasteful and it will answer 400 for a non-JSON body).

For incoming webhooks use the ready-made `WebhookGuard`, which does exactly this ([Webhooks](/docs/http/webhooks)).

## Limits

The body is limited by `maxBodyBytes` (**10 MB** by default); a larger one is refused with `413` before your code runs. Raise it on the engine when you accept large uploads: `NettyHttpAdapter(8080, maxBodyBytes = 50 shl 20)`. For files, see [File upload and streaming](/docs/http/files-streaming).

## Text, form and binary bodies

The same `req.body` works for any content type: plain text, `application/x-www-form-urlencoded`, binary data. Check `req.header("content-type")` and decode as needed.
''' + more(("Webhooks", "http/webhooks"), ("File upload and streaming", "http/files-streaming")))

page("faq/hybrid-application", "Hybrid application", "HTTP and message transports in one process.", '''
**The question:** *Can one application answer HTTP requests and also consume messages from a broker?*

Yes. One container serves HTTP **and** one or more microservice transports at once, sharing the same providers (services, repositories, caches):

```kotlin
val app = Kest.run<AppModule>(args)
app.http(NettyHttpAdapter(8080))                                   // REST for browsers
app.microservice(NatsServer("nats://nats:4222", queue = "orders")) // messages from other services
```

```mermaid
flowchart LR
  B[Browser] -->|HTTP| H[Controllers]
  S[Other services] -->|NATS| M["@MessagePattern handlers"]
  H --> SV[OrderService]
  M --> SV
  SV --> DB[(Database)]
```

Both entry points call the **same** `OrderService`, with the same guards and validation applying to each. You can add `app.grpc(...)`, a WebSocket gateway and GraphQL on the same container too.

## When it is a good idea

- A service that has a public API **and** reacts to events from the rest of the system.
- You want one deployable unit and one set of business logic.

## When to split it

If the HTTP part and the message part need **different scaling** (many HTTP replicas, few consumers) or different release cycles, run them as two applications that share a library ([Libraries](/docs/cli/libraries)), using the same `AppModule` or a smaller module each. `kest new --template worker` creates a worker with no HTTP.

## Shutdown

Closing the container (SIGTERM) stops every server and transport, in reverse order, running [lifecycle hooks](/docs/core/lifecycle).
''' + more(("Microservices overview", "messaging/microservices"), ("Standalone applications", "fundamentals/standalone-applications")))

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
