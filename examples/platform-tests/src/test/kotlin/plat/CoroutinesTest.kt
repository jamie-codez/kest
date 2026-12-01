package plat

import io.kest.core.*
import io.kest.http.*
import io.kest.http.client.HttpStatusException
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

// ================================================================ coroutines and @Retry
class NotWorthRetrying : RuntimeException("retrying cannot fix this"), NotRetryable

@Injectable open class CoFetcher {
    val calls = AtomicInteger()

    @Retry(attempts = 4, delayMillis = 10, multiplier = 1.0, jitter = 0.0)
    open suspend fun fetch(): String {
        delay(5)                                       // a suspension point inside the retried call
        if (calls.incrementAndGet() < 3) error("not yet")
        return "ok after ${calls.get()}"
    }

    @Retry(attempts = 3, delayMillis = 1, jitter = 0.0, statuses = [503])
    open suspend fun unavailable(): String { calls.incrementAndGet(); throw HttpStatusException(503, "busy") }

    @Retry(attempts = 3, delayMillis = 1, jitter = 0.0, statuses = [503])
    open suspend fun notFound(): String { calls.incrementAndGet(); throw HttpStatusException(404, "no such thing") }

    @Retry(attempts = 5, delayMillis = 1, jitter = 0.0)
    open suspend fun neverRetried(): String { calls.incrementAndGet(); throw NotWorthRetrying() }

    @Retry(attempts = 4, delayMillis = 50, multiplier = 10.0, maxDelayMillis = 100, jitter = 0.0)
    open fun capped(): String { calls.incrementAndGet(); error("always") }
}

@Controller("/co")
class CoController(private val fetcher: CoFetcher) {
    companion object { val hangCancelled = CountDownLatch(1) }

    @Get("/context") suspend fun context(): Map<String, Any?> {
        val before = RequestContext["who"]
        delay(10)
        val afterDelay = RequestContext["who"]
        val onAnotherThread = withContext(Dispatchers.IO) { RequestContext["who"] }
        return mapOf("before" to before, "afterDelay" to afterDelay, "onAnotherThread" to onAnotherThread)
    }

    @Get("/retry") suspend fun retry(): String = fetcher.fetch()

    @Get("/ticks") fun ticks(): Flow<Map<String, Int>> = flow { for (i in 1..3) emit(mapOf("n" to i)) }

    @Get("/hang") suspend fun hang(): String =
        try { delay(60_000); "late" } catch (e: CancellationException) { hangCancelled.countDown(); throw e }
}

@Module(imports = [JacksonJsonModule::class], providers = [CoFetcher::class], controllers = [CoController::class])
class CoModule

class CoroutinesTest {
    @Test fun `a suspend handler keeps its request context across a delay and a thread hop`() {
        Testing.createModule<CoModule>().use { m ->
            m.startHttp(NettyHttpAdapter(0)) { useRequestContext { r -> mapOf("who" to r.header("x-who")) } }.also { s ->
                val body = s.get("/co/context", mapOf("x-who" to "ann")).expectStatus(200).text
                assertEquals("""{"before":"ann","afterDelay":"ann","onAnotherThread":"ann"}""", body.replace(" ", ""))
            }
        }
    }

    @Test fun `a suspend method's retries wait without blocking and succeed on a later try`() {
        Testing.createModule<CoModule>().use { m ->
            val fetcher = m.get<CoFetcher>()
            fetcher.calls.set(0)
            assertEquals("ok after 3", kotlinx.coroutines.runBlocking { fetcher.fetch() })
            assertEquals(3, fetcher.calls.get())
        }
    }

    @Test fun `statuses decide what is retried and NotRetryable is never retried`() {
        Testing.createModule<CoModule>().use { m ->
            val fetcher = m.get<CoFetcher>()
            fetcher.calls.set(0)
            assertFailsWith<HttpStatusException> { kotlinx.coroutines.runBlocking { fetcher.unavailable() } }
            assertEquals(3, fetcher.calls.get(), "503 is in statuses: all three tries")
            fetcher.calls.set(0)
            assertFailsWith<HttpStatusException> { kotlinx.coroutines.runBlocking { fetcher.notFound() } }
            assertEquals(1, fetcher.calls.get(), "404 is not in statuses: one try")
            fetcher.calls.set(0)
            assertFailsWith<NotWorthRetrying> { kotlinx.coroutines.runBlocking { fetcher.neverRetried() } }
            assertEquals(1, fetcher.calls.get(), "NotRetryable: one try")
        }
    }

    @Test fun `waits grow by the multiplier and stop at maxDelayMillis`() {
        Testing.createModule<CoModule>().use { m ->
            val fetcher = m.get<CoFetcher>()
            fetcher.calls.set(0)
            val started = System.nanoTime()
            assertFailsWith<IllegalStateException> { fetcher.capped() }
            val tookMs = (System.nanoTime() - started) / 1_000_000
            assertEquals(4, fetcher.calls.get())
            // waits: 50, then 500 capped to 100, then 100 again: at least 250 ms, far below the 5 s an uncapped schedule would take
            assertTrue(tookMs in 240..3000, "expected about 250 ms of waiting, took $tookMs ms")
        }
    }

    @Test fun `a Flow result streams as one JSON value per line`() {
        Testing.createModule<CoModule>().use { m ->
            m.startHttp(NettyHttpAdapter(0)).let { s ->
                val res = s.get("/co/ticks").expectStatus(200)
                assertEquals("application/x-ndjson", res.header("content-type"))
                assertEquals(listOf("""{"n":1}""", """{"n":2}""", """{"n":3}"""), res.text.lines().filter { it.isNotBlank() })
            }
        }
    }

    @Test fun `a request whose client gives up is cancelled while it waits`() {
        Testing.createModule<CoModule>().use { m ->
            m.startHttp(NettyHttpAdapter(0)).let { s ->
                val client = HttpClient.newHttpClient()
                val req = HttpRequest.newBuilder(URI("${s.baseUrl}/co/hang")).timeout(Duration.ofMillis(300)).GET().build()
                assertFailsWith<java.net.http.HttpTimeoutException> { client.send(req, HttpResponse.BodyHandlers.ofString()) }
                assertTrue(CoController.hangCancelled.await(5, TimeUnit.SECONDS), "the handler should see its coroutine cancelled")
            }
        }
    }
}
