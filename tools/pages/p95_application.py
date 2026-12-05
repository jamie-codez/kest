import os
from gen_pages_lib import *
for slug in ["http/client", "platform/i18n", "platform/mailer"]:
    f = os.path.join(ROOT, slug + ".mdx")
    if os.path.exists(f) and MARK not in open(f).read(): os.remove(f)

page("application/serialization", "Serialization", "Control exactly what leaves your application as JSON.", '''
A controller usually returns an object, and Kest turns it into JSON. But the object your **database** holds is not always the one you want to **show**: it has a password hash, internal notes, fields only admins should see. **Serialization** is the step that decides what goes out. It is the Kest version of `class-transformer`, in `json-jackson`.

The idea: mark the **output class** with what to hide, rename or rewrite, and let one interceptor apply it to every response.

```kotlin
data class UserOut(
    val id: String,
    @Exclude val password: String,                                   // never in the JSON, in or out
    @Expose(name = "full_name") val name: String,                    // renamed in the JSON
    @Transform(MaskEmail::class) val email: String,                  // rewritten: "a***@example.com"
    @Expose(groups = [AdminGroup::class]) val internalNotes: String, // only shown for admin responses
)

class MaskEmail : ValueTransformer {
    override fun transform(value: Any?) = (value as String).let { it.take(1) + "***@" + it.substringAfter('@') }
}

@Controller("/users") @UseInterceptors(ClassSerializerInterceptor::class)
class Users {
    @Get("/me") fun me() = user                                                              // no group named: internalNotes is hidden
    @SerializeGroups(AdminGroup::class) @Get("/{id}") fun one(@PathParam id: String) = user      // internalNotes is shown
}
```

What a client gets from `GET /users/me`:

```json
{ "id": "u1", "full_name": "Ann Lee", "email": "a***@example.com" }
```

and from the admin route `GET /users/u1`, additionally `"internalNotes": "VIP"`.

| Annotation | Effect |
|---|---|
| `@Exclude` | the property never appears |
| `@Expose(name = "...")` | use another name in the JSON |
| `@Expose(groups = [G::class])` | the property appears only when the handler names group `G` |
| `@Transform(T::class)` | rewrite the value with a `ValueTransformer` |
| `@SerializeGroups(G::class, ...)` | on a handler: which groups apply to this response (several allowed) |

`ClassSerializerInterceptor` applies it to **what a handler returns**. Use it on a controller, or for the whole application with `useInterceptors(ClassSerializerInterceptor::class)`.

## Why not just exclude it in the controller?

You could copy fields into a response class by hand every time. Annotations put the rule **on the class**, once, so a new endpoint that returns `UserOut` cannot forget to hide the password. Still, the safest design is a separate **output class** (`UserOut`) for responses, different from the database entity (`User`): a field that is not in `UserOut` cannot leak.

## Good practice

- **Never return a database entity directly** when it has sensitive fields; map to an output class.
- Use **groups** for role-based views (public, owner, admin), and name the group in the handler, not by checking roles inside the transformer.
- A transformer should be small and pure (masking, formatting). Do not call the database in it.
- Request bodies are read by the codec and checked by [validation](/docs/http/validation); serialization applies to **responses**.

For server-rendered pages see [Views (MVC)](/docs/http/views); to send files and streams see [Files, streaming and SSE](/docs/http/files-streaming).
''' + more(("Controllers", "http/controllers"), ("Interceptors", "concepts/interceptors"), ("Validation", "http/validation")))

page("application/events", "Events", "Let one part of the application announce something, and others react.", '''
Imagine placing an order. After it is saved you must charge the card, send a confirmation email, reserve stock and write an audit line. If `OrderService` calls all four, it knows about everything and every new reaction means editing it. With **events**, `OrderService` only announces *"an order was created"*; each interested part listens by itself. Adding a reaction means adding a listener, not changing the order code.

```mermaid
flowchart LR
  O["OrderService<br/>emit(order.created)"] --> E((Event bus))
  E --> B[Billing: charge the card]
  E --> M[Mailer: send confirmation]
  E --> S[Stock: reserve items]
  E --> A[Audit: write a line]
```

`event-emitter` is `@nestjs/event-emitter`. Import the module once:

```kotlin
Kest.run<AppModule> { import(EventEmitterModule.forRoot()) }
```

## Listen and emit

```kotlin
data class OrderCreated(val orderId: String, val total: Long)

@Injectable
class Billing {
    @OnEvent("order.created") fun charge(e: OrderCreated) { ... }
}

@Injectable
class Audit {
    @OnEvent("order.*", priority = 10) fun log(e: Any) { ... }          // wildcards; a higher priority runs first
}

@Injectable
class Orders(private val events: EventEmitter, private val repo: OrderRepository) {
    fun place(o: Order) {
        repo.save(o)
        events.emit("order.created", OrderCreated(o.id, o.total))        // runs every matching listener, returns whether any listened
    }
}
```

An event has a **name** (`order.created`, dotted) and an optional **payload** (any object). A listener method takes the payload as its parameter. `"order.*"` matches `order.created`, `order.paid`... .

## How listeners run

| | |
|---|---|
| **Synchronous** (`emit`) | listeners run in the **emitting thread**, one after another, by priority. `emit` returns when all are done. If one throws, the exception is **logged** (and sent to [error monitoring](/docs/observability/error-monitoring)) and the **others still run**; the emitter does not see the failure |
| **Asynchronous** (`emitAsync`, or `@OnEvent(..., async = true)`) | listeners run on **virtual threads**; `emitAsync` returns a future of their results |

Use synchronous when a listener's work must finish before the emitter continues (it takes part in the same request); use asynchronous for slow, independent work (sending an email).

## Events are not a message queue

Events live **inside one process** and are **not saved**. If the process dies after `emit` but before a listener finished, the reaction is lost. For work that **must not be lost** (charging, shipping), use:

- the [transactional outbox](/docs/reliability/transactional-outbox), which stores the event with your data, or
- a [queue](/docs/messaging/queues) job.

Use events for in-process decoupling and for reactions that are fine to lose (cache invalidation, metrics, logging).

## Good practice

- Name events in the **past tense** (`order.created`): they say what happened.
- Make the payload a small immutable data class with ids, not a live entity.
- Keep listeners **independent**: one should not rely on another having run, except via `priority` when you must.
- Do not emit from inside a listener of the same event (it can loop).
''' + more(("Task scheduling", "application/task-scheduling"), ("Transactional outbox", "reliability/transactional-outbox"), ("CQRS", "messaging/cqrs")))

page("application/task-scheduling", "Task scheduling", "Run code at a time or on a rhythm: every night, every 30 seconds, once after start.", '''
A **scheduled task** is a method Kest calls for you at set times: archive old orders at 2 a.m., poll an API every 30 seconds, warm a cache five seconds after start-up. `schedule` is `@nestjs/schedule`.

```kotlin
@Injectable
class Jobs(private val orders: OrderService) {
    @Cron("0 0 2 * * *", timeZone = "Europe/London") fun nightly() { orders.archive() }         // every day at 02:00 London time
    @Interval(30_000) fun poll() { ... }                                                        // every 30 seconds
    @Timeout(5_000) fun once() { ... }                                                          // once, 5 seconds after start
    @Cron("*/10 * * * * *", name = "sync", allowOverlap = false) fun sync() { ... }             // every 10 seconds, named so you can control it
}
```

| Annotation | Runs |
|---|---|
| `@Cron("expression")` | at the times a cron expression describes |
| `@Interval(millis)` | repeatedly, with that gap between starts |
| `@Timeout(millis)` | **once**, that long after start-up |

## Reading a cron expression

A cron expression has 5 or 6 fields:

```
┌───────────── second (0-59)   optional: with 5 fields it is left out
│ ┌─────────── minute (0-59)
│ │ ┌───────── hour (0-23)
│ │ │ ┌─────── day of month (1-31)
│ │ │ │ ┌───── month (1-12 or JAN-DEC)
│ │ │ │ │ ┌─── day of week (0-7 or MON-SUN)
0 0 2 * * *
```

| Expression | Means |
|---|---|
| `0 0 2 * * *` | every day at 02:00:00 |
| `*/10 * * * * *` | every 10 seconds |
| `0 */5 * * * *` | every 5 minutes |
| `0 0 9 * * MON-FRI` | weekdays at 09:00 |
| `0 30 8 1 * *` | the 1st of each month at 08:30 |

`*` means "every", `*/n` "every n", `a-b` a range, `a,b` a list. `CronExpression.EVERY_5_MINUTES` and friends are ready-made strings. Set `timeZone` or the schedule follows the server's zone, which surprises people when servers move.

## Overlap

If a run is **still going** when the next is due, the new run is **skipped** by default (`allowOverlap = false`), so a slow job never piles up on itself. Set `allowOverlap = true` if concurrent runs are fine.

## Controlling jobs at run time

`SchedulerRegistry` lets you add, stop and delete jobs while the application runs (look a job up by its `name`).

<Callout type="warning" title="Every instance runs it">
Scheduled methods run on **every** instance of the application. With three instances, `nightly()` runs three times. To run once per cluster, either wrap the body in a [distributed lock](/docs/reliability/distributed-locks) (`locks.ifFree("nightly") { ... }` or `@Locked("nightly", skipIfLocked = true)`), or make it a [repeatable queue job](/docs/messaging/queues), whose occurrences are claimed in Redis so exactly one instance runs each.
</Callout>

## Failures

An exception in a task is **logged** and reported to [error monitoring](/docs/observability/error-monitoring) (`source=schedule`, `job=<name>`); the schedule continues, so one bad run does not stop the job. Put retry logic inside the method if a failed run must be repeated.

## Good practice

- Keep the method **short**: call a service, so the logic can be tested without a clock.
- Make tasks **idempotent**: a task that crashed halfway and runs again must not do harm.
- Choose names (`name = "nightly-archive"`) so logs and alerts say which job.
- For a durable multi-step process with waiting, use a [workflow](/docs/reliability/durable-workflows), not a cron.
''' + more(("Distributed locks", "reliability/distributed-locks"), ("Queues", "messaging/queues"), ("Durable workflows", "reliability/durable-workflows")))

page("http/client", "HTTP client", "Call other services over HTTP, with timeouts, retries and interceptors.", '''
Your application often needs to call **another** HTTP service: a payment API, a partner, another microservice. `http-client` gives you an injectable `HttpClientService` (the counterpart of `HttpModule` from `@nestjs/axios`), built on the JDK's `java.net.http`. Calls **block**, which is cheap because handlers run on virtual threads.

## Set it up

```kotlin
Kest.run<AppModule> {
    import(HttpClientModule.register {
        baseUrl = "https://api.payments.example"        // paths are added to this
        timeout = Duration.ofSeconds(5)                  // per request (default 10 s)
        connectTimeout = Duration.ofSeconds(2)           // default 5 s
        retries = 2                                      // extra attempts after a failure (see below)
        header("x-source", "billing")                    // sent with every request
        interceptor(myInterceptor)                       // see below
    })
}
```

## Make calls

```kotlin
@Injectable
class Payments(private val http: HttpClientService) {

    fun charge(order: Order): Receipt =
        http.post("/charges", mapOf("orderId" to order.id, "cents" to order.total))      // an object body is sent as JSON
            .ensureOk()                                                                    // throws HttpStatusException unless 2xx
            .json<Receipt>()                                                               // decode the JSON answer

    fun find(id: String): Charge? {
        val r = http.get("/charges/$id", query = mapOf("expand" to "customer"))
        return if (r.status == 404) null else r.ensureOk().json()
    }
}
```

| Method | |
|---|---|
| `get(path, query, headers)`, `delete(path, headers)` | no body |
| `post`, `put`, `patch(path, body, headers)` | a `String` or `ByteArray` is sent as is; **any other object is encoded as JSON** with the application's codec |
| `request(method, path, body, headers, query)` | any method |

A `ClientResponse` has `status`, `ok` (2xx), `text`, `bytes`, `headers`, `header(name)`, `json<T>()` and `ensureOk()`. A path starting with `http://` or `https://` is used **as is**, ignoring `baseUrl`.

## Failures and retries

- **Network errors** (cannot connect, connection dropped) throw `IOException` after the retries.
- A **non-2xx answer is not an exception** unless you call `ensureOk()`, which throws `HttpStatusException(status, body)`. Check `status` yourself when some codes are normal (404).
- `retries = n` repeats a call up to *n* extra times when it fails with a network error or a **5xx**, waiting `retryDelay` (200 ms) then doubling. **Retries apply to every method, including `POST`.** A retried `POST` may be executed twice by the other side: only enable retries when the API is idempotent or you send an [idempotency key](/docs/reliability/idempotency-keys) header.
- Redirects are followed.

For a dependency that may go down, add [resilience](/docs/reliability/resilience) around the calling method: a time limit, a circuit breaker and a fallback.

## Interceptors

An interceptor wraps every call: add a header, log, sign, measure.

```kotlin
val signer = ClientInterceptor { request, next ->
    val signature = hmac(secret, request.url + String(request.body ?: ByteArray(0)))
    next(ClientRequest(request.method, request.url, request.headers + ("x-signature" to signature), request.body))
}
HttpClientModule.register { baseUrl = "https://partner.example"; interceptor(signer) }
```

The tracing interceptor (`TracingClientInterceptor`) adds client spans and the `traceparent` header ([Distributed tracing](/docs/observability/distributed-tracing)).

## Several clients

`register` provides one `HttpClientService`. For several services with different settings, create instances yourself with their own options and provide them under [tokens](/docs/fundamentals/custom-providers).

## Testing

Point `baseUrl` at a small local server (the JDK's `HttpServer`, or a `TestServer` of another module) and assert what it received, or override `HttpClientService` with a fake.
''' + more(("Resilience", "reliability/resilience"), ("Distributed tracing", "observability/distributed-tracing"), ("Webhooks", "http/webhooks")))

page("platform/i18n", "Internationalization", "Answer in the reader's language: translations, plurals and language detection.", '''
**Internationalization (i18n)** means your application can speak more than one language. You keep the *texts* in files per language, ask for a text by a **key**, and Kest picks the right language. `i18n` is `nestjs-i18n`.

## 1. Put the texts in files

```
i18n/
  en.json            { "user": { "greeting": "Hello {name}", "items": "{count, plural, =0 {No items} one {# item} other {# items}}" } }
  fr.yaml            user: { greeting: "Bonjour {name}" }
  de.properties      user.greeting=Hallo {name}
  es/common.json     read as keys "common.title" (a directory per language, a file per namespace)
```

JSON, YAML and `.properties` all work, even mixed. Keys are **dotted** (`user.greeting`). `{name}` is a placeholder.

## 2. Ask for a text

```kotlin
Kest.run<AppModule> { import(I18nModule.forRoot { path = "i18n"; fallbackLanguage = "en"; messages("it", "user.greeting" to "Ciao {name}") }) }

@Injectable class Greeter(private val i18n: I18nService) {
    fun hello(lang: String) = i18n.t("user.greeting", lang, "name" to "Ann")        // "Hello Ann" / "Bonjour Ann" ...
}
```

- A key missing in the requested language falls back to the **fallback language**, then to **the key itself** (so a missing translation shows `user.greeting`, which is visible and easy to find, never a crash).
- `fr-CH` falls back to `fr`.
- A placeholder without a value stays visible (`{name}`), so you notice.
- `messages("it", "key" to "text")` adds texts in code (useful in tests).

## Plurals

"1 item" but "2 items": languages differ in how many forms they have. Use the ICU style:

```
{count, plural, =0 {No items} one {# item} other {# items}}
```

```kotlin
i18n.t("user.items", "en", "count" to 0)    // "No items"
i18n.t("user.items", "en", "count" to 1)    // "1 item"
i18n.t("user.items", "en", "count" to 5)    // "5 items"
```

`#` is replaced by the number, `=0` matches exactly zero. Kest knows the plural rules of English, French, Portuguese, Russian, Ukrainian, Polish, Arabic and the languages with no plural forms; so Russian's `one/few/many/other` works.

## 3. Per request: pick the reader's language

```kotlin
val options = I18nOptions().apply { path = "i18n" }
val service = I18nService(options)
startHttp(NettyHttpAdapter(8080)) { useMiddleware(I18nMiddleware(service, options)) }

@Get fun hello(request: HttpRequest) = i18n.t("user.greeting", I18nMiddleware.languageOf(request), "name" to "Ann")
```

The middleware decides the language from, in order: the `?lang=` query parameter, the `x-lang` header, then **`Accept-Language`** (what the browser sends). Set `options.resolver` to choose differently (a user setting from the database). The response carries `Content-Language`. To pick from a header yourself: `i18n.negotiate("fr-CH, fr;q=0.9, en;q=0.8")` returns the best language you have.

`i18n.reload()` reads the files again.

## Good practice

- **Keys, not sentences.** `checkout.pay_button`, not the English text as the key; translators change wording, keys stay.
- Never build sentences by joining fragments (`"You have " + n + " items"`): word order differs between languages. Use one message with placeholders and plurals.
- Keep texts **out of code**, in the files, so translators do not need a developer.
- Also localise **dates, numbers and currency** with `java.time` / `NumberFormat` and the reader's `Locale`.
- Validation messages can be translated the same way (look up the key in your error handler).
''' + more(("Validation", "http/validation"), ("Middleware", "concepts/middleware")))

page("platform/mailer", "Mail", "Send email over SMTP, with templates and attachments.", '''
Most applications send email: welcome messages, receipts, password resets. `mailer` sends through any **SMTP** server (your provider's, a company relay, a test server).

## Set it up

```kotlin
Kest.run<AppModule> {
    import(MailerModule.forRoot {
        host = "smtp.example.com"; port = 587; startTls = true        // port 587 with STARTTLS; use ssl = true with port 465
        user = "apikey"; password = System.getenv("SMTP_PASSWORD")      // never put secrets in code
        from = "Shop <no-reply@shop.example>"                           // default sender
    })
}
```

## Send a message

```kotlin
@Injectable
class Welcome(private val mailer: MailerService) {
    fun send(user: User) {
        mailer.send(Mail(
            to = listOf(user.email), subject = "Welcome",
            html = "<p>Hi ${user.name}</p>", text = "Hi ${user.name}",        // send both: clients that cannot show HTML use the text
            attachments = listOf(MailAttachment("guide.pdf", pdfBytes, "application/pdf")),
        ))
    }
}
```

`Mail` takes `to`, `cc`, `bcc`, `from`, `replyTo`, `headers`, `text`, `html` and attachments. `send` **blocks** until the SMTP server accepts the message and **throws** if it refuses (wrong password, rejected address), so an error is never silent.

## Templates

Write the message once as a template and fill it with data. Put it in `src/main/resources/templates/welcome.html`, and an optional plain-text version in `welcome.txt`:

```html
<p>Hello <b>{{name}}</b>!</p>
{{#perks}}<li>{{.}}</li>{{/perks}}
```

```kotlin
mailer.sendView(listOf(user.email), "Welcome, {{name}}", "welcome", mapOf("name" to user.name, "perks" to listOf("free shipping", "early access")))
```

- The **subject** is a template too.
- Values are **HTML-escaped** (a name like `<script>` is shown as text, not run); use `{{{raw}}}` only for markup you trust.
- A missing or broken template throws **before** anything is sent.
- Inline strings work with `sendTemplate(to, subject, htmlTemplate, values)`.

The default engine is [Mustache](/docs/http/views) over the classpath. To use FreeMarker or Thymeleaf, or another directory:

```kotlin
MailerModule.forRoot {
    views = FreeMarkerEngine("mail")                    // mail/welcome.ftl
    textViews = FreeMarkerEngine("mail", ".txt")
}
```

## Sending reliably

Sending blocks the caller, and the SMTP server can be slow or down. Do not make a user wait for it, and do not lose the message:

```kotlin
@Processor("emails")
class EmailWorker(private val mailer: MailerService) {
    @Process("welcome") fun send(job: WelcomeEmail) { mailer.sendView(listOf(job.to), "Welcome", "welcome", mapOf("name" to job.name)) }   // retried by the queue
}
// in the request:
queues.queue("emails").add("welcome", WelcomeEmail(user.email, user.name), JobOptions(attempts = 3, backoff = Duration.ofSeconds(5), exponentialBackoff = true))
```

A [queue](/docs/messaging/queues) retries failures with backoff. Write the job in the same database transaction with the [outbox](/docs/reliability/transactional-outbox) if "the order exists, so the mail must be sent" must be guaranteed.

## In development and tests

Use a catch-all test server (Mailpit, MailHog): it accepts every message and shows it in a web page, and sends nothing out. The framework's own tests do exactly this and read the messages back through its API.

<Callout type="note" title="Tested">
Against a real SMTP server (Mailpit): HTML with attachment, and a templated message with a loop and escaping, found through the server's API.
</Callout>

<Callout type="gap" title="Not built">
A built-in queue with retries (use a queue job as above), inline images, DKIM signing (your SMTP provider usually signs), and transport pooling.
</Callout>
''' + more(("Queues", "messaging/queues"), ("Views (MVC)", "http/views")))

page("platform/firebase", "Firebase", "Firebase Admin for Kest: sign-in with Firebase ID tokens, roles, Firestore, Storage, messaging, the Realtime Database and user management.", '''
Firebase handles sign-in for many apps: people sign in with Google, email or phone in your client, and your server has to check who they are. The `firebase` package does that check for Kest, and wraps the Firebase Admin SDK for the rest of the server work: data, files, push notifications and user accounts.

## Set it up

There are two ways to give the service account. Both are optional alternatives: pick one.

### From environment variables

The same shape as the Firebase Admin `ServiceAccount` in TypeScript, read from the environment:

```kotlin
// the TypeScript:
//   const accountConfig: admin.ServiceAccount = {
//     projectId: process.env.FIREBASE_PROJECT_ID,
//     privateKey: process.env.FIREBASE_PRIVATE_KEY.replace(/\\\\n/g, '\\n'),
//     clientEmail: process.env.FIREBASE_CLIENT_EMAIL,
//   };

Kest.run<AppModule> {
    import(FirebaseModule.forRoot {
        cert(FirebaseServiceAccount(
            projectId = System.getenv("FIREBASE_PROJECT_ID"),
            clientEmail = requireNotNull(System.getenv("FIREBASE_CLIENT_EMAIL")),
            // env files hold the key on one line, with the escape backslash-n where the newlines were: put them back
            privateKey = requireNotNull(System.getenv("FIREBASE_PRIVATE_KEY")).replace("\\\\n", "\\n"),
        ))
        storageBucket = "my-project.appspot.com"                        // the default bucket for Storage
        databaseUrl = "https://my-project-default-rtdb.firebaseio.com"  // only if you use the Realtime Database
    })
}
```

`cert` sets the credentials and, when `projectId` is not set separately, the project. No file is read, so the key can come from a secret store.

### From the JSON key file

Download the key from the Firebase console (Project settings, Service accounts) and point the module at the file. Keep the file out of version control:

```kotlin
Kest.run<AppModule> {
    import(FirebaseModule.forRoot {
        serviceAccountPath = System.getenv("FIREBASE_SERVICE_ACCOUNT_PATH")   // e.g. /run/secrets/firebase-admin.json
        storageBucket = "my-project.appspot.com"
    })
}
```

The file's `project_id` sets the project. `serviceAccountJson` takes the JSON text instead, when the file lives in a secret store rather than on disk.

### Order and defaults

Credentials are chosen in this order: `options`, then `cert` or `credentials`, then `serviceAccountPath`, then `serviceAccountJson`. With none of them, the module uses Google application default credentials, which is what you want on Google Cloud. `FirebaseCredentials.cert(...)` builds the credentials yourself, if you want to assign them to `credentials`. `forRootAsync` reads the settings from the container, like `JwtModule.forRootAsync`.

## Sign-in: check the Firebase ID token

Your client signs the person in with the Firebase SDK and sends the ID token with each request:

```
Authorization: Bearer <Firebase ID token>
```

`FirebaseAuthGuard` verifies that token and makes the caller the request's principal. It is also an authenticator, so `@Authenticated` and `@Private` work with it: put them on a controller or a route, and mark open routes `@Public` (import it from `io.kest.security`, in the `security` package).

```kotlin
app.http(adapter) { useGuards(FirebaseAuthGuard::class) }     // every route needs a valid token, except @Public

@Controller("orders") @Authenticated
class OrdersController {
    @Get("mine") fun mine(@FirebaseUser user: FirebasePrincipal) = "orders of ${user.id}"
    @Public @Get("health") fun health() = "ok"
}
```

`@FirebaseUser` gives the principal to a parameter. `@FirebaseUser("email") email: String?` gives one claim. The value is null when nobody is signed in.

## Roles

Roles are the `roles` custom claim on the account. Set them with `FirebaseUsersService` (below). Then guard routes with the Firebase decorators:

```kotlin
@Controller("admin") @FirebaseAdmin                  // every route: admin
class AdminController {
    @Get("users") fun users() = ...
    @FirebaseModerator @Get("reports") fun reports() = ...          // moderator or admin
    @FirebaseRoles("billing") @Get("invoices") fun invoices() = ...  // billing
}
```

`@FirebaseRoles` reads the roles from Firebase on each request, so a change applies at once, at the cost of one Admin call per request. Kest's `@Role("admin")` reads the roles from the ID token instead: it costs nothing extra, but a change applies only when the token is renewed (about an hour). Use `@FirebaseRoles` for anything that must stop at once.

## Users

`FirebaseUsersService` keeps the Auth account, its roles and the profile document in the `users` collection in step:

```kotlin
@Injectable
class Accounts(private val users: FirebaseUsersService) {
    suspend fun join(email: String, password: String) =
        users.createUser(CreateUserDto(email = email, password = password, roles = listOf("customer")))    // 409 if the email exists
    suspend fun promote(uid: String) = users.assignRole(uid, "moderator")
    suspend fun block(uid: String) = users.disableUser(uid)
    suspend fun stats() = users.getUserStats()                                                             // totals, new today, this week, this month
    suspend fun resetLink(email: String) = users.resetPassword(email)                                      // the app sends the link
}
```

It also lists users a page at a time (`listUsers`), searches (`searchUsers`), finds users by role (`getUsersByRole`), revokes sessions (`revokeSessions`), and runs bulk creates and updates, which report each failure instead of stopping.

## Firestore

```kotlin
@Injectable
class Orders(private val db: FirebaseFirestoreService) {
    suspend fun recent(customerId: String) = db.find("orders", FirestoreQuery(
        where = listOf(FirestoreWhere("customer", FirestoreOp.EQUAL, customerId)),
        orderBy = listOf(FirestoreOrder("createdAt", descending = true)),
        limit = 20,
    ))
    suspend fun add(order: Map<String, Any?>) = db.create("orders", order)         // adds createdAt and updatedAt
    suspend fun update(id: String, changes: Map<String, Any?>) = db.update("orders", id, changes)
    fun watch(customerId: String, onChange: (List<Map<String, Any?>>) -> Unit) =
        db.onSnapshot("orders", FirestoreQuery(where = listOf(FirestoreWhere("customer", FirestoreOp.EQUAL, customerId)))) { onChange(it) }
}
```

Documents come back as maps with their id under `"id"`. `watch` returns a function that stops listening. Transactions run through `runTransaction`, and batches through `batch()`.

## Storage

```kotlin
@Injectable
class Files(private val storage: FirebaseStorageService) {
    suspend fun saveAvatar(uid: String, png: ByteArray) =
        storage.upload("avatars/$uid.png", png, StorageUploadOptions(contentType = "image/png", public = true))   // publicUrl is set
    suspend fun invoiceLink(path: String) = storage.getSignedUrl(path, expiresInMinutes = 10)                    // private, expiring
    suspend fun download(path: String) = storage.download(path)
}
```

A public file is readable by anyone with its URL. A signed URL needs a service account key: application default credentials on Google Cloud cannot sign.

## Messaging

```kotlin
@Injectable
class Notify(private val messaging: FirebaseMessagingService) {
    suspend fun shipped(token: String, orderId: String) = messaging.sendToDevice(token, FcmMessage(
        notification = FcmNotification(title = "Order shipped", body = "It is on its way"),
        data = mapOf("orderId" to orderId),
        android = FcmAndroid(priority = FcmPriority.HIGH, channelId = "orders"),
        apns = FcmApns(sound = "default", badge = 1),
    ))
    suspend fun news(tokens: List<String>) = messaging.sendToDevices(tokens, FcmMessage(notification = FcmNotification(title = "New today")))
}
```

Each send names one target: `sendToDevice`, `sendToDevices` (a list of tokens, sent as one batch of up to 500 messages), `sendToTopic`, or `sendToCondition`. `sendToDevices` reports per device which messages succeeded, and `sendAll` sends a list of separate messages the same way.

## Realtime Database

```kotlin
@Injectable
class Presence(private val rtdb: FirebaseDatabaseService) {
    suspend fun online(uid: String) = rtdb.set("status/$uid", mapOf("online" to true, "at" to rtdb.serverTimestamp()))
    suspend fun say(room: String, text: String) = rtdb.push("messages/$room", mapOf("text" to text))   // returns the new key
    suspend fun visit(page: String) = rtdb.increment("counters/$page", 1)                             // atomic, via a transaction
    suspend fun latest(room: String) = rtdb.query("messages/$room", RtdbQuery(orderByChild = "at", limitToLast = 50))
}
```

Listeners (`onValue`, `onChildAdded`, `onChildChanged`, `onChildRemoved`) return a function that removes them.

The database opens on first use, so an app without a `databaseUrl` starts normally and fails only if it reads or writes the database.

## What this covers, and what it does not

This package wraps the Firebase products a server most often needs: Auth, Firestore, Storage, Cloud Messaging, the Realtime Database and user management. Other Firebase products (Remote Config, App Check, Cloud Functions and the rest) are not wrapped. Use the Admin SDK for them directly: `FirebaseApp` is a provider, so `app.getOptions()` and the SDK's own classes are one injection away.

Differences from the NestJS package:

- `FirebaseUsersService.searchUsers` and `getUsersByRole` look only at the first 1,000 accounts, as before. For larger sets, query Firestore.
- Statistics are read from Auth alone and cover every account, so they stay cheap.
- A duplicate email is a 409 on create. The NestJS version never detected one, because its lookup throws on a miss.
- `find` applies its query options. The NestJS `getMany` ignored them.
- `cert` takes the key as an object only. Use `serviceAccountPath` for a key file; the NestJS `cert` accepts either a path or an object.
- The Realtime Database has no server-side increment in the Admin SDK, so `increment` runs a transaction.
- A list of files does not carry a signed URL for each file, because signing each one costs a call. Call `getSignedUrl` for the ones you need.
''' + more(("Authentication", "security/authentication"), ("Guards", "concepts/guards"), ("Roles", "security/authorization"), ("Mail", "platform/mailer")))
