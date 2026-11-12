package io.kest.idempotency

import io.kest.http.*
import java.security.MessageDigest
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/** What the first request with a key produced. */
class StoredResponse(val fingerprint: String, val status: Int, val headers: Map<String, String>, val body: ByteArray, val setCookies: List<String>)

/** Where responses are remembered. [InMemoryIdempotencyStore] for one instance; implement it on Redis or a table to share it between instances. */
interface IdempotencyStore {
    /** Claims [key] for a new request. False when it is already claimed (in flight or finished). */
    fun begin(key: String, fingerprint: String, ttl: Duration): Boolean
    /** The finished response for [key], or null (never seen, or still running). */
    fun get(key: String): StoredResponse?
    /** The fingerprint of whoever claimed [key]. */
    fun fingerprint(key: String): String?
    fun complete(key: String, response: StoredResponse, ttl: Duration)
    /** Releases a claim without a response (the request failed with a 5xx, so a retry should run again). */
    fun abandon(key: String)
}

class InMemoryIdempotencyStore : IdempotencyStore {
    private class Entry(val fingerprint: String, var response: StoredResponse?, var expires: Long)
    private val map = ConcurrentHashMap<String, Entry>()
    private fun live(key: String): Entry? = map[key]?.takeIf { it.expires > System.currentTimeMillis() }.also { if (it == null) map.remove(key) }
    override fun begin(key: String, fingerprint: String, ttl: Duration): Boolean {
        var won = false
        map.compute(key) { _, old -> if (old != null && old.expires > System.currentTimeMillis()) old else { won = true; Entry(fingerprint, null, System.currentTimeMillis() + ttl.toMillis()) } }
        return won
    }
    override fun get(key: String) = live(key)?.response
    override fun fingerprint(key: String) = live(key)?.fingerprint
    override fun complete(key: String, response: StoredResponse, ttl: Duration) { map[key]?.let { it.response = response; it.expires = System.currentTimeMillis() + ttl.toMillis() } }
    override fun abandon(key: String) { map.remove(key) }
}

class IdempotencyOptions {
    var header = "Idempotency-Key"
    /** How long a response is replayable. */
    var ttl: Duration = Duration.ofHours(24)
    /** Only these methods are made idempotent (GET, PUT and DELETE already are). */
    var methods: Set<HttpMethod> = setOf(HttpMethod.POST, HttpMethod.PATCH)
    /** Reject a mutating request that has no key with 400. */
    var required = false
    var store: IdempotencyStore = InMemoryIdempotencyStore()
    /** Keep keys apart per caller: by default the Authorization header, so one user cannot replay or block another's key. */
    var scope: (HttpRequest) -> String = { it.header("authorization") ?: "" }
}

/**
 * The Stripe-style `Idempotency-Key` header. The first request with a key runs and its response is stored; a repeat gets the stored response (with `Idempotent-Replayed: true`)
 * without running the handler again. A repeat while the first is still running gets 409; the same key with a different method, path or body gets 422. 5xx responses are not stored, so a retry runs again.
 * ```
 * Kest.run<AppModule>().startHttp(NettyHttpAdapter(8080)) { useMiddleware(IdempotencyMiddleware(IdempotencyOptions().apply { required = true })) }
 * ```
 */
class IdempotencyMiddleware(private val options: IdempotencyOptions = IdempotencyOptions()) : Middleware {
    override suspend fun handle(request: HttpRequest, next: suspend (HttpRequest) -> HttpResponse): HttpResponse {
        if (request.method !in options.methods) return next(request)
        val supplied = request.header(options.header)
        if (supplied.isNullOrBlank()) return if (options.required) problem(400, "Missing ${options.header} header") else next(request)
        if (supplied.length > 255) return problem(400, "${options.header} is too long")
        val key = "${sha(options.scope(request))}:$supplied"
        val fp = sha("${request.method} ${request.path}?${request.query.toSortedMap()}\n") + sha(String(request.body, Charsets.ISO_8859_1))
        val store = options.store
        if (!store.begin(key, fp, options.ttl)) {
            if (store.fingerprint(key) != fp) return problem(422, "${options.header} was already used with a different request")
            val done = store.get(key) ?: return problem(409, "A request with this ${options.header} is still being processed").withHeader("retry-after", "1")
            return HttpResponse(done.status, done.headers + ("idempotent-replayed" to "true"), done.body, done.setCookies)
        }
        val response = try { next(request) } catch (e: Throwable) { store.abandon(key); throw e }
        if (response.status >= 500 || response.stream != null) { store.abandon(key); return response }
        store.complete(key, StoredResponse(fp, response.status, response.headers, response.body, response.setCookies), options.ttl)
        return response
    }

    private fun problem(status: Int, message: String) = HttpResponse(status, mapOf("content-type" to "application/json"),
        """{"statusCode":$status,"message":"${message.replace("\"", "'")}","error":"${reasonPhrase(status)}"}""".toByteArray())

    private fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.ISO_8859_1)).joinToString("") { "%02x".format(it) }
}
