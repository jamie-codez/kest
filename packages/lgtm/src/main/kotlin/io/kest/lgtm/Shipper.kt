package io.kest.lgtm

import io.kest.core.Json
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicLong

/**
 * Sends items to a backend in batches from a background thread, so logging and exporting never slow a request.
 * The queue is bounded: when the backend is down or slow, the OLDEST waiting items are dropped (counted in [dropped]) instead of growing memory.
 * A failed send is counted in [failed] and the batch is discarded (observability data is not worth retrying forever).
 */
class Shipper<T>(private val name: String, capacity: Int = 10_000, private val batchSize: Int = 200, private val interval: Duration = Duration.ofSeconds(1), private val send: (List<T>) -> Unit) : AutoCloseable {
    private val queue = ArrayBlockingQueue<T>(capacity)
    val dropped = AtomicLong(); val failed = AtomicLong(); val sent = AtomicLong()
    @Volatile private var running = true
    private val worker = Thread({
        while (running) { try { Thread.sleep(interval.toMillis()) } catch (_: InterruptedException) { break }; flush() }
    }, "kest-lgtm-$name").also { it.isDaemon = true; it.start() }

    fun add(item: T) { while (!queue.offer(item)) { if (queue.poll() != null) dropped.incrementAndGet() } }

    /** Sends everything waiting now (also called by the background thread, and on [close]). */
    @Synchronized fun flush() {
        while (true) {
            val batch = ArrayList<T>(batchSize); queue.drainTo(batch, batchSize)
            if (batch.isEmpty()) return
            try { send(batch); sent.addAndGet(batch.size.toLong()) } catch (e: Exception) { failed.addAndGet(batch.size.toLong()) }
        }
    }
    override fun close() { running = false; worker.interrupt(); flush() }
}

/** A tiny JSON-over-HTTP client for the collectors' push APIs. */
internal object Push {
    private val client: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()
    fun json(url: String, body: Any?, headers: Map<String, String> = emptyMap(), timeout: Duration = Duration.ofSeconds(10)) {
        val b = HttpRequest.newBuilder(URI(url)).timeout(timeout).header("content-type", "application/json")
        headers.forEach { (k, v) -> b.header(k, v) }
        val res = client.send(b.POST(HttpRequest.BodyPublishers.ofString(Json.stringify(body))).build(), HttpResponse.BodyHandlers.ofString())
        if (res.statusCode() !in 200..299) throw java.io.IOException("$url answered ${res.statusCode()}: ${res.body().take(200)}")
    }
}
