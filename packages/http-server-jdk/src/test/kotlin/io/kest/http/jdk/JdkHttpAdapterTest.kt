package io.kest.http.jdk

import io.kest.core.Module
import io.kest.core.Controller
import io.kest.http.Get
import io.kest.http.http
import io.kest.testing.Testing
import kotlin.test.Test
import kotlin.test.assertEquals
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertTrue

@Controller("/ping") class PingController {
    @Get fun ping(): String = "pong"
}

@Module(controllers = [PingController::class]) class PingModule

/** Tells the test that a request has reached [SlowController], which then takes 300 ms to answer. */
private object JdkSlow { val started = CountDownLatch(1) }

@Controller("/slow") class SlowController {
    @Get fun slow(): String { JdkSlow.started.countDown(); Thread.sleep(300); return "finished" }
}

@Module(controllers = [SlowController::class]) class SlowModule

class JdkHttpAdapterTest {
    @Test fun `a route answers over the JDK HTTP server`() {
        Testing.createModule<PingModule>().use { m ->
            m.startHttp(JdkHttpAdapter(0)).get("/ping").expectStatus(200).expectBodyContains("pong")
        }
    }

    @Test fun `an unknown path is a 404`() {
        Testing.createModule<PingModule>().use { m ->
            m.startHttp(JdkHttpAdapter(0)).get("/nope").expectStatus(404)
        }
    }

    /** Stopping lets the request in flight finish: the handler ends about 300 ms after stop() is called, and the client still gets its 200. */
    @Test fun `stop lets a request in flight receive its full response`() {
        Testing.createModule<SlowModule>().use { m ->
            val server = m.container.http(JdkHttpAdapter(0))
            val request = CompletableFuture.supplyAsync {
                HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI("http://127.0.0.1:${server.port}/slow")).build(), HttpResponse.BodyHandlers.ofString())
            }
            assertTrue(JdkSlow.started.await(5, TimeUnit.SECONDS), "the request should reach the handler")
            server.stop()
            val response = request.get(10, TimeUnit.SECONDS)
            assertEquals(200, response.statusCode())
            assertEquals("finished", response.body())
        }
    }
}
