package plat

import io.kest.core.*
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.http.netty.http2TlsContext
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest as JReq
import java.net.http.HttpResponse as JRes
import java.security.cert.X509Certificate
import javax.net.ssl.*
import kotlin.test.*

class EchoBody(val text: String = "", val n: Int = 0)
@Controller("/h2")
class H2Controller {
    @Get("/hello") fun hello(@QueryParam(defaultValue = "world") name: String) = "hello $name"
    @Post("/echo") fun echo(@Body body: EchoBody) = mapOf("text" to body.text.uppercase(), "n" to body.n + 1)
    @Get("/big") fun big(): String = "x".repeat(200_000)
    @Get("/missing") fun missing(): String = throw NotFoundException("nope")
}
@Module(imports = [JacksonJsonModule::class], controllers = [H2Controller::class]) class H2App

class Http2Test {
    private fun get(c: HttpClient, url: String) = c.send(JReq.newBuilder(URI(url)).build(), JRes.BodyHandlers.ofString())

    @Test fun `HTTP-2 over cleartext - upgrade from HTTP-1-1, multiplexed requests, bodies, errors`() {
        val m = Testing.createModule<H2App>(); val s = m.startHttp(NettyHttpAdapter(0, http2 = true))
        try {
            val h2 = HttpClient.newBuilder().version(HttpClient.Version.HTTP_2).build()
            val first = get(h2, "http://127.0.0.1:${s.port}/h2/hello?name=Ann")
            assertEquals(200, first.statusCode()); assertEquals("hello Ann", first.body())
            // the JDK client upgrades with `Upgrade: h2c`; later requests on the connection are HTTP/2 streams
            val second = get(h2, "http://127.0.0.1:${s.port}/h2/hello")
            assertEquals(HttpClient.Version.HTTP_2, second.version(), "served over HTTP/2"); assertEquals("hello world", second.body())

            val post = h2.send(JReq.newBuilder(URI("http://127.0.0.1:${s.port}/h2/echo")).header("content-type", "application/json").POST(JReq.BodyPublishers.ofString("""{"text":"abc","n":41}""")).build(), JRes.BodyHandlers.ofString())
            assertEquals(201, post.statusCode()); assertTrue("\"ABC\"" in post.body() && "42" in post.body(), post.body())
            assertEquals(404, get(h2, "http://127.0.0.1:${s.port}/h2/missing").statusCode()); assertEquals(200_000, get(h2, "http://127.0.0.1:${s.port}/h2/big").body().length, "a large body")

            val results = (1..50).map { i -> h2.sendAsync(JReq.newBuilder(URI("http://127.0.0.1:${s.port}/h2/hello?name=u$i")).build(), JRes.BodyHandlers.ofString()) }.map { it.join() }
            assertEquals((1..50).map { "hello u$it" }, results.map { it.body() }, "fifty concurrent streams, each answered correctly")

            // an HTTP/1.1 client is unaffected
            val h1 = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()
            val r1 = get(h1, "http://127.0.0.1:${s.port}/h2/hello?name=old"); assertEquals(HttpClient.Version.HTTP_1_1, r1.version()); assertEquals("hello old", r1.body())
        } finally { m.close() }
    }

    @Test fun `HTTP-2 over TLS is negotiated with ALPN, and HTTP-1-1 clients still connect`() {
        assumeTrue(runCatching { ProcessBuilder("openssl", "version").start().waitFor() == 0 }.getOrDefault(false), "openssl is not available")
        val dir = kotlin.io.path.createTempDirectory("kest-h2").toFile().also { it.deleteOnExit() }
        fun sh(vararg a: String) { val p = ProcessBuilder(*a).directory(dir).redirectErrorStream(true).start(); val out = p.inputStream.readAllBytes(); check(p.waitFor() == 0) { String(out) } }
        sh("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", "k.pem", "-out", "c.pem", "-days", "2", "-subj", "/CN=localhost", "-addext", "subjectAltName=DNS:localhost,IP:127.0.0.1")
        sh("openssl", "pkcs8", "-topk8", "-nocrypt", "-in", "k.pem", "-out", "k8.pem")
        val m = Testing.createModule<H2App>()
        val s = m.startHttp(NettyHttpAdapter(0, sslContext = http2TlsContext(java.io.File(dir, "c.pem"), java.io.File(dir, "k8.pem")), http2 = true))
        try {
            val trustAll = SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(object : X509TrustManager {
                override fun checkClientTrusted(c: Array<X509Certificate>?, a: String?) {}; override fun checkServerTrusted(c: Array<X509Certificate>?, a: String?) {}; override fun getAcceptedIssuers() = emptyArray<X509Certificate>() }), null) }
            val h2 = HttpClient.newBuilder().sslContext(trustAll).version(HttpClient.Version.HTTP_2).build()
            val r = get(h2, "https://localhost:${s.port}/h2/hello?name=tls")
            assertEquals(HttpClient.Version.HTTP_2, r.version(), "ALPN chose h2"); assertEquals("hello tls", r.body())
            val h1 = HttpClient.newBuilder().sslContext(trustAll).version(HttpClient.Version.HTTP_1_1).build()
            val r1 = get(h1, "https://localhost:${s.port}/h2/hello?name=h1"); assertEquals(HttpClient.Version.HTTP_1_1, r1.version(), "a client that does not offer h2 gets HTTP/1.1"); assertEquals("hello h1", r1.body())
        } finally { m.close() }
    }
}
