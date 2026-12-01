package mdemo

import io.kest.core.Kest
import io.kest.http.http
import io.kest.http.jdk.JdkHttpAdapter
import io.kest.validation.ValidationPipe
import java.net.URI
import java.net.http.*
import kotlin.test.*

class MavenKotlinTest {
    @Test fun `a kotlin app built by maven is served over real http`() {
        val app = Kest.run<AppModule>()
        val server = app.http(JdkHttpAdapter(0)) { usePipes(ValidationPipe::class) }
        try {
            val http = HttpClient.newHttpClient()
            fun call(m: String, p: String, body: String? = null) = http.send(HttpRequest.newBuilder(URI("http://localhost:${server.port}$p")).header("Content-Type", "application/json")
                .method(m, if (body == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString())
            assertTrue(call("GET", "/notes/3?tag=x").body().contains("note 3 #x"))
            assertEquals(201, call("POST", "/notes", """{"text":"hi","priority":2}""").statusCode())
            assertEquals(400, call("POST", "/notes", """{"text":"","priority":0}""").statusCode())
            assertTrue(call("GET", "/notes/count").body().contains("1"))
        } finally { server.stop(); app.close() }
    }
}
