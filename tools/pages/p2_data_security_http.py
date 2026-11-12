from gen_pages_lib import *

page("data/mongodb", "MongoDB", "The same entities and repositories on MongoDB.", '''
MongoDB is a datastore plugin behind the same entity model as PostgreSQL and MySQL: the annotations, the repository interface, derived finders, relations, soft delete and pagination work the same way. Add `orm-mongo` and name a connection:

```kotlin
import(OrmModule.forRoot {
    mongo("events", System.getenv("MONGO_URI"), database = "events")
})

@Entity("audit_log", connection = "events")
data class AuditEntry(@Id @Generated val id: String? = null, val actor: String, val action: String, @CreateDate val at: Instant? = null)

class Audit(@InjectRepository(AuditEntry::class, "events") private val log: MongoRepository<AuditEntry>) {
    fun record(actor: String, action: String) = log.save(AuditEntry(actor = actor, action = action))
}
```

- `@Id` maps to `_id`; a generated `String` id is an ObjectId-style value generated on the client.
- `@Index` and `@Unique` create MongoDB indexes; a duplicate write throws `DuplicateKeyException`. `@Version` gives optimistic locking.
- **Migrations** create collections and indexes, see [Migrations](/docs/data/migrations).
- Transactions (`@Transactional`) need a **replica set**, which is MongoDB's own rule.
- `@Column(select/insert/update)` and transformers are SQL-only: MongoDB stores the converted value but ignores those three flags.
- Relations to entities in another database work with batched loading ([Several databases](/docs/data/databases)).
''' + more(("TypeORM (ORM basics)", "data/orm"), ("Several databases", "data/databases"), ("Migrations", "data/migrations")))

# ---- Security
page("security/authentication", "Authentication", "Know who is calling: JWT, API keys, Basic, and social login.", ext("http/security", "JWT") + '''

## Protect routes

```kotlin
@Controller("/orders") @Authenticated class OrdersController { ... }       // needs a signed-in caller
```

`@Authenticated` needs no global guard and works on a class or single methods ([Authorization](/docs/security/authorization)). The caller is found by the `Authenticator` providers: `JwtModule` provides one for Bearer tokens, and `AuthenticationModule.forRoot(ApiKeyStrategy(...), BasicStrategy { user, pass -> ... })` adds API keys and HTTP Basic.

## Sign in with another provider

Google, GitHub, Microsoft, Facebook, X, Apple and any OpenID Connect provider: see [Social login](/docs/security/social-login).
''' + more(("Authorization", "security/authorization"), ("Social login", "security/social-login"), ("Encryption and hashing", "security/hashing")))

page("security/authorization", "Authorization", "Decide what a signed-in caller may do: roles and your own checks.", ext("http/security", "`@Authenticated`: protect a controller or single methods") + "\n\n## Roles\n\n" + ext("http/pipeline", "Roles") + '''

## Your own rules

Anything more specific than a role is a guard:

```kotlin
@Injectable
class OwnerGuard(private val orders: OrderRepository) : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        val id = ctx.http.pathParams["id"] ?: return true
        return orders.findById(id)?.ownerId == ctx.principal?.name                // only the owner may touch it
    }
}
@Get("/{id}") @UseGuards(OwnerGuard::class) fun one(@Param id: String) = ...
```

There is no CASL-style policy engine; rules are ordinary Kotlin in guards.
''' + more(("Guards", "concepts/guards"), ("Authentication", "security/authentication")))

page("security/hashing", "Encryption and hashing", "Hash passwords, and encrypt data you must read back.", "## Hashing passwords\n\n" + ext("http/security", "Passwords") + '''

## Encrypting data you must read back

A hash cannot be reversed; to store something you must read again later (an access token, an address), encrypt it. `Encryptor` uses AES-256-GCM: authenticated, with a fresh random nonce per message, so changing any byte of the stored value makes decryption fail.

```kotlin
val enc = Encryptor.aesGcm(Base64.getDecoder().decode(System.getenv("DATA_KEY")))      // a 32-byte key from your secrets store
val stored: String = enc.encrypt("4111 1111 1111 1111")                         // base64 text, safe for a column
val plain = enc.decrypt(stored)
```

Keep the key outside the database and outside the repository. Rotating a key means decrypting with the old one and encrypting with the new; give `Encryptor.aesGcm(newKey, previousKeys = listOf(oldKey))` both and old values still decrypt.
''' + more(("Authentication", "security/authentication")))

page("security/security-headers", "Security headers", "Helmet-style response headers.", '''
```kotlin
app.http(adapter) {
    useSecurityHeaders {
        contentSecurityPolicy = "default-src 'self'"       // off (null) by default: set it for your pages
        hsts = true                                         // Strict-Transport-Security, on by default
        frameOptions = "SAMEORIGIN"                         // clickjacking protection, the default
        referrerPolicy = "no-referrer"                      // the default
    }
}
```

Always sent: `X-Content-Type-Options: nosniff`, `X-DNS-Prefetch-Control`, `X-Download-Options`, `X-Permitted-Cross-Domain-Policies`, `Cross-Origin-Opener-Policy` and `Cross-Origin-Resource-Policy` (both `same-origin`). Turn `hsts` off only when the application is not served over HTTPS.

For an API that returns only JSON, the defaults are enough; for server-rendered pages set a content security policy that lists where your scripts and styles come from.
''' + more(("CORS", "security/cors"), ("Middleware", "concepts/middleware")))

page("security/cors", "CORS", "Let a browser app on another origin call your API.", '''
```kotlin
app.http(adapter) {
    enableCors(CorsOptions(
        origins = listOf("https://app.example.com"),          // "*" allows any origin; list yours in production
        methods = listOf("GET", "POST", "PUT", "PATCH", "DELETE"),
        allowedHeaders = emptyList(),                          // empty: reflect what the browser asks for
        exposedHeaders = listOf("x-request-id"),
        credentials = true,                                    // allow cookies; never combine with origins = "*"
        maxAgeSeconds = 86_400,                                // how long a browser may cache the preflight answer
    ))
}
```

The middleware answers `OPTIONS` preflight requests itself, before routing, and adds the `Access-Control-*` headers to other responses. A request from an origin that is not listed gets no CORS headers, so the browser blocks it.
''' + more(("Security headers", "security/security-headers"), ("CSRF protection", "security/csrf")))

page("security/csrf", "CSRF protection", "Stop other sites from making a signed-in browser change things.", '''
CSRF matters when authentication is carried by a **cookie** (a session). Kest uses the double-submit-cookie pattern:

```kotlin
app.http(adapter) {
    useSession { secure = true }
    useCsrf { ignorePaths = listOf("/webhooks") }          // paths that carry their own signature are skipped
}
```

1. Safe requests (`GET`, `HEAD`, `OPTIONS`) receive a random token in the `XSRF-TOKEN` cookie, which your page's script can read.
2. Unsafe requests (`POST`, `PUT`, `PATCH`, `DELETE`) must send the same value in the `X-XSRF-Token` header. A missing or different value is a `403`.

```js
// the front end: axios and Angular do this by default; with fetch:
const token = document.cookie.match(/XSRF-TOKEN=([^;]+)/)?.[1];
fetch("/orders", { method: "POST", headers: { "x-xsrf-token": token, "content-type": "application/json" }, body });
```

Another site cannot read your cookie, so it cannot set the header. APIs that authenticate with an `Authorization: Bearer` header (not a cookie) are not open to CSRF and do not need this. Names are configurable: `cookieName`, `headerName`.
''' + more(("Session", "http/session"), ("Cookies", "http/cookies")))

page("security/rate-limiting", "Rate limiting", "Limit how often a caller may hit a route.", ext("http/security", "Rate limiting") + '''

```kotlin
@Controller("/auth") @Throttle(limit = 5, ttlSeconds = 60)         // 5 requests a minute for everything in this controller
class AuthController {
    @Post("/login") fun login(...) = ...
    @Get("/status") @SkipThrottle fun status() = "ok"              // exempt one route
}
```

Without `throttler-redis` each instance counts alone, so with three instances a caller can make three times the limit. Callers are told when to retry with a `429` and `Retry-After`.
''' + more(("Guards", "concepts/guards"), ("Resilience", "reliability/resilience")))

# ---- HTTP
page("http/versioning", "Versioning", "Run several versions of an API side by side.", '''
```kotlin
app.http(adapter) {
    enableVersioning(Versioning(VersioningType.URI))                                    // /v1/users, /v2/users
    // enableVersioning(Versioning(VersioningType.HEADER, header = "x-api-version", defaultVersion = "1"))
    // enableVersioning(Versioning(VersioningType.MEDIA_TYPE, key = "v"))               // Accept: application/json;v=2
}

@Controller("/users") @Version("1") class UsersV1 { @Get fun all() = ... }
@Controller("/users") @Version("2") class UsersV2 { @Get fun all() = ... }
@Controller("/health") class Health { ... }                                                // no @Version: every version
```

| Type | The client sends | Example |
|---|---|---|
| `URI` | the version in the path (prefix `v` by default) | `GET /v2/users` |
| `HEADER` | a header | `x-api-version: 2` |
| `MEDIA_TYPE` | a parameter of `Accept` | `Accept: application/json;v=2` |

`@Version` goes on a controller or a single handler, and takes several values (`@Version("1", "2")`). With `HEADER` and `MEDIA_TYPE`, `defaultVersion` is used when the client states none. A version nobody serves is a `404`.
''' + more(("Controllers", "http/controllers"), ("Global path prefix", "faq/global-path-prefix")))

page("http/cookies", "Cookies", "Read request cookies and set response cookies.", '''
```kotlin
@Controller("/prefs")
class PrefsController {
    @Get fun read(@Cookie("theme") theme: String?): String = theme ?: "light"                          // a request cookie, null if absent

    @Post fun save(@Query theme: String, ctx: HttpContext) {
        ctx.setCookie(ResponseCookie("theme", theme, maxAge = Duration.ofDays(365), httpOnly = false, secure = true, sameSite = "Lax"))
    }
}
```

`ResponseCookie(name, value, maxAge, path = "/", domain, secure, httpOnly = true, sameSite = "Lax")`. Cookies are `HttpOnly` and `SameSite=Lax` by default; set `secure = true` for anything served over HTTPS. With `@Response` use `res.cookie(...)`. Values are URL-encoded for you.

Cookies carrying authentication need [CSRF protection](/docs/security/csrf). For logins, prefer a [session](/docs/http/session) (the cookie holds only an id) or a Bearer token.
''' + more(("Session", "http/session"), ("CSRF protection", "security/csrf")))

page("http/session", "Session", "Keep per-visitor data between requests.", '''
```kotlin
app.http(adapter) { useSession { cookieName = "app.sid"; ttl = Duration.ofHours(8); secure = true; sameSite = "Lax" } }

@Controller("/cart")
class CartController {
    @Post("/add") fun add(@Query item: String, session: Session): List<String> {
        val items = (session["items"] as? List<*> ?: emptyList<Any>()) + item
        session["items"] = items                          // saved automatically when the response is sent
        return items.map { it.toString() }
    }
    @Post("/logout") fun logout(session: Session) { session.destroy() }
}
```

- A session is created (and a cookie set) only when something is stored, unless `saveUninitialized = true`. `session.isNew` tells a first visit.
- Values must be JSON-compatible (strings, numbers, booleans, lists, maps) so every store can hold them.
- **Stores:** memory by default (one instance, lost on restart). With several instances use Redis: `useSession { store = RedisSessionStore("redis-host") }` from the `session-redis` package, so any instance can serve any request.
''' + more(("Cookies", "http/cookies"), ("CSRF protection", "security/csrf")))

page("http/compression", "Compression", "Gzip responses.", '''
```kotlin
app.http(adapter) { useCompression(minBytes = 1024) }
```

Responses of at least `minBytes` are gzip-compressed for clients that send `Accept-Encoding: gzip`; smaller ones are sent as they are (compressing tiny bodies costs more than it saves). `Content-Encoding` and `Vary` are set for you. Only text-like types (`text/*`, JSON, JavaScript, XML) are compressed; images and archives are sent as they are.

In production you can instead compress at the load balancer or reverse proxy; do one or the other, not both.
''' + more(("Streaming responses", "http/streaming-responses"), ("HTTP adapters", "http/http-adapters")))

page("http/streaming-responses", "Streaming responses", "Send a body in pieces instead of building it in memory.", '''
Return a `StreamableFile` to send a download without loading it all:

```kotlin
@Get("/report.csv")
fun report(): StreamableFile = StreamableFile(File("/data/report.csv").inputStream(), contentType = "text/csv", filename = "report.csv")   // attachment

@Get("/logo") fun logo() = StreamableFile(bytes, contentType = "image/png", inline = true)          // shown in the browser
```

The body is copied in 16 KB chunks. For anything else implement `ResponseStream` (`writeTo(sink)`), or take `@Response res: RawResponse` and call `res.stream(...)`. A handler runs on its own virtual thread, so writing slowly (a long export) holds no platform thread.

For events pushed to a browser use [Server-Sent Events](/docs/http/server-sent-events). To receive large uploads see [File upload and streaming](/docs/http/files-streaming); uploads are held in memory.
''' + more(("File upload and streaming", "http/files-streaming"), ("Server-Sent Events", "http/server-sent-events")))

page("http/server-sent-events", "Server-Sent Events", "Push events to a browser over one HTTP response.", '''
```kotlin
@Get("/events")
fun events() = SseStream { out ->
    repeat(10) {
        out.send("tick $it", event = "tick")                       // data: tick 0 / event: tick
        Thread.sleep(1000)
    }
}
```

`SseEmitter` offers `send(data, event)`, `send(ServerSentEvent(data, event, id, retry))` and `comment(text)` (a keep-alive line). The response ends when the block returns. In the browser:

```js
const es = new EventSource("/events");
es.addEventListener("tick", (e) => console.log(e.data));
```

Each stream holds a virtual thread, which is cheap, so thousands of open streams are fine. Send a `comment("keep-alive")` every 15-30 seconds so proxies do not close an idle stream. SSE over HTTP/2 is not covered; use HTTP/1.1 for streams.
''' + more(("Streaming responses", "http/streaming-responses"), ("WebSocket gateways", "websockets/gateways")))

page("http/http-adapters", "HTTP adapters", "Netty or the JDK server, and how requests are dispatched.", '''
An engine implements the `HttpAdapter` interface. Kest ships two:

| Package | Use |
|---|---|
| `http-server-netty` | Netty 4.2: epoll, kqueue or NIO, pooled buffers, TLS, **HTTP/2**, body limit, idle timeout, graceful stop |
| `http-server-jdk` | the JDK's built-in server, one virtual thread per request, zero dependencies; for tests and small services |

Both run the same pipeline and pass the same test suite. The Netty options:

```kotlin
NettyHttpAdapter(
    port = 8080, host = "0.0.0.0",
    maxBodyBytes = 10 shl 20,           // bigger bodies are refused with 413
    idleTimeoutSeconds = 60,            // idle keep-alive connections are closed
    sslContext = null,                  // TLS
    http2 = false,                      // HTTP/2 as well as HTTP/1.1
    dispatch = Dispatch.VIRTUAL_THREADS,
)
```

''' + ext("http/engines", "Dispatch on Netty") + "\n\n" + ext("http/engines", "HTTP/2") + more(("Engines and performance", "http/http-adapters"), ("Benchmarks", "reference/benchmarks")))

page("http/webhooks", "Webhooks", "Send signed webhooks and verify incoming ones.", ext("platform/reliability", "Webhooks (`webhooks`)") + more(("Transactional outbox", "reliability/transactional-outbox"), ("Idempotency keys", "reliability/idempotency-keys")))
print("p2 done")
