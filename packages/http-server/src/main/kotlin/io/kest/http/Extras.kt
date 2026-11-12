package io.kest.http

import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom
import java.time.Duration
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

// ================================================================ sessions

/** Per-visitor state kept on the server and found again through a cookie, like `express-session`. */
class Session internal constructor(val id: String, internal val data: MutableMap<String, Any?>, val isNew: Boolean) {
    internal var dirty = isNew
    internal var destroyed = false
    operator fun get(key: String): Any? = data[key]
    operator fun set(key: String, value: Any?) { data[key] = value; dirty = true }
    fun remove(key: String) { data.remove(key); dirty = true }
    fun keys(): Set<String> = data.keys.toSet()
    /** Forgets everything and expires the cookie. */
    fun destroy() { data.clear(); destroyed = true }
}

interface SessionStore {
    fun load(id: String): Map<String, Any?>?
    fun save(id: String, data: Map<String, Any?>, ttl: Duration)
    fun delete(id: String)
}

class InMemorySessionStore : SessionStore {
    private class Entry(val data: Map<String, Any?>, val expiresAt: Long)
    private val map = ConcurrentHashMap<String, Entry>()
    override fun load(id: String): Map<String, Any?>? = map[id]?.takeIf { it.expiresAt > System.currentTimeMillis() }?.data
    override fun save(id: String, data: Map<String, Any?>, ttl: Duration) {
        map[id] = Entry(HashMap(data), System.currentTimeMillis() + ttl.toMillis())
        if (map.size > 10_000) map.entries.removeIf { it.value.expiresAt <= System.currentTimeMillis() }
    }
    override fun delete(id: String) { map.remove(id) }
}

class SessionOptions {
    var cookieName: String = "kest.sid"
    var ttl: Duration = Duration.ofHours(1)
    var store: SessionStore = InMemorySessionStore()
    var secure: Boolean = false
    var sameSite: String = "Lax"
    /** Create a session (and set a cookie) for every visitor, not only once something is stored. */
    var saveUninitialized: Boolean = false
}

internal const val SESSION_ATTRIBUTE = "kest.session"

internal class SessionMiddleware(private val o: SessionOptions) : Middleware {
    private val random = SecureRandom()
    private fun newId(): String = ByteArray(32).also(random::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

    override suspend fun handle(request: HttpRequest, next: suspend (HttpRequest) -> HttpResponse): HttpResponse {
        val presented = request.cookie(o.cookieName)
        val existing = presented?.let { o.store.load(it) }
        val session = if (existing != null) Session(presented, HashMap(existing), false) else Session(newId(), HashMap(), true)
        request.attributes[SESSION_ATTRIBUTE] = session
        val res = next(request)
        val cookies = ArrayList(res.setCookies)
        when {
            session.destroyed -> { o.store.delete(session.id); if (presented != null) cookies += ResponseCookie.expire(o.cookieName).toHeader() }
            session.dirty && (!session.isNew || session.data.isNotEmpty() || o.saveUninitialized) -> {
                o.store.save(session.id, session.data, o.ttl)
                if (session.isNew) cookies += ResponseCookie(o.cookieName, session.id, o.ttl, secure = o.secure, sameSite = o.sameSite).toHeader()
            }
            existing != null -> o.store.save(session.id, session.data, o.ttl)    // sliding expiry
        }
        return HttpResponse(res.status, res.headers, res.body, cookies, res.stream)
    }
}

// ================================================================ CSRF

class CsrfOptions {
    var cookieName: String = "XSRF-TOKEN"
    var headerName: String = "x-xsrf-token"
    /** Paths (and below) that are not checked, e.g. webhooks that carry their own signature. */
    var ignorePaths: List<String> = emptyList()
}

/**
 * Double-submit-cookie protection: safe requests (GET/HEAD/OPTIONS) receive a random token in a cookie the page's script can read; unsafe ones
 * must send the same value in a header, which a forged cross-site request cannot do. Pair it with `SameSite` cookies.
 */
internal class CsrfMiddleware(private val o: CsrfOptions) : Middleware {
    private val random = SecureRandom()
    override suspend fun handle(request: HttpRequest, next: suspend (HttpRequest) -> HttpResponse): HttpResponse {
        val token = request.cookie(o.cookieName)
        val safe = request.method == HttpMethod.GET || request.method == HttpMethod.HEAD || request.method == HttpMethod.OPTIONS
        if (!safe && o.ignorePaths.none { request.path == it || request.path.startsWith("$it/") }) {
            val sent = request.header(o.headerName)
            if (token == null || sent == null || !java.security.MessageDigest.isEqual(token.toByteArray(), sent.toByteArray())) throw ForbiddenException("Invalid CSRF token")
        }
        val res = next(request)
        if (token != null) return res
        val fresh = ByteArray(24).also(random::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
        return HttpResponse(res.status, res.headers, res.body, res.setCookies + ResponseCookie(o.cookieName, fresh, httpOnly = false, sameSite = "Lax").toHeader(), res.stream)
    }
}

// ================================================================ static files

/** `app.useStaticAssets()` / `ServeStaticModule`: serves files under [root] at [prefix], with ETag/304, index files and no path traversal. */
internal class StaticFilesMiddleware(prefix: String, private val root: Path, private val index: String?, private val maxAgeSeconds: Long) : Middleware {
    private val prefix = "/" + prefix.trim('/')
    private val base = root.toAbsolutePath().normalize()

    override suspend fun handle(request: HttpRequest, next: suspend (HttpRequest) -> HttpResponse): HttpResponse {
        if ((request.method != HttpMethod.GET && request.method != HttpMethod.HEAD) || !(request.path == prefix || request.path.startsWith("$prefix/") || prefix == "/")) return next(request)
        val rel = request.path.removePrefix(prefix).trimStart('/').let { java.net.URLDecoder.decode(it, Charsets.UTF_8) }
        var file = base.resolve(rel).normalize()
        if (!file.startsWith(base)) return HttpResponse(404)                         // ../ escape
        if (Files.isDirectory(file)) file = index?.let { file.resolve(it) } ?: return next(request)
        if (!Files.isRegularFile(file)) return next(request)
        val modified = Files.getLastModifiedTime(file).toMillis(); val size = Files.size(file)
        val etag = "\"${java.lang.Long.toHexString(modified)}-${java.lang.Long.toHexString(size)}\""
        val headers = linkedMapOf("content-type" to mime(file.fileName.toString()), "etag" to etag, "cache-control" to if (maxAgeSeconds > 0) "public, max-age=$maxAgeSeconds" else "no-cache")
        if (request.header("if-none-match") == etag) return HttpResponse(304, headers)
        return if (request.method == HttpMethod.HEAD) HttpResponse(200, headers + ("content-length" to size.toString()))
        else HttpResponse(200, headers, Files.readAllBytes(file))
    }

    private fun mime(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "html", "htm" -> "text/html; charset=utf-8"; "css" -> "text/css; charset=utf-8"; "js", "mjs" -> "text/javascript; charset=utf-8"
        "json" -> "application/json"; "txt" -> "text/plain; charset=utf-8"; "svg" -> "image/svg+xml"; "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"; "gif" -> "image/gif"; "webp" -> "image/webp"; "ico" -> "image/x-icon"; "pdf" -> "application/pdf"
        "woff2" -> "font/woff2"; "woff" -> "font/woff"; "xml" -> "application/xml"; "wasm" -> "application/wasm"; "map" -> "application/json"
        else -> "application/octet-stream"
    }
}
