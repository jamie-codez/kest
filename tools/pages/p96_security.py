from gen_pages_lib import *

page("security/authentication", "Authentication", "Find out who is calling: passwords, tokens, API keys.", '''
**Authentication** answers *"who are you?"*. (Its partner, [authorization](/docs/security/authorization), answers *"what may you do?"*.) A client proves its identity, the server remembers **who it is** for the rest of the request, and your code can use it.

## The idea: sign in once, then carry a token

Sending the password with every request would be unsafe. Instead the client signs in **once** and receives a **token** it then sends with each request. Kest supports tokens called **JWT** (JSON Web Tokens): a small signed piece of text that says *"this is user 42, with roles USER, valid until 14:00"*. Only your server can create a valid one (it signs with a secret), so it can trust the token without looking anything up.

```mermaid
sequenceDiagram
  participant C as Client
  participant S as Your Kest app
  C->>S: POST /auth/login  { email, password }
  S->>S: check the password hash, then sign a JWT
  S-->>C: { "token": "eyJhbGciOi..." }
  C->>S: GET /orders   Authorization: Bearer eyJhbGciOi...
  S->>S: verify the signature and expiry, set the principal
  S-->>C: 200 [ the caller's orders ]
```

## Step 1: configure tokens

```kotlin
Kest.run<AppModule> {
    import(JwtModule.register {
        secret = System.getenv("JWT_SECRET")          // long and random (32+ bytes); never in the source code
        expiresIn = Duration.ofHours(1)               // tokens stop working after an hour
        issuer = "shop-api"                           // optional: checked when verifying
    })
}
```

`JwtService` signs and verifies **HS256, HS384, HS512** (one shared secret) and **RS256** (a private key signs, a public key verifies: set `privateKeyPem` and `publicKeyPem`, handy when other services only verify).

## Step 2: a login endpoint

```kotlin
@Injectable
class AuthService(private val jwt: JwtService, private val users: UserService, private val hasher: PasswordHasher) {
    fun login(email: String, password: String): String {
        val user = users.byEmail(email)?.takeIf { hasher.verify(password, it.passwordHash) }
            ?: throw UnauthorizedException("Bad credentials")                       // the SAME message for "no such user" and "wrong password"
        return jwt.sign(mapOf("sub" to user.id, "roles" to user.roles))             // what goes in the token: an id and the roles
    }
}

@Controller("/auth") class AuthController(private val auth: AuthService) {
    @Public @Post("/login") fun login(@Body body: LoginDto) = mapOf("token" to auth.login(body.email, body.password))
}
```

Store **hashes**, never passwords ([Encryption and hashing](/docs/security/hashing)). Give the same error for an unknown email and a wrong password, so attackers cannot discover which emails are registered, and [rate-limit](/docs/security/rate-limiting) the login route.

## Step 3: protect routes

```kotlin
@Controller("/orders") @Authenticated class OrdersController {
    @Get fun mine(user: JwtPrincipal): List<Order> = orders.forUser(user.id)         // the verified caller, as a parameter
    @Public @Get("/count") fun count() = orders.count()                              // one method left open
}
```

`@Authenticated` needs a signed-in caller and works on a class or on single methods, with **no global guard** ([Authorization](/docs/security/authorization)). A missing, expired or tampered token is a **401**. The caller is found by the `Authenticator` providers: `JwtModule` provides one for `Bearer` tokens; add others for API keys or Basic auth:

```kotlin
import(AuthenticationModule.forRoot(
    ApiKeyStrategy("x-api-key", mapOf("secret-key-1" to SimplePrincipal("billing-service", setOf("SERVICE")))),
    BasicStrategy { user, pass -> if (users.check(user, pass)) SimplePrincipal(user, setOf("USER")) else null },
))
```

Or protect everything at once: `app.http(adapter) { useGuards(JwtAuthGuard::class) }` (then mark open routes `@Public`).

## What goes in a token, and what does not

- **Put:** the user id (`sub`), roles, an expiry. Keep it small: it is sent with every request.
- **Do not put** secrets or personal data. A JWT is **signed, not encrypted**: anyone holding it can read its contents.
- **Expiry matters.** A stolen token works until it expires, so keep access tokens short (minutes to an hour). For "stay signed in for a month", issue a longer-lived **refresh token** (stored server-side so you can revoke it) that is exchanged for new short access tokens.
- You cannot cancel a JWT before it expires without a lookup. If you need instant logout or a "ban", keep a small revocation list or use sessions.

## Tokens or sessions?

| | JWT in a header | Server session + cookie |
|---|---|---|
| state | in the token (stateless) | stored on the server ([Session](/docs/http/session)) |
| works across services | yes | needs a shared store |
| instant logout | needs extra work | easy |
| browser app | store carefully (see [Next.js](/docs/recipes/nextjs#authentication-keep-tokens-out-of-javascript)) | cookie, with [CSRF protection](/docs/security/csrf) |
| mobile apps, other servers | natural | awkward |

## Sign in with another provider

Google, GitHub, Microsoft, Facebook, X, Apple and any OpenID Connect provider: see [Social login](/docs/security/social-login).

## Checklist

- HTTPS everywhere (tokens are bearer secrets: anyone who sees one can use it).
- A strong, secret signing key from your secrets store; rotate it on a schedule.
- Short expiry, rate-limited login, hashed passwords, identical failure messages.
- Test the refusals: no token, wrong token, expired token, wrong role.
''' + more(("Authorization", "security/authorization"), ("Social login", "security/social-login"), ("Encryption and hashing", "security/hashing")))

page('security/authorization', 'Authorization', 'Decide what a signed-in caller may do: roles and your own rules.', r'''Once you know **who** is calling ([authentication](/docs/security/authentication)), **authorization** decides **what they may do**. There are two levels, and a real application needs both:

1. **Coarse: roles.** "Only admins may delete users."
2. **Fine: ownership and rules.** "A customer may read *their own* orders, not others'."

## Public by default

Every route is **public** unless you protect it. A decorator makes a class or a method private, and `@Public` opens a method again. The table shows what each placement protects:

| You write | What is protected |
|---|---|
| nothing | every route in the controller, which stays public |
| `@Private` (or `@Authenticated`) on the class | every method, except those marked `@Public` |
| `@Private` on one method | that method only |
| `@UseGuards(JwtAuthGuard::class)` on the class | every method, except those marked `@Public` |
| `@Public` on the class, `@Private` on some methods | only the marked methods |

`@Private` is the same annotation as `@Authenticated`; use whichever reads better. A method marked `@Public` stays public even inside a private class.

```kotlin
@Private @Controller("reports")                         // the whole controller needs a caller
class ReportsController {
    @Public @Get("health") fun health() = "ok"          // except this one
    @Get("monthly") fun monthly() = ...
}

@UseGuards(JwtAuthGuard::class) @Controller("admin")     // the guard checks every method ...
class AdminController {
    @Public @Get("status") fun status() = "ok"          // ... except this one
    @Role("admin") @Delete("{id}") fun remove(@PathParam id: String) = ...
}
```

For the signed-in caller use the `JwtPrincipal` parameter (see [JWT](/docs/security/jwt)). The rule is evaluated per route when the request arrives, so the same controller can be public in some methods and private in others.

## Roles

A **role** is a label on a user (`ADMIN`, `SUPPORT`, `USER`). Put them in the token or the principal, and require them on endpoints:

```kotlin
@Controller("/orders") @Authenticated                 // every method needs a signed-in caller
class OrdersController {
    @Get fun mine() = ...
    @Public @Get("/health") fun health() = "ok"        // opts one method out
}

@Controller("/admin")
class AdminController {
    @Get("/stats") fun stats() = ...                   // open
    @Authenticated @Roles("admin") @Delete("/{id}") fun remove(@PathParam id: String) = ...   // only this one is protected
}
```

- `@Authenticated` on a class covers all its methods; on a method it covers that one. **No global guard is needed.**
- `@Roles("admin", "support")` means *any* of these roles; `@Role("ADMIN")` is one role. They work with any guard or authenticator that sets the roles of the caller (`JwtAuthGuard` reads them from the token's `roles` claim).
- A missing or bad credential is **401**. A signed-in caller who lacks the role gets **403**.
- It works the same on [GraphQL resolvers](/docs/graphql/resolvers) and WebSocket gateways.
- `AuthenticationModule.forRoot(ApiKeyStrategy(...), BasicStrategy { user, pass -> ... })` adds other ways to sign in. A global `useGuards(JwtAuthGuard::class)` that has already set the principal is respected.

```mermaid
flowchart TD
  R[Request] --> A{Signed in?}
  A -->|no| E1[401 Unauthorized]
  A -->|yes| B{Has the required role?}
  B -->|no| E2[403 Forbidden]
  B -->|yes| H[Handler]
```

## Your own rules: guards

Anything more specific than a role is a [guard](/docs/concepts/guards). The classic case is **ownership**:

```kotlin
@Injectable
class OwnerGuard(private val orders: OrderRepository) : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        val id = ctx.http.pathParams["id"] ?: return true
        val order = orders.findById(id) ?: return true                       // let the handler answer 404
        return order.ownerId == ctx.principal?.id                            // only the owner may touch it
    }
}

@Get("/{id}") @UseGuards(OwnerGuard::class) fun one(@PathParam id: String) = ...
```

Prefer to check ownership **in the query** when you can: `orders.findByIdAndOwner(id, user.id)` returns nothing for someone else's order, so the rule cannot be forgotten and no extra read is needed.

## Hide, or forbid?

For someone else's resource, returning **404** (not 403) avoids confirming that the resource exists. Choose per case: a private order: 404; an admin page: 403.

## Common mistakes

- **Checking only in the UI.** The server must enforce every rule: anyone can call your API directly.
- **Trusting a role the client sent** (a field in the body). Roles come from the verified token or database, never from the request.
- **Forgetting a new endpoint.** Safer defaults: put `@Authenticated` on the controller, and mark the few open ones `@Public`, so a new method is protected unless you decide otherwise.
- **Checking the role but not the owner.** An authenticated `USER` must still not read other users' data.

There is no CASL-style policy engine: rules are ordinary Kotlin in guards, which is easy to read and test.

## Testing

For each protected endpoint test four calls: no credentials (401), a user without the role (403), the right role (200), and a user acting on someone else's data (403 or 404).


## Read more

- [Guards](/docs/concepts/guards)
- [Authentication](/docs/security/authentication)''')

page("security/hashing", "Encryption and hashing", "Store passwords so a leaked database is not a disaster, and encrypt what you must read back.", '''
Two different tools protect stored secrets, and mixing them up is a classic mistake:

| | **Hashing** | **Encryption** |
|---|---|---|
| reversible? | **no**, one way | yes, with the key |
| use for | **passwords** (you only need to *check* them) | data you must **read again** (an access token, an address) |
| the stored value | a hash | ciphertext |

## Hashing passwords

Never store a password, and never store a fast hash of it (MD5, SHA-256). A database leak would let attackers try billions of guesses per second. A **password hash** is deliberately **slow and memory-hungry**, so each guess is expensive, and includes a random **salt** so identical passwords look different.

`PasswordHasher` offers three algorithms. The result is a **self-describing** string (it records the algorithm and settings), so **any hasher verifies any hash**: you can change the algorithm for new passwords and old ones keep working, then upgrade each one when the user logs in.

```kotlin
val hasher = PasswordHasher.argon2id()           // or bcrypt(cost = 12), or pbkdf2()
val stored = hasher.hash("secret")               // save this string in the user row

// at login
if (hasher.verify(password, user.hash)) {
    if (hasher.needsRehash(user.hash)) users.save(user.copy(hash = hasher.hash(password)))      // quietly move to the current settings
    return signIn(user)
}
```

| Algorithm | Factory | Notes |
|---|---|---|
| PBKDF2-HMAC-SHA256 | `pbkdf2(iterations = 210_000)` | JDK only, no extra library |
| bcrypt | `bcrypt(cost = 12)` | uses the first 72 bytes of the password; `$2y$` hashes from other tools verify |
| argon2id | `argon2id(memoryKb = 65_536, iterations = 3, parallelism = 1)` | the OWASP minimum by default; the PHC string format, so hashes from the reference implementation verify |

**Which to choose?** `argon2id` for new applications; `bcrypt` if you are migrating from a system that uses it; `pbkdf2` if you cannot add a library.

bcrypt and argon2id use Bouncy Castle, which is **not bundled**: add `org.bouncycastle:bcprov-jdk18on` to your build (a clear error tells you if it is missing). `needsRehash` is true for another algorithm, a lower cost, less memory, or fewer iterations than the hasher now uses.

Do **not** truncate or "clean" passwords, and do not log them. Rate-limit login attempts ([Rate limiting](/docs/security/rate-limiting)).

## Encrypting data you must read back

A hash cannot be reversed. To store something you must read again later (an access token for another service, a national id, an address), **encrypt** it. `Encryptor` uses **AES-256-GCM**: authenticated encryption with a fresh random nonce per message, so changing any byte of the stored value makes decryption fail (tampering is detected, not silently decrypted to garbage).

```kotlin
val enc = Encryptor.aesGcm(Base64.getDecoder().decode(System.getenv("DATA_KEY")))      // a 32-byte key from your secrets store
val stored: String = enc.encrypt("4111 1111 1111 1111")                                 // base64 text, safe for a column
val plain = enc.decrypt(stored)
```

**The key is the secret.** Keep it **outside the database and outside the repository** (an environment variable, a secrets manager, a KMS). If the key is stored next to the data, encryption protects nothing.

**Rotating the key:** give both keys, new first: `Encryptor.aesGcm(newKey, previousKeys = listOf(oldKey))`. New values use the new key and old values still decrypt; re-encrypt old rows at your leisure.

## Do you need to store it at all?

The best protection is not holding the data. Card numbers belong to your payment provider (store their token), and you rarely need to keep what you can ask for again.
''' + more(("Authentication", "security/authentication"), ("Rate limiting", "security/rate-limiting")))

page("security/security-headers", "Security headers", "Response headers that make browsers refuse risky behaviour.", '''
A browser trusts a page to do a lot: run scripts, embed other sites, guess file types. **Security headers** are instructions from your server that tell the browser to be **stricter**, which blocks whole families of attacks (clickjacking, script injection, content sniffing) even if your code has a bug. In NestJS this is `helmet`.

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

| Header | Protects against |
|---|---|
| `X-Content-Type-Options: nosniff` | the browser guessing a file's type (a text file run as a script) |
| `Strict-Transport-Security` (HSTS) | downgrading to plain HTTP: after the first visit the browser only uses HTTPS |
| `X-Frame-Options: SAMEORIGIN` | **clickjacking**: another site showing yours in an invisible frame |
| `Referrer-Policy: no-referrer` | leaking your URLs (with ids or tokens) to other sites |
| `Content-Security-Policy` | **script injection (XSS)**: the browser only runs scripts from places you list |
| `Cross-Origin-Opener-Policy`, `Cross-Origin-Resource-Policy` (`same-origin`) | other sites reading your windows and resources |

Always sent: `X-Content-Type-Options`, `X-DNS-Prefetch-Control`, `X-Download-Options`, `X-Permitted-Cross-Domain-Policies`, and the two cross-origin policies. HSTS is on by default; turn `hsts` off only when the application is **not** served over HTTPS (local development), because a browser that has seen HSTS will refuse plain HTTP for months.

## Which do I need?

- **An API that returns only JSON:** the defaults are enough.
- **Server-rendered pages** ([Views](/docs/http/views)): add a **content security policy** that lists where scripts, styles, images come from:

```kotlin
contentSecurityPolicy = "default-src 'self'; script-src 'self' https://cdn.example.com; img-src 'self' data:; frame-ancestors 'none'"
```

Start strict and loosen only what breaks (the browser console reports violations). Avoid `'unsafe-inline'` for scripts.

- **Front end elsewhere** (Next.js on another origin): the page's own server (Next.js) sets the page's headers; Kest's headers apply to its own responses.

## Test it

`curl -I https://your-host/` and look at the headers, or use an online scanner. In tests assert the headers on a response with `TestServer`.
''' + more(("CORS", "security/cors"), ("Middleware", "concepts/middleware"), ("Views (MVC)", "http/views")))

page("security/cors", "CORS", "Let a web page from one site call your API on another.", '''
Browsers enforce the **same-origin policy**: a script on `https://app.example.com` may not read responses from `https://api.example.com` (a different **origin**: scheme, host or port differs), unless the API says it is allowed. **CORS** (Cross-Origin Resource Sharing) is how the API says so, with `Access-Control-*` headers. It is a **browser** rule: tools like `curl`, servers and mobile apps ignore it, so CORS protects *users' browsers*, not your API.

```mermaid
sequenceDiagram
  participant B as Browser (app.example.com)
  participant A as API (api.example.com)
  B->>A: OPTIONS /orders  (preflight: may I POST with JSON?)
  A-->>B: 204 + Access-Control-Allow-Origin, -Methods, -Headers
  B->>A: POST /orders  (the real request)
  A-->>B: 201 + Access-Control-Allow-Origin
```

```kotlin
app.http(adapter) {
    enableCors(CorsOptions(
        origins = listOf("https://app.example.com"),          // "*" allows any origin; list yours in production
        methods = listOf("GET", "POST", "PUT", "PATCH", "DELETE"),
        allowedHeaders = emptyList(),                          // empty: reflect what the browser asks for
        exposedHeaders = listOf("x-request-id"),               // response headers the page's script may read
        credentials = true,                                    // allow cookies; never combine with origins = "*"
        maxAgeSeconds = 86_400,                                // how long a browser may cache the preflight answer
    ))
}
```

The middleware answers `OPTIONS` **preflight** requests itself, before routing, and adds the `Access-Control-*` headers to other responses. A request from an origin that is **not listed gets no CORS headers**, so the browser blocks the page from reading the answer.

## The common situations

| Situation | Setting |
|---|---|
| A public API anyone's page may call, no cookies | `origins = listOf("*")` |
| Your own front end on another domain | `origins = listOf("https://app.example.com")` |
| Cookies or `Authorization` sent from the browser | an **explicit origin list** and `credentials = true` (`*` with credentials is refused by browsers) |
| Front end and API on the **same** origin | no CORS at all ([Next.js: one address](/docs/recipes/nextjs)) |

## Things people get wrong

- **CORS is not security for your API.** It does not stop attackers' scripts or `curl`; authentication does. Never rely on it to protect data.
- **A CORS error in the browser console** is often a symptom: the request also failed (a 500, or a missing route), and the failed response has no CORS headers. Look at the network tab.
- A request with a custom header or JSON body triggers a **preflight**: make sure `OPTIONS` reaches Kest (a proxy must not swallow it).
- Cookies across **different sites** also need `SameSite=None; Secure`; same-origin avoids this.
''' + more(("Security headers", "security/security-headers"), ("CSRF protection", "security/csrf"), ("Next.js", "recipes/nextjs")))

page("security/csrf", "CSRF protection", "Stop other websites from making your signed-in users act.", '''
**CSRF** (cross-site request forgery) is an attack on applications that use **cookies** to recognise users. A browser sends your cookie with *every* request to your site, even a request triggered by a **different** site. So a page on `evil.example` can contain a hidden form that POSTs to `https://bank.example/transfer`, and the browser attaches the victim's session cookie: the bank sees a signed-in user and obeys.

```mermaid
sequenceDiagram
  participant V as Victim (signed in to the bank)
  participant E as evil.example
  participant B as bank.example
  V->>E: opens a page with a hidden form
  E->>B: (the victim's browser) POST /transfer  + the bank's cookie
  B-->>E: done: money moved
```

**You are exposed only if authentication is carried by a cookie.** If clients send `Authorization: Bearer <token>` from JavaScript that they add themselves, another site cannot make the browser add it, so there is no CSRF. (If you use bearer tokens, you can skip this page.)

## The defence: a token the attacker cannot read

Kest uses the **double-submit cookie** pattern:

```kotlin
app.http(adapter) {
    useSession { secure = true }
    useCsrf { ignorePaths = listOf("/webhooks") }          // paths that carry their own signature are skipped
}
```

1. **Safe** requests (`GET`, `HEAD`, `OPTIONS`) receive a random token in the **`XSRF-TOKEN`** cookie, which **your page's script can read**.
2. **Unsafe** requests (`POST`, `PUT`, `PATCH`, `DELETE`) must send **the same value** in the **`X-XSRF-Token`** header. A missing or different value is a **403**.

An attacker's page can make the browser *send* the cookie, but it cannot *read* it (another origin), so it cannot copy the value into the header.

```js
// the front end: axios and Angular do this by default; with fetch:
const token = document.cookie.match(/XSRF-TOKEN=([^;]+)/)?.[1];
fetch("/orders", { method: "POST", headers: { "x-xsrf-token": token, "content-type": "application/json" }, body });
```

Names are configurable: `cookieName`, `headerName`.

## Add more layers

- Mark the session cookie **`SameSite=Lax`** (the default) or `Strict`: modern browsers then do not send it on cross-site POSTs at all.
- Use `secure = true` so cookies travel only over HTTPS.
- Never change data with `GET` requests (they are exempt from the check, and can be triggered by an image tag).
- **Webhooks and server-to-server calls** have no browser cookie: add their paths to `ignorePaths` and verify them by signature ([Webhooks](/docs/http/webhooks)).

## Testing

Send a `POST` without the header and expect 403; read the cookie from a `GET` and send it back in the header and expect success.
''' + more(("Session", "http/session"), ("Cookies", "http/cookies"), ("CORS", "security/cors")))

page("security/rate-limiting", "Rate limiting", "Limit how often one caller may ask, to stop abuse and protect your server.", '''
**Rate limiting** says *"at most N requests per minute from this caller"*. It stops password guessing on the login route, scrapers, a buggy client in a retry loop, and one heavy user starving everyone else. In NestJS this is `@nestjs/throttler`.

```kotlin
Kest.run<AppModule> { import(ThrottlerModule.forRoot { limit = 100; ttl = Duration.ofSeconds(60) }) }     // 100 requests per minute per caller
app.http(adapter) { useGuards(ThrottlerGuard::class) }
```

A caller over the limit gets **429 Too Many Requests** with a `Retry-After` header telling them when to try again.

## Different limits for different routes

Login and password reset need a stricter limit than a catalogue:

```kotlin
@Controller("/auth") @Throttle(limit = 5, ttlSeconds = 60)         // 5 requests a minute for everything in this controller
class AuthController {
    @Post("/login") fun login(...) = ...
    @Post("/forgot") @Throttle(limit = 3, ttlSeconds = 3600) fun forgot(...) = ...     // 3 per hour for this one
    @Get("/status") @SkipThrottle fun status() = "ok"              // exempt one route
}
```

## Who is "one caller"?

By default the limit is counted **per signed-in user** (`user:<id>`), or **per IP address** when nobody is signed in. Change what identifies a caller with `tracker`, for example per API key or per tenant:

```kotlin
ThrottlerModule.forRoot {
    limit = 1000
    tracker = { ctx -> "key:" + (ctx.request.header("x-api-key") ?: ctx.http.ip) }
    ignoreUserAgents = listOf(Regex("kube-probe.*"))             // health probes are not limited
}
```

Behind a proxy or load balancer the IP seen by Kest is the proxy's, so make sure the real client address is available (forwarded header handling) or every user will share one limit.

## Several instances: share the counters

By default each instance counts alone, so with three instances a caller can make **three times** the limit. Use Redis so all instances share one count (atomic Lua scripts):

```kotlin
ThrottlerModule.forRoot { limit = 100; storage = RedisThrottlerStorage(JedisPool("redis.internal", 6379)) }     // package throttler-redis
```

## Layers

Rate limiting at the application is one layer. Also limit at the **edge** (a CDN, a reverse proxy, an API gateway) so floods never reach the JVM, and use [resilience](/docs/reliability/resilience) (`@Bulkhead`) to protect what your code calls.

## Testing

Call the route `limit + 1` times in a test and assert the last answer is 429 with `Retry-After`; use a tiny `limit` and `ttl`.
''' + more(("Guards", "concepts/guards"), ("Resilience", "reliability/resilience"), ("Authentication", "security/authentication")))
