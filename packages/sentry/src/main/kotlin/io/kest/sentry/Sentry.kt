package io.kest.sentry

import io.kest.core.*
import io.kest.http.ErrorReporter
import io.kest.http.HttpRequest
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest as JReq
import java.net.http.HttpResponse as JRes
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class SentryOptions {
    /** `https://<key>@<host>/<project id>` from the project's settings. Blank: nothing is sent (handy in development). */
    var dsn: String = ""
    var environment: String = "production"
    var release: String? = null
    var serverName: String = runCatching { java.net.InetAddress.getLocalHost().hostName }.getOrDefault("unknown")
    /** Fraction of errors sent, 0.0 to 1.0. */
    var sampleRate: Double = 1.0
    /** Errors waiting to be sent; beyond this the oldest are dropped, so a flood of errors cannot use up memory or slow requests. */
    var queueSize: Int = 100
    var tags: Map<String, String> = emptyMap()
    /** Request headers that are never sent. */
    var redactedHeaders: Set<String> = setOf("authorization", "cookie", "set-cookie", "x-api-key", "proxy-authorization")
    /** Last look at an event before it is sent: change it, or return null to drop it (remove personal data here). */
    var beforeSend: (MutableMap<String, Any?>) -> MutableMap<String, Any?>? = { it }
    /** Errors of these types are not reported (the client's mistakes: not-found, validation). Subclasses count. */
    var ignore: List<Class<out Throwable>> = listOf(io.kest.http.HttpException::class.java)
    internal var transport: ((url: String, auth: String, body: String) -> Unit)? = null
}

/**
 * Sends unhandled exceptions to Sentry (any server that speaks the Sentry envelope API), with the request method, URL and headers (credentials removed) and the stack trace.
 * Sending happens on a background thread from a bounded queue: a slow or unreachable Sentry never delays a response, and a failure to send is logged at debug level only.
 * ```
 * import(SentryModule.forRoot { dsn = env("SENTRY_DSN"); environment = "production"; release = "1.4.2" })
 * ```
 * Every unhandled exception that becomes a 500 is reported. Report one yourself with `sentry.capture(e, mapOf("order" to id))`. Exceptions you handle with filters or advice, and [io.kest.http.HttpException]s
 * (the client's mistakes), are not reported unless you change [SentryOptions.ignore].
 */
@Provided
class SentryReporter(private val options: SentryOptions) : ErrorReporter, OnShutdown {
    private val log = Logger("Sentry")
    private val queue = ArrayBlockingQueue<Pair<Throwable, Map<String, Any?>>>(options.queueSize.coerceAtLeast(1))
    private val running = AtomicBoolean(false)
    val sent = AtomicLong(); val dropped = AtomicLong(); val failed = AtomicLong()
    // errors the other components (queue, schedule, events, microservices, GraphQL, WebSocket, outbox, workflow) catch and log arrive here too
    private val hook: (Throwable, String, Map<String, String>) -> Unit = { e, source, tags -> capture(e, tags + ("source" to source)) }
    init { io.kest.core.ErrorHooks.add(hook) }
    private val endpoint: String?; private val auth: String?
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()

    init {
        val dsn = options.dsn.trim()
        if (dsn.isEmpty()) { endpoint = null; auth = null } else {
            val uri = try { URI(dsn) } catch (e: Exception) { throw KestException("Sentry DSN is not a valid URL") }
            val key = uri.userInfo?.substringBefore(':') ?: throw KestException("The Sentry DSN has no public key (expected https://<key>@<host>/<project>)")
            val project = uri.path.trim('/').substringAfterLast('/').ifEmpty { throw KestException("The Sentry DSN has no project id") }
            val prefix = uri.path.trim('/').substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "/$it" }
            endpoint = "${uri.scheme}://${uri.host}${if (uri.port > 0) ":${uri.port}" else ""}$prefix/api/$project/envelope/"
            auth = "Sentry sentry_version=7, sentry_client=kest/1.0, sentry_key=$key"
        }
    }

    override fun report(error: Throwable, request: HttpRequest?) = enqueue(error, request?.let { requestInfo(it) } ?: emptyMap())

    /**
     * Report an error you caught yourself. [tags] are short searchable labels (`plan=pro`); [extra] is free-form detail shown on the event (an order id, a payload size);
     * [user] identifies who was affected (`id`, `email`, `username`): Sentry then counts affected users.
     */
    @JvmOverloads fun capture(error: Throwable, tags: Map<String, String> = emptyMap(), extra: Map<String, Any?> = emptyMap(), user: Map<String, String>? = null) =
        enqueue(error, mapOf("tags" to tags, "extra" to extra, "user" to user))

    private fun enqueue(error: Throwable, extra: Map<String, Any?>) {
        if (endpoint == null && options.transport == null) return
        if (options.ignore.any { it.isInstance(error) }) return
        if (options.sampleRate < 1.0 && Math.random() >= options.sampleRate) return
        if (!queue.offer(error to extra)) { queue.poll(); queue.offer(error to extra); dropped.incrementAndGet() }
        start()
    }

    private fun start() {
        if (!running.compareAndSet(false, true)) return
        Thread.ofVirtual().name("sentry-sender").start {
            while (true) {
                val item = queue.poll(10, TimeUnit.SECONDS)
                if (item == null) {
                    running.set(false)                                              // idle: let this thread end; a new error starts another
                    if (queue.isEmpty() || !running.compareAndSet(false, true)) return@start else continue
                }
                val (e, extra) = item
                try { send(event(e, extra)); sent.incrementAndGet() } catch (t: Throwable) { failed.incrementAndGet(); log.debug("Could not send an event: $t") }
            }
        }
    }

    private fun requestInfo(r: HttpRequest): Map<String, Any?> = mapOf("request" to mapOf(
        "method" to r.method.name, "url" to r.path + if (r.query.isEmpty()) "" else "?" + r.query.entries.joinToString("&") { (k, v) -> v.joinToString("&") { "$k=$it" } },
        "headers" to r.headers.filterKeys { it.lowercase() !in options.redactedHeaders }.mapValues { it.value.joinToString(", ") }))

    internal fun event(e: Throwable, extra: Map<String, Any?>): MutableMap<String, Any?> {
        val chain = generateSequence(e) { it.cause?.takeIf { c -> c !== it } }.take(5).toList().asReversed()
        val ev = linkedMapOf<String, Any?>(
            "event_id" to UUID.randomUUID().toString().replace("-", ""), "timestamp" to Instant.now().toString(), "platform" to "java", "level" to "error",
            "environment" to options.environment, "server_name" to options.serverName, "logger" to "kest",
            "exception" to mapOf("values" to chain.map { t -> mapOf("type" to t.javaClass.name, "value" to (t.message ?: ""),
                // Sentry wants the oldest call first
                "stacktrace" to mapOf("frames" to t.stackTrace.reversed().map { f -> mapOf("filename" to (f.fileName ?: ""), "function" to f.methodName, "module" to f.className, "lineno" to f.lineNumber, "in_app" to (!f.className.startsWith("java.") && !f.className.startsWith("jdk.") && !f.className.startsWith("io.netty."))) })) }))
        options.release?.let { ev["release"] = it }
        val tags = options.tags + ((extra["tags"] as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value.toString() } ?: emptyMap())
        if (tags.isNotEmpty()) ev["tags"] = tags
        extra["request"]?.let { ev["request"] = it }
        (extra["extra"] as? Map<*, *>)?.takeIf { it.isNotEmpty() }?.let { ev["extra"] = it }
        (extra["user"] as? Map<*, *>)?.takeIf { it.isNotEmpty() }?.let { ev["user"] = it }
        return ev
    }

    private fun send(ev: MutableMap<String, Any?>) {
        val final = options.beforeSend(ev) ?: return
        val body = Json.stringify(mapOf("event_id" to final["event_id"], "sent_at" to Instant.now().toString())) + "\n" + Json.stringify(mapOf("type" to "event")) + "\n" + Json.stringify(final) + "\n"
        options.transport?.let { it(endpoint ?: "", auth ?: "", body); return }
        val res = http.send(JReq.newBuilder(URI(endpoint!!)).timeout(Duration.ofSeconds(5)).header("content-type", "application/x-sentry-envelope").header("x-sentry-auth", auth!!).POST(JReq.BodyPublishers.ofString(body)).build(), JRes.BodyHandlers.discarding())
        if (res.statusCode() !in 200..299) throw IllegalStateException("Sentry answered ${res.statusCode()}")
    }

    /** Waits briefly for queued events when the application stops. */
    override fun onShutdown() { io.kest.core.ErrorHooks.remove(hook); val end = System.nanoTime() + 2_000_000_000L; while (queue.isNotEmpty() && System.nanoTime() < end) Thread.sleep(20) }
}

@Module(global = true)
class SentryModule {
    companion object {
        @JvmStatic fun register(configure: SentryOptions.() -> Unit): DynamicModule = forRoot(configure)
        @JvmStatic fun registerAsync(configure: SentryOptions.(io.kest.core.Resolver) -> Unit): DynamicModule = forRootAsync(configure)
        @JvmStatic fun forRoot(configure: SentryOptions.() -> Unit): DynamicModule {
            val reporter = SentryReporter(SentryOptions().apply(configure))
            return DynamicModule(SentryModule::class, listOf(ProviderDef(type = SentryReporter::class, factory = { reporter })))
        }
        @JvmStatic fun forRootAsync(configure: SentryOptions.(Resolver) -> Unit): DynamicModule =
            DynamicModule.async(SentryModule::class, listOf(SentryReporter::class)) { r -> forRoot { configure(r) } }
    }
}
