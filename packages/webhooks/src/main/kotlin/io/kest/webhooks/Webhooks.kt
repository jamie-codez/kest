package io.kest.webhooks

import io.kest.core.Json
import io.kest.core.Logger
import io.kest.http.*
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest as JHttpRequest
import java.net.http.HttpResponse as JHttpResponse
import java.security.MessageDigest
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

// ===================================================================== signing (the Standard Webhooks scheme)

object WebhookSigning {
    fun hmacHex(secret: String, data: String): String = Mac.getInstance("HmacSHA256").also { it.init(SecretKeySpec(secret.toByteArray(), "HmacSHA256")) }.doFinal(data.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    fun equal(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    /** `v1=<hex>` over `"<id>.<timestamp>.<body>"`. */
    fun sign(secret: String, id: String, timestampSeconds: Long, body: String) = "v1=" + hmacHex(secret, "$id.$timestampSeconds.$body")
}

/** Why a delivery to you was refused. */
class WebhookVerificationException(message: String) : RuntimeException(message)

/**
 * Checks the signature of an incoming webhook against the RAW body. Pass the secret(s): during rotation, give both the old and the new, and either may match.
 * Understands three formats: Kest/Standard (`webhook-id`, `webhook-timestamp`, `webhook-signature: v1=...`), GitHub (`x-hub-signature-256: sha256=...`) and Stripe (`stripe-signature: t=...,v1=...`).
 */
class WebhookVerifier(private val secrets: List<String>, private val toleranceSeconds: Long = 300, private val clock: () -> Long = { System.currentTimeMillis() / 1000 }) {
    constructor(secret: String, toleranceSeconds: Long = 300) : this(listOf(secret), toleranceSeconds)

    /** Throws [WebhookVerificationException] unless the request is authentic and fresh. */
    fun verify(headers: (String) -> String?, body: ByteArray) {
        val text = String(body, Charsets.UTF_8)
        when {
            headers("stripe-signature") != null -> stripe(headers("stripe-signature")!!, text)
            headers("x-hub-signature-256") != null -> github(headers("x-hub-signature-256")!!, text)
            headers("webhook-signature") != null -> standard(headers("webhook-id") ?: fail("missing webhook-id"), headers("webhook-timestamp") ?: fail("missing webhook-timestamp"), headers("webhook-signature")!!, text)
            else -> fail("no signature header")
        }
    }
    fun verify(request: io.kest.http.HttpRequest) = verify({ request.header(it) }, request.body)

    private fun fail(m: String): Nothing = throw WebhookVerificationException(m)
    private fun fresh(ts: Long) { if (kotlin.math.abs(clock() - ts) > toleranceSeconds) fail("timestamp outside the tolerance (replay?)") }
    private fun standard(id: String, ts: String, header: String, body: String) {
        val t = ts.toLongOrNull() ?: fail("bad timestamp"); fresh(t)
        val given = header.split(' ', ',').filter { it.startsWith("v1=") }
        if (secrets.none { s -> val expected = WebhookSigning.sign(s, id, t, body); given.any { WebhookSigning.equal(it, expected) } }) fail("signature mismatch")
    }
    private fun github(header: String, body: String) {
        if (secrets.none { WebhookSigning.equal(header, "sha256=" + WebhookSigning.hmacHex(it, body)) }) fail("signature mismatch")
    }
    private fun stripe(header: String, body: String) {
        val parts = header.split(',').map { it.trim().split('=', limit = 2) }.filter { it.size == 2 }
        val t = parts.firstOrNull { it[0] == "t" }?.get(1)?.toLongOrNull() ?: fail("bad timestamp"); fresh(t)
        val sigs = parts.filter { it[0] == "v1" }.map { it[1] }
        if (secrets.none { s -> val expected = WebhookSigning.hmacHex(s, "$t.$body"); sigs.any { WebhookSigning.equal(it, expected) } }) fail("signature mismatch")
    }
}

/** `@UseGuards(WebhookGuard::class)` needs a no-argument form; for a configured secret use `useGuards(WebhookGuard(secret))`. Rejects with 401 when the signature is wrong. */
class WebhookGuard(private val verifier: WebhookVerifier) : Guard {
    constructor(secret: String) : this(WebhookVerifier(secret))
    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        try { verifier.verify(ctx.request) } catch (e: WebhookVerificationException) { throw UnauthorizedException("Invalid webhook signature: ${e.message}") }
        return true
    }
}

// ===================================================================== sending

class WebhookSubscription(val id: String, val url: String, val secret: String, val events: Set<String> = setOf("*"), var active: Boolean = true) {
    fun wants(event: String) = active && ("*" in events || event in events || events.any { it.endsWith(".*") && event.startsWith(it.removeSuffix("*")) })
}

class DeliveryAttempt(val attempt: Int, val status: Int?, val error: String?, val millis: Long)
class Delivery(val id: String, val subscriptionId: String, val event: String, val success: Boolean, val attempts: List<DeliveryAttempt>)

class WebhookSenderOptions {
    var maxAttempts = 6
    /** Waits before attempt 2, 3...: the last value is reused. */
    var backoff: List<Duration> = listOf(Duration.ofSeconds(5), Duration.ofSeconds(30), Duration.ofMinutes(5), Duration.ofMinutes(30), Duration.ofHours(2))
    var timeout: Duration = Duration.ofSeconds(10)
    var userAgent = "Kest-Webhooks/1"
    /** Refuse private and loopback addresses (SSRF protection for URLs your customers supply). Switch off for internal systems and tests. */
    var blockPrivateNetworks = true
    var sleeper: (Duration) -> Unit = { Thread.sleep(it) }
}

/**
 * Delivers events to customers' URLs. Each request is signed (`webhook-id`, `webhook-timestamp`, `webhook-signature`), a non-2xx answer or a network error is retried with backoff,
 * and 4xx answers other than 408, 425 and 429 are not retried (the receiver said no). [deliver] blocks the calling (virtual) thread; [publish] fans an event out to every matching subscription.
 * For delivery that survives a crash of this process, publish through the transactional outbox and call [deliver] from its handler.
 */
class WebhookSender(private val options: WebhookSenderOptions = WebhookSenderOptions(), private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build()) {
    private val log = Logger("Webhooks")
    private val subs = ConcurrentHashMap<String, WebhookSubscription>()
    private val history = java.util.Collections.synchronizedList(ArrayList<Delivery>())

    fun subscribe(url: String, secret: String, vararg events: String): WebhookSubscription = WebhookSubscription(UUID.randomUUID().toString(), url, secret, if (events.isEmpty()) setOf("*") else events.toSet()).also { subs[it.id] = it }
    fun unsubscribe(id: String) { subs.remove(id) }
    fun subscriptions(): List<WebhookSubscription> = subs.values.toList()
    fun deliveries(): List<Delivery> = history.toList()

    /** Sends [event] to every matching subscription in parallel and returns the outcomes. */
    fun publish(event: String, data: Any?): List<Delivery> {
        val id = "evt_" + UUID.randomUUID().toString().replace("-", "")
        val body = Json.stringify(mapOf("id" to id, "type" to event, "created" to System.currentTimeMillis() / 1000, "data" to data))
        return subs.values.filter { it.wants(event) }.map { s -> CompletableFuture.supplyAsync({ deliver(s, event, body, id) }, java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) }.map { it.join() }
    }

    /** Signs and posts [body] to one subscription, retrying. [messageId] stays the same across retries so the receiver can de-duplicate. */
    fun deliver(sub: WebhookSubscription, event: String, body: String, messageId: String = "msg_" + UUID.randomUUID().toString().replace("-", "")): Delivery {
        val attempts = ArrayList<DeliveryAttempt>(); var ok = false
        if (options.blockPrivateNetworks && isPrivate(sub.url)) return Delivery(messageId, sub.id, event, false, listOf(DeliveryAttempt(1, null, "URL points to a private or loopback address", 0))).also { history += it }
        for (n in 1..options.maxAttempts) {
            val ts = System.currentTimeMillis() / 1000; val t0 = System.nanoTime()
            val req = JHttpRequest.newBuilder(URI(sub.url)).timeout(options.timeout).header("content-type", "application/json").header("user-agent", options.userAgent)
                .header("webhook-id", messageId).header("webhook-timestamp", ts.toString()).header("webhook-signature", WebhookSigning.sign(sub.secret, messageId, ts, body)).header("webhook-event", event)
                .POST(JHttpRequest.BodyPublishers.ofString(body)).build()
            var status: Int? = null; var error: String? = null
            try { status = http.send(req, JHttpResponse.BodyHandlers.discarding()).statusCode() } catch (e: Exception) { error = "${e.javaClass.simpleName}: ${e.message}" }
            attempts += DeliveryAttempt(n, status, error, (System.nanoTime() - t0) / 1_000_000)
            if (status != null && status in 200..299) { ok = true; break }
            if (status != null && status in 400..499 && status !in setOf(408, 425, 429)) break
            if (n < options.maxAttempts) options.sleeper(options.backoff.getOrElse(n - 1) { options.backoff.last() })
        }
        if (!ok) log.warn("Webhook $messageId ($event) to ${sub.url} failed after ${attempts.size} attempt(s)")
        return Delivery(messageId, sub.id, event, ok, attempts).also { history += it; while (history.size > 1000) history.removeAt(0) }
    }

    private fun isPrivate(url: String): Boolean = try {
        java.net.InetAddress.getAllByName(URI(url).host).any { it.isLoopbackAddress || it.isSiteLocalAddress || it.isLinkLocalAddress || it.isAnyLocalAddress }
    } catch (e: Exception) { true }
}
