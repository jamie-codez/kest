package plat

import io.kest.core.BeforeApplicationShutdown
import io.kest.core.Controller
import io.kest.core.Injectable
import io.kest.core.Module
import io.kest.core.OnApplicationShutdown
import io.kest.core.Scope
import io.kest.http.Get
import io.kest.http.HttpContext
import io.kest.http.http
import io.kest.http.netty.NettyHttpAdapter
import io.kest.testing.Testing
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/** Request-scoped: a request resolves it while the server is stopping. */
@Injectable(scope = Scope.REQUEST)
class DrainAudit

/** Marks the stages of the shutdown, so the test knows when a request is in flight and when the shutdown has begun. */
@Injectable
class DrainProbe : BeforeApplicationShutdown, OnApplicationShutdown {
    val inFlight = CountDownLatch(1)
    val shuttingDown = CountDownLatch(1)
    val finished = CountDownLatch(1)
    override fun beforeApplicationShutdown(signal: String?) { shuttingDown.countDown() }
    override fun onApplicationShutdown(signal: String?) { finished.countDown() }
}

@Controller("/drain")
class DrainController(private val probe: DrainProbe) {
    @Get("/resolve") fun resolve(ctx: HttpContext): String {
        probe.inFlight.countDown()
        probe.shuttingDown.await(5, TimeUnit.SECONDS)   // still running when the shutdown begins, so the HTTP stop waits for it
        ctx.scope.get(DrainAudit::class)                 // resolves a provider while the server drains
        return "resolved"
    }
}

@Module(controllers = [DrainController::class], providers = [DrainProbe::class, DrainAudit::class])
class DrainModule

/**
 * The HTTP stop waits for requests in flight, and those requests resolve providers, which take the container's lock. The stopping hooks must
 * run without that lock, or close() and the request wait for each other forever.
 */
class StoppingRequestTest {
    @Test fun `a request that resolves a provider while the server is stopping completes, and close returns`() {
        val module = Testing.createModule<DrainModule>()
        val server = module.container.http(NettyHttpAdapter(0))
        val probe = module.get<DrainProbe>()
        val request = CompletableFuture.supplyAsync {
            HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI("http://127.0.0.1:${server.port}/drain/resolve")).timeout(Duration.ofSeconds(20)).build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        }
        assertTrue(probe.inFlight.await(10, TimeUnit.SECONDS), "the request should reach the handler")

        val closing = thread(isDaemon = true, name = "test-close") { module.container.close(null) }
        closing.join(8_000)                                   // the Kest shutdown deadline; a deadlock would keep close here
        assertFalse(closing.isAlive, "close must return within the shutdown deadline")

        val response = request.get(10, TimeUnit.SECONDS)
        assertEquals(200, response.statusCode())
        assertEquals("resolved", response.body())
        assertTrue(probe.finished.await(0, TimeUnit.SECONDS), "the application shutdown hook must still run")
    }
}
