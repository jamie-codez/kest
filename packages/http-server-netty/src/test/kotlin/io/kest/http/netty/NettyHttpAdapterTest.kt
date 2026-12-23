package io.kest.http.netty

import io.kest.core.Module
import io.kest.core.Controller
import io.kest.http.Get
import io.kest.http.http
import io.kest.testing.Testing
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@Controller("/ping") class NettyPingController {
    @Get fun ping(): String = "pong"
}

@Module(controllers = [NettyPingController::class]) class NettyPingModule

/** Tells the test that a request has reached [NettySlowController], which then takes 300 ms to answer. */
private object NettySlow { val started = CountDownLatch(1) }

@Controller("/slow") class NettySlowController {
    @Get fun slow(): String { NettySlow.started.countDown(); Thread.sleep(300); return "finished" }
}

@Module(controllers = [NettySlowController::class]) class NettySlowModule

class NettyHttpAdapterTest {
    @Test fun `a route answers over Netty`() {
        Testing.createModule<NettyPingModule>().use { m ->
            m.startHttp(NettyHttpAdapter(0)).get("/ping").expectStatus(200).expectBodyContains("pong")
        }
    }

    /** Stopping lets the request in flight finish: the handler ends about 300 ms after stop() is called, and the client still gets its 200. */
    @Test fun `stop lets a request in flight receive its full response`() {
        Testing.createModule<NettySlowModule>().use { m ->
            val server = m.container.http(NettyHttpAdapter(0))
            val request = CompletableFuture.supplyAsync {
                HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI("http://127.0.0.1:${server.port}/slow")).build(), HttpResponse.BodyHandlers.ofString())
            }
            assertTrue(NettySlow.started.await(5, TimeUnit.SECONDS), "the request should reach the handler")
            server.stop()
            val response = request.get(10, TimeUnit.SECONDS)
            assertEquals(200, response.statusCode())
            assertEquals("finished", response.body())
        }
    }

    /** `ab -k` and other HTTP/1.0 clients keep a connection only if the response says so: "Connection: keep-alive". */
    @Test fun `an HTTP-1-0 keep-alive request gets keep-alive back and the connection stays open`() {
        Testing.createModule<NettyPingModule>().use { m ->
            val server = m.startHttp(NettyHttpAdapter(0))
            Socket("127.0.0.1", server.port).use { socket ->
                socket.soTimeout = 3_000
                val out = socket.getOutputStream()
                val input = socket.getInputStream()
                repeat(2) {   // the same connection serves a second request
                    out.write("GET /ping HTTP/1.0\r\nHost: localhost\r\nConnection: Keep-Alive\r\n\r\n".toByteArray())
                    out.flush()
                    val head = readHead(input)
                    assertTrue(head.contains("200"), head)
                    assertTrue(head.lowercase().contains("connection: keep-alive"), head)
                    readBody(input, head)
                }
            }
        }
    }

    private fun readHead(input: java.io.InputStream): String {
        val sb = StringBuilder()
        while (!sb.endsWith("\r\n\r\n")) {
            val b = input.read(); if (b < 0) break; sb.append(b.toChar())
        }
        return sb.toString()
    }

    private fun readBody(input: java.io.InputStream, head: String) {
        val length = Regex("(?i)content-length: *(\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
        input.readNBytes(length)
    }
}
