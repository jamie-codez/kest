package io.kest.http.client

import com.sun.net.httpserver.HttpServer
import io.kest.core.KestException
import io.kest.http.Codec
import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.Duration
import kotlin.reflect.KType
import kotlin.test.*

class HttpClientsTest {
    /** A small backend that answers every request with its name and the headers it was sent with. */
    private fun backend(name: String): HttpServer {
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/") { exchange ->
            val auth = exchange.requestHeaders.getFirst("authorization") ?: "none"
            val body = "$name auth=$auth path=${exchange.requestURI.path}".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        return server
    }

    private fun url(server: HttpServer) = "http://127.0.0.1:${server.address.port}"

    private object NoCodec : Codec {
        override fun decode(bytes: ByteArray, type: KType): Any? = null
        override fun encode(value: Any, type: KType?): ByteArray = ByteArray(0)
    }

    @Test fun `each named client calls its own base URL with its own headers`() {
        val google = backend("google")
        val twitter = backend("twitter")
        try {
            val options = HttpClientsOptions().apply {
                client("google") {
                    baseUrl = url(google)
                    header("authorization", "Bearer google-token")
                }
                client("twitter") {
                    baseUrl = url(twitter)
                    header("authorization", "Bearer twitter-token")
                }
            }
            // the same construction HttpClientsModule's provider performs for the container
            val clients = HttpClients(options.clients.mapValues { (_, opts) -> HttpClientService(opts) { NoCodec } })

            assertEquals("google auth=Bearer google-token path=/userinfo", clients["google"].get("/userinfo").text)
            assertEquals("twitter auth=Bearer twitter-token path=/2/me", clients["twitter"].get("/2/me").text)
            assertEquals(setOf("google", "twitter"), clients.names())
        } finally {
            google.stop(0)
            twitter.stop(0)
        }
    }

    @Test fun `defaults apply to every client and a client's own setting wins`() {
        val server = backend("shared")
        try {
            val options = HttpClientsOptions().apply {
                defaults { baseUrl = url(server); timeout = Duration.ofSeconds(3); header("authorization", "Bearer default") }
                client("plain")
                client("own") { header("authorization", "Bearer own") }
            }
            val clients = HttpClients(options.clients.mapValues { (_, opts) -> HttpClientService(opts) { NoCodec } })
            assertEquals("shared auth=Bearer default path=/a", clients["plain"].get("/a").text)
            assertEquals("shared auth=Bearer own path=/b", clients["own"].get("/b").text)
        } finally {
            server.stop(0)
        }
    }

    @Test fun `an unknown name fails with the names that are registered`() {
        val clients = HttpClients(emptyMap())
        val error = assertFailsWith<KestException> { clients["github"] }
        assertTrue("github" in error.message!!)
    }

    @Test fun `a name cannot be registered twice`() {
        assertFailsWith<IllegalArgumentException> {
            HttpClientsOptions().apply { client("google"); client("google") }
        }
    }
}
