from gen_pages_lib import *

page('http/versioning', 'Versioning', 'Change your API without breaking the clients that use the old one.', r'''Once clients depend on your API you cannot change it freely: renaming a field or changing a response breaks apps you do not control (a mobile app a user has not updated). **Versioning** lets old and new behaviour **live side by side**: version 1 keeps working while version 2 introduces the change.

```kotlin
app.http(adapter) {
    enableVersioning(Versioning(VersioningType.URI))                                    // /v1/users, /v2/users
    // enableVersioning(Versioning(VersioningType.HEADER, header = "x-api-version", defaultVersion = "1"))
    // enableVersioning(Versioning(VersioningType.MEDIA_TYPE, key = "v"))               // Accept: application/json;v=2
}

@Controller("/users") @Version("1") class UsersV1 { @Get fun all() = listOf(UserV1("Ann Lee")) }                      // { "name": "Ann Lee" }
@Controller("/users") @Version("2") class UsersV2 { @Get fun all() = listOf(UserV2("Ann", "Lee")) }                  // { "first": "Ann", "last": "Lee" }
@Controller("/health") class Health { @Get fun ok() = "ok" }                                                         // no @Version: answers every version
```

| Type | The client sends | Example |
|---|---|---|
| `URI` | the version in the path (prefix `v` by default) | `GET /v2/users` |
| `HEADER` | a header | `x-api-version: 2` |
| `MEDIA_TYPE` | a parameter of `Accept` | `Accept: application/json;v=2` |

`@Version` goes on a controller or a single handler, and takes several values (`@Version("1", "2")` for something unchanged between versions). With `HEADER` and `MEDIA_TYPE`, `defaultVersion` is used when the client states none. A version nobody serves is a `404`.

```mermaid
flowchart LR
  C1["GET /v1/users"] --> V1[UsersV1]
  C2["GET /v2/users"] --> V2[UsersV2]
  V1 & V2 --> S[(UserService: one shared implementation)]
```

## Version a controller with `version`

For the common case, put the version on the controller. It is added in front of every route of that controller, and it needs no configuration:

```kotlin
@Controller("users", version = "v1")
class UsersV1Controller(private val users: UsersService) {
    @Get fun list() = users.list()                  // GET /v1/users
}

@Controller("users", version = "v2")
class UsersV2Controller(private val users: UsersService) {
    @Get fun list() = users.page()                  // GET /v2/users, with a different shape
}
```

The version is used as written, so `version = "v1"` gives `/v1/users` and `version = "1"` gives `/1/users`. A request to `GET /users`, without a version, is a `404`. The `@Version` decorator and `enableVersioning` below choose the version from a header or the media type, and are the right tool when one controller answers several versions.

## Which type should I use?

| | URI | Header / media type |
|---|---|---|
| visible and easy to try in a browser or `curl` | **yes** | no |
| easy to cache and route (CDNs, gateways) | **yes** | harder |
| keeps URLs stable ("a resource has one URL") | no | **yes** |

**URI versioning is the right default** for public APIs: simple and obvious.

## Doing it without duplicating everything

Version the **edge** (controllers and their response classes), not the logic. Both controllers call the same service; only the shape of the answer differs. Often only a few endpoints change between versions: give just those new controllers a new `@Version`, and keep the rest `@Version("1", "2")`.

## Good practice

- **Add, do not change.** Adding an optional field or a new endpoint is not a breaking change and needs no new version. Renaming, removing or changing a meaning is.
- Announce deprecations: mark old operations `deprecated` in the [OpenAPI docs](/docs/openapi/operations) and send a `Sunset` header ([custom headers](/docs/http/controllers)) with the date.
- Keep at most two or three versions alive; remove old ones on a published schedule.
- Test each version: the same request path with different versions must give different, correct shapes.


## Read more

- [Controllers](/docs/http/controllers)
- [Global path prefix](/docs/faq/global-path-prefix)
- [OpenAPI](/docs/openapi/operations)''')

page("http/cookies", "Cookies", "Read and set the small pieces of data a browser sends back to you.", '''
A **cookie** is a small value your server asks the browser to remember and **send back on every later request** to your site. They keep a visitor's theme, a language choice, or a session id.

```kotlin
@Controller("/prefs")
class PrefsController {
    @Get fun read(@Cookie("theme") theme: String?): String = theme ?: "light"                          // a request cookie, null if absent

    @Post fun save(@Query theme: String, ctx: HttpContext) {
        ctx.setCookie(ResponseCookie("theme", theme, maxAge = Duration.ofDays(365), httpOnly = false, secure = true, sameSite = "Lax"))
    }
}
```

```mermaid
sequenceDiagram
  participant B as Browser
  participant S as Kest
  B->>S: POST /prefs?theme=dark
  S-->>B: 200  + Set-Cookie: theme=dark#59; Max-Age=31536000#59; Secure#59; SameSite=Lax
  B->>S: GET /prefs   Cookie: theme=dark
  S-->>B: "dark"
```

`ResponseCookie(name, value, maxAge, path = "/", domain, secure, httpOnly = true, sameSite = "Lax")`. With `@Response` use `res.cookie(ResponseCookie(...))`. Several cookies in one response each stay a separate `Set-Cookie` header.

## The flags that matter

| Flag | Meaning | Use it |
|---|---|---|
| `httpOnly` | JavaScript on the page **cannot read** it | **yes** for anything sensitive (a session id): a script injection cannot steal it. Default is on; turn it off only when your own script must read it |
| `secure` | only sent over **HTTPS** | **yes** in production |
| `sameSite` | when the browser sends it on **cross-site** requests: `Lax` (not on cross-site POSTs; default), `Strict` (never cross-site), `None` (always; needs `secure`) | `Lax`, unless you need cross-site (then `None` + `secure`) |
| `maxAge` | how long it lives; without it, until the browser closes | set it for "remember me" things |
| `path`, `domain` | where it applies | the defaults (`/`, this host) are usually right |

## Deleting a cookie

Set it again with `maxAge = Duration.ZERO` (the same name, path and domain).

## What not to put in a cookie

- Not secrets or personal data in plain text: the user can read and change a cookie. Put an **id** in it and the data on the server ([Session](/docs/http/session)), or a **signed** token.
- Not large data: browsers allow about 4 KB per cookie, and every request carries all of them.

Cookies that carry authentication need [CSRF protection](/docs/security/csrf). For logins, prefer a [session](/docs/http/session) (the cookie holds only an id) or a Bearer token. Tracking cookies may need the visitor's **consent** under privacy laws: check your obligations.
''' + more(("Session", "http/session"), ("CSRF protection", "security/csrf")))

page("http/session", "Session", "Remember a visitor between requests, on the server.", '''
HTTP forgets everything between requests. A **session** is the server's memory of one visitor: their cart, the fact they are signed in. The browser only holds a **session id** in a cookie; the data stays on the server, so the visitor cannot read or change it.

```mermaid
sequenceDiagram
  participant B as Browser
  participant S as Kest + session store
  B->>S: POST /cart/add?item=boots
  S->>S: new session "abc123": items = [boots]
  S-->>B: Set-Cookie: app.sid=abc123 (HttpOnly)
  B->>S: POST /cart/add?item=hat   Cookie: app.sid=abc123
  S->>S: load "abc123", items = [boots, hat]
```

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

Take a `Session` parameter in any handler. Read with `session["key"]`, write with `session["key"] = value`, end with `session.destroy()`.

- A session is created (and a cookie set) **only when something is stored**, unless `saveUninitialized = true`. `session.isNew` tells a first visit.
- Values must be **JSON-compatible** (strings, numbers, booleans, lists, maps), so every store can hold them. Store ids, not whole entities.
- `ttl` is how long an idle session lives.

## Stores: where the data lives

| Store | Behaviour |
|---|---|
| memory (the default) | one instance only; lost on restart. Fine for development |
| Redis | `useSession { store = RedisSessionStore("redis-host") }` from the `session-redis` package: **any instance can serve any request**, and sessions survive restarts |

With more than one instance behind a load balancer you **must** use a shared store (or "sticky" routing).

## Signing in with a session

After checking the password: `session["userId"] = user.id`. Later requests read it. On login, create a **fresh** session (destroy the old one) to prevent *session fixation*. Cookie-based sessions need [CSRF protection](/docs/security/csrf), and should be `secure` and `HttpOnly` (the defaults for the id cookie apart from `secure`, which you set).

## Session or token?

Sessions: easy logout, small cookie, data stays private, but needs a store. Tokens (JWT): no store, work across services, but harder to revoke. See [Authentication](/docs/security/authentication#tokens-or-sessions).
''' + more(("Cookies", "http/cookies"), ("CSRF protection", "security/csrf"), ("Authentication", "security/authentication")))

page("http/compression", "Compression", "Send smaller responses so pages load faster and bandwidth costs less.", '''
Text (JSON, HTML, CSS) shrinks to a **fraction** of its size with **gzip**, so it travels faster. The browser says it can decompress (`Accept-Encoding: gzip`), the server compresses, the browser decompresses; nothing changes in your code.

```kotlin
app.http(adapter) { useCompression(minBytes = 1024) }
```

Responses of at least `minBytes` are gzip-compressed for clients that send `Accept-Encoding: gzip`; smaller ones are sent as they are (compressing tiny bodies costs more than it saves). `Content-Encoding` and `Vary` are set for you. Only text-like content types are compressed: images, video and already-compressed files (`.zip`, `.png`) gain nothing and are left alone.

A 200 KB JSON list typically becomes 20 to 40 KB.

## Compress in one place only

In production you can instead compress at the **load balancer or reverse proxy** (nginx, a CDN, an ingress), which is usually faster and also handles static assets. **Do one or the other, not both**: double compression wastes CPU and can break responses.

- Kest in front of Next.js ([Next.js](/docs/recipes/nextjs)): compress once, in Kest or at the edge, not in both.
- Streaming responses and server-sent events must not be buffered for compression: skip them, or compress at the proxy with flushing enabled.

## Trade-offs

Compression costs CPU. It is almost always worth it for text responses over the network; it is rarely worth it between services in the same data centre. If CPU is your bottleneck, measure before enabling.
''' + more(("Streaming responses", "http/streaming-responses"), ("HTTP adapters", "http/http-adapters")))

page("http/streaming-responses", "Streaming responses", "Send a big file or a long export without loading it into memory.", '''
Reading a 2 GB file into memory to return it would exhaust the server. **Streaming** sends it **piece by piece**: read a chunk, send a chunk. Return a `StreamableFile`:

```kotlin
@Get("/report.csv")
fun report(): StreamableFile = StreamableFile(File("/data/report.csv").inputStream(), contentType = "text/csv", filename = "report.csv")   // attachment

@Get("/logo") fun logo() = StreamableFile(bytes, contentType = "image/png", inline = true)          // shown in the browser
```

| Parameter | Meaning |
|---|---|
| `contentType` | the file's type (`text/csv`, `application/pdf`, `image/png`) |
| `filename` | the browser offers it as a **download** with this name |
| `inline = true` | show it in the page (an image, a PDF) instead of downloading |

The body is copied in 16 KB chunks. A handler runs on its **own virtual thread**, so writing slowly (a long export, a slow client) does not block anyone else.

## A generated export

```kotlin
class OrdersCsv(private val orders: OrderRepository) : ResponseStream {
    override val contentType = "text/csv"
    override val headers = mapOf("content-disposition" to "attachment; filename=\"orders.csv\"")

    override fun writeTo(sink: StreamSink) {                          // runs on the request's virtual thread; may block between writes
        sink.write("id,total\n".toByteArray())
        var page = 1
        do {
            val batch = orders.findAll(PageRequest.of(page++, 1000))      // one page at a time: never holds all the rows
            batch.items.forEach { sink.write("${it.id},${it.total}\n".toByteArray()) }
        } while (batch.hasNext)
    }
}

@Get("/orders.csv") fun export() = OrdersCsv(orders)               // a ResponseStream is a valid return value
```

Implement `ResponseStream` (`contentType`, optional `headers`, `writeTo(sink)`) for any body produced over time; or take `@Response res: RawResponse` and call `res.stream(yourStream)`.

## Good practice

- Read the database in **batches** (cursor or [pagination](/docs/data/pagination)), not `findAll()`.
- Set a correct `contentType` and a `filename`; check the user may access the file **before** streaming.
- Behind a proxy, make sure response buffering is off for streams.
- Large **uploads** are the opposite direction and are held in memory: see [File upload and streaming](/docs/http/files-streaming).

For events pushed to a browser use [Server-Sent Events](/docs/http/server-sent-events).
''' + more(("File upload and streaming", "http/files-streaming"), ("Server-Sent Events", "http/server-sent-events"), ("File storage", "application/file-storage")))

page("http/server-sent-events", "Server-Sent Events", "Push live updates from the server to a browser over plain HTTP.", '''
Normally the browser asks and the server answers. With **Server-Sent Events (SSE)** the browser opens **one** request and the server keeps it open, sending a message **whenever it likes**: a progress bar, live prices, a notification feed. It is simpler than a WebSocket when data flows only **server to browser**, and it reconnects by itself if the connection drops.

```kotlin
@Get("/events")
fun events() = SseStream { out ->
    repeat(10) {
        out.send("tick $it", event = "tick")                       // data: tick 0 / event: tick
        Thread.sleep(1000)
    }
}
```

```js
const es = new EventSource("/events");
es.addEventListener("tick", (e) => console.log(e.data));      // "tick 0", "tick 1", ...
es.onerror = () => console.log("connection lost, the browser reconnects");
```

`SseEmitter` offers `send(data, event)`, `send(ServerSentEvent(data, event, id, retry))` and `comment(text)` (a keep-alive line). The response ends when the block returns.

## A realistic example: order tracking

```kotlin
@Get("/orders/{id}/track")
fun track(@Param id: String) = SseStream { out ->
    var last = ""
    while (true) {
        val status = orders.statusOf(id)
        if (status != last) { out.send(status, event = "status"); last = status }
        if (status == "DELIVERED") break
        else out.comment("keep-alive")
        Thread.sleep(2000)
    }
}
```

## Notes

- Each open stream **holds a virtual thread**, which is cheap, so thousands of open streams are fine.
- Send a `comment("keep-alive")` every **15 to 30 seconds** so proxies and load balancers do not close an idle stream.
- With several instances, produce events from a shared source (a [queue](/docs/messaging/queues), Redis pub/sub) rather than in-memory state of one instance.
- Authenticate the stream like any request (cookie or header); the browser's `EventSource` cannot set custom headers, so use cookies or a short-lived token in the URL.
- SSE over HTTP/2 is not covered; use HTTP/1.1 for streams.

## SSE or WebSocket?

| | SSE | [WebSocket](/docs/websockets/gateways) |
|---|---|---|
| direction | server to browser | both ways |
| works through ordinary proxies | yes | usually, with configuration |
| auto-reconnect | built in | you write it |
| use for | notifications, progress, feeds | chat, games, collaboration |
''' + more(("Streaming responses", "http/streaming-responses"), ("WebSocket gateways", "websockets/gateways")))
