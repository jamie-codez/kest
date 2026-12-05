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

    @Post fun save(@QueryParam theme: String, ctx: HttpContext) {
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
    @Post("/add") fun add(@QueryParam item: String, session: Session): List<String> {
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

page("http/server-sent-events", "Server-Sent Events", "Stream live events to a browser: the server, the EventSource client, and connecting and disconnecting.", r'''
Normally the browser asks and the server answers. With **Server-Sent Events (SSE)** the browser opens **one** request and the server keeps it open, sending a message **whenever it likes**: a progress bar, live prices, a notification feed. It is simpler than a WebSocket when data flows only **server to browser**, and it reconnects by itself if the connection drops.

This page builds a small notifications feed end to end: the server side in Kotlin, the browser side in JavaScript, and what happens when a client connects, disconnects, or loses its connection. Every snippet here is run by the test suite or in a browser.

## The wire format

An SSE response is `text/event-stream`: plain text, one block per event, each block ended by a blank line. This is what the browser receives for the feed below:

```
: keep-alive

id: 1
event: notification
data: hello

```

- `data:` carries the payload. A multi-line payload is sent as one `data:` line per line, and the browser joins them with newlines.
- `event:` names the event. Without it the browser fires `message`.
- `id:` lets the browser resend the last id it saw as the `Last-Event-ID` header when it reconnects.
- `retry:` sets the reconnect delay in milliseconds.
- A line starting with `:` is a comment. The browser ignores it; it only keeps the connection busy.

## Server side

Return an `SseStream` from a handler. Its block receives an `SseEmitter` and writes events until the block returns or the client goes away.

| Call | Sends |
|---|---|
| `out.send(data)` | a `data:` event |
| `out.send(data, event = "name")` | a named event |
| `out.send(ServerSentEvent(data, event, id, retry))` | an event with an `id` and/or a `retry` delay |
| `out.comment(text)` | a comment line, for keep-alives |

The smallest stream:

```kotlin
@Get("/ticks")
fun ticks() = SseStream { out ->
    repeat(10) {
        out.send("tick $it", event = "tick")       // data: tick 0 / event: tick
        Thread.sleep(1000)
    }
}
```

### A notifications feed

A real feed has more to think about: several open tabs per user, a way to publish from other code, keep-alives, a client that reconnects and must not miss anything, and cleanup when a client goes away. This is the whole thing, in one instance of the app:

```kotlin
data class Notification(val id: Long, val user: String, val text: String)
data class PublishRequest(val user: String = "", val text: String = "")

/** Delivers notifications to the open streams of each user, and keeps the recent ones so a reconnecting stream can catch up. */
@Injectable
class NotificationHub {
    /** How often an idle stream sends a keep-alive comment. It also bounds how long a disconnect goes unnoticed. */
    @Volatile var keepAlive: Duration = Duration.ofSeconds(15)

    private val nextId = AtomicLong()
    private val recent = ConcurrentLinkedDeque<Notification>()
    private val open = ConcurrentHashMap.newKeySet<Subscription>()

    class Subscription(val user: String) {
        val queue = LinkedBlockingQueue<Notification>()
    }

    fun subscribe(user: String): Subscription = Subscription(user).also { open += it }
    fun unsubscribe(subscription: Subscription) { open -= subscription }
    fun openStreams(): Int = open.size

    /** The recent notifications of [user] with an id after [lastId]: what a client that reconnects has missed. */
    fun missedBy(user: String, lastId: Long): List<Notification> = recent.filter { it.user == user && it.id > lastId }

    fun publish(user: String, text: String): Notification {
        val notification = Notification(nextId.incrementAndGet(), user, text)
        recent.addLast(notification)
        while (recent.size > 200) recent.pollFirst()
        open.filter { it.user == user }.forEach { it.queue.add(notification) }
        return notification
    }
}

@Controller("/notifications")
class NotificationController(private val hub: NotificationHub) {

    /** One stream per open tab. The browser sends `Last-Event-ID` by itself when it reconnects. */
    @Get("/stream")
    fun stream(@QueryParam user: String, @Header("last-event-id", defaultValue = "0") lastId: Long): ResponseStream = SseStream { out ->
        val subscription = hub.subscribe(user)
        try {
            var sent = lastId
            for (missed in hub.missedBy(user, lastId)) {
                out.send(ServerSentEvent(missed.text, "notification", missed.id.toString()))
                sent = missed.id
            }
            while (true) {
                val next = subscription.queue.poll(hub.keepAlive.toMillis(), TimeUnit.MILLISECONDS)
                when {
                    next == null -> out.comment("keep-alive")        // idle: this write also tells us whether the client is still there
                    next.id > sent -> { out.send(ServerSentEvent(next.text, "notification", next.id.toString())); sent = next.id }
                }
            }
        } finally {
            hub.unsubscribe(subscription)                            // the client went away: the next write threw, and this runs
        }
    }

    @Post("/publish") fun publish(@Body body: PublishRequest): Notification = hub.publish(body.user, body.text)

    @Get("/count") fun count(): Map<String, Int> = mapOf("openStreams" to hub.openStreams())
}

@Module(imports = [JacksonJsonModule::class], controllers = [NotificationController::class], providers = [NotificationHub::class])
class NotificationsModule
```

Imports are omitted: the code uses `io.kest.core` and `io.kest.http`, `io.kest.json.jackson.JacksonJsonModule`, and `java.time`, `java.util.concurrent` and `java.util.concurrent.atomic`.

What each part does:

- **One queue per open stream.** `subscribe` gives each stream its own queue, so a slow tab cannot hold up the others. `publish` only adds to the queues of that user's streams.
- **Catch-up.** Kest does not replay events for you. The stream reads `Last-Event-ID` and asks the hub what it missed. The hub here keeps the last 200 notifications; how much you keep is your decision.
- **No duplicates.** A notification published while the stream is being set up can be both in the queue and in the missed list. The `sent` counter skips anything already sent.
- **Keep-alives.** When nothing happens for `keepAlive`, the stream writes a comment. Proxies and load balancers see traffic, and a dead client is found.
- **Cleanup.** The `finally` block runs when the block ends, and the block ends when a write throws. Nothing else needs to be done when a client disconnects.

Publishing from other code is an ordinary call (`hub.publish(...)`), or an HTTP request:

```bash
curl -X POST http://localhost:8080/notifications/publish \
  -H "content-type: application/json" -d '{"user":"ann","text":"Your order shipped"}'
```

The stream itself:

```bash
curl -N "http://localhost:8080/notifications/stream?user=ann"
```

`-N` turns off curl's buffering, so each event prints as it arrives.

## Browser side

The browser's `EventSource` opens the stream, reconnects by itself, and passes `Last-Event-ID`. Wrap it in a function that returns the way to disconnect:

```js
// notifications.js
export function connectNotifications(user, onNotification, { base = "", onStatus = () => {} } = {}) {
  const source = new EventSource(`${base}/notifications/stream?user=${encodeURIComponent(user)}`);
  source.onopen = () => onStatus("connected");
  source.addEventListener("notification", (event) => onNotification(event.data, event.lastEventId));
  source.onerror = () => onStatus(source.readyState === EventSource.CLOSED ? "stopped" : "reconnecting");
  return () => { source.close(); onStatus("disconnected"); };
}
```

Use it from a page. One stream per page is enough: keep the disconnect function and call it when the user leaves:

```html
<button id="connect">Connect</button>
<button id="disconnect">Disconnect</button>
<ul id="feed"></ul>

<script type="module">
  import { connectNotifications } from "/notifications.js";

  let disconnect = null;
  document.getElementById("connect").onclick = () => {
    if (disconnect) return;                         // already connected: one stream is enough
    disconnect = connectNotifications("ann", (text) => {
      const item = document.createElement("li");
      item.textContent = text;
      document.getElementById("feed").append(item);
    }, { onStatus: (status) => console.log("notifications:", status) });
  };
  document.getElementById("disconnect").onclick = () => { disconnect?.(); disconnect = null; };
</script>
```

In a component framework, connect in the component's mount hook and return the disconnect function as its cleanup. In React that is the cleanup returned from `useEffect`, which React calls on unmount and before each re-run; in Vue it is `onUnmounted`. Use the user as the dependency, so changing user closes the old stream and opens a new one.

The user is passed in the URL here. Replace it with the signed-in user from your session; see the authentication note in the notes below.

## Connecting and disconnecting

**Connecting.** `new EventSource(url)` starts a `GET` with `accept: text/event-stream`. The stream is open when the browser fires `open`, which is when the server has sent its response headers. `readyState` tells you where the connection is:

| `readyState` | Constant | Meaning |
|---|---|---|
| 0 | `EventSource.CONNECTING` | connecting, or waiting to reconnect |
| 1 | `EventSource.OPEN` | connected: events arrive |
| 2 | `EventSource.CLOSED` | closed for good: by you, or because the server refused the stream |

**Disconnecting on purpose.** `source.close()` stops the events and stops reconnecting. The browser drops the connection, and the server finds out at its next write (see below). Closing the tab or navigating away does the same thing, so a page does not need to close the stream on `pagehide`.

**The server notices a disconnect when it writes.** A stream does not poll the socket; it learns the client has gone when a write fails. Writes happen at each event and at each keep-alive, so the keep-alive interval bounds how long a dead stream lives. The first write after the client leaves usually succeeds (it goes into the socket buffer), and the next one fails. In practice cleanup comes about two keep-alive intervals after the disconnect. With the default 15 seconds, a closed tab can hold its subscription for up to about 30 seconds. Lower `keepAlive` if that matters, as the test below does.

**A dropped connection reconnects by itself.** A network blip or a server restart is not a disconnect: the browser waits for the `retry` delay (about 3 seconds in most browsers, unless the server sent a `retry:` field), and reconnects with `Last-Event-ID` set to the last `id` it received. That is what makes the catch-up above work. The `onStatus` callback sees `reconnecting` during the wait and `connected` once it is back.

**A refused stream does not reconnect.** If the server answers with an error status (`401`, `404`, `500`) or with a content type other than `text/event-stream`, the browser moves to `CLOSED` and stops. Your `onerror` sees `stopped`. Fix the request; retrying will not help.

**Ending a stream from the server.** When the block returns, the response ends, and the browser treats that as a dropped connection and reconnects. To finish a stream for good, send a final event that the client understands and call `close()` when it arrives:

```kotlin
@Get("/orders/{id}/track")
fun track(@PathParam id: String) = SseStream { out ->
    var last = ""
    while (true) {
        val status = orders.statusOf(id)
        if (status != last) { out.send(status, event = "status"); last = status }
        if (status == "DELIVERED") { out.send("done", event = "done"); break }   // then the block returns
        out.comment("keep-alive")
        Thread.sleep(2000)
    }
}
```

```js
const source = new EventSource(`/orders/${id}/track`);
source.addEventListener("done", () => source.close());   // no reconnect after the final event
```

## Testing the stream

A stream is a long HTTP response, so a test reads it line by line and disconnects by closing the body. This is how the notifications feed is tested on both engines:

```kotlin
val response = client.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream()).get(10, TimeUnit.SECONDS)
val lines = response.body().bufferedReader()
assertEquals("id: 1", lines.readLine())
assertEquals("event: notification", lines.readLine())
assertEquals("data: hello", lines.readLine())
response.body().close()                                      // the client goes away
assertTrue(awaitTrue { hub.openStreams() == 0 })             // the stream's finally has run
```

The test sets `hub.keepAlive` to 200 milliseconds, so the disconnect is noticed in well under a second. Set a short keep-alive in tests of your own.

## Notes

- Each open stream holds a **virtual thread**, so an idle stream costs little. Thousands of open streams are fine. The test suite checks that the stream runs on a virtual thread.
- Send a keep-alive every **15 to 30 seconds** (the default is 15) so proxies and load balancers do not close an idle stream.
- **Kest does not keep events for you.** Replaying what a reconnecting client missed is your code, as in the feed above. Keep only as much history as you are willing to replay.
- **With several instances, the feed must be shared.** The hub above lives in one process: a notification published on instance A reaches only the streams open on A. Publish to a shared source instead, such as Redis pub/sub or a [queue](/docs/messaging/queues), and let each instance deliver to its own streams.
- **Authenticate the stream like any request.** `EventSource` cannot set headers, so the session has to travel as a cookie (the usual choice: the browser sends it with the stream automatically), or as a short-lived token in the URL. Do not put a long-lived credential in the URL: it ends up in logs.
- **Browsers limit connections per host.** HTTP/1.1 allows the browser about six connections to one host, and each `EventSource` uses one. Open one stream per page and share it between components.
- The response sets `cache-control: no-cache` and `x-accel-buffering: no`, so nginx does not buffer the stream. Other proxies may buffer too: check that events arrive as they are sent.
- SSE over HTTP/2 is not covered; use HTTP/1.1 for streams.

## SSE or WebSocket?

| | SSE | [WebSocket](/docs/websockets/gateways) |
|---|---|---|
| direction | server to browser | both ways |
| works through ordinary proxies | yes | usually, with configuration |
| auto-reconnect | built in, with `Last-Event-ID` | you write it |
| use for | notifications, progress, feeds | chat, games, collaboration |

<Callout type="note" title="What is tested">
The server side runs on the JDK and the Netty engine: the wire format, catch-up after `Last-Event-ID`, keep-alive comments, cleanup after a client disconnects, delivery to one user's streams only, and that each stream runs on a virtual thread. The browser side was run in Node 24's `EventSource` against the live server: connecting, receiving, a server restart with the browser reconnecting and catching up through `Last-Event-ID`, closing the stream, and a refused stream stopping without retrying.
</Callout>

Read more: [Streaming responses](/docs/http/streaming-responses), [WebSocket gateways](/docs/websockets/gateways).
''' + more(("Streaming responses", "http/streaming-responses"), ("WebSocket gateways", "websockets/gateways")))
