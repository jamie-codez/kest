package gdemo

import io.kest.core.Kest
import io.kest.http.KestHttp
import io.kest.http.jdk.JdkHttpAdapter
import java.net.http.*
import org.junit.jupiter.api.Test
import static org.junit.jupiter.api.Assertions.*

class GroovyApiTest {
    @Test void 'groovy backend served over real http'() {
        def app = Kest.run(AppModule)
        def server = KestHttp.start(app, new JdkHttpAdapter(0)) { it.usePipes(io.kest.validation.ValidationPipe) }
        try {
            def base = "http://localhost:${server.port}"
            def http = HttpClient.newHttpClient()
            def call = { String m, String p, String body = null ->
                http.send(HttpRequest.newBuilder(URI.create(base + p)).header('Content-Type', 'application/json')
                    .method(m, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString())
            }
            assertTrue(call('GET', '/notes/3?tag=x').body().contains('note 3 #x'))
            assertEquals(201, call('POST', '/notes', '{"text":"hi","priority":2}').statusCode())
            assertEquals(400, call('POST', '/notes', '{"text":"","priority":0}').statusCode())
            assertTrue(call('GET', '/notes/count').body().contains('1'))
        } finally { server.stop(); app.close() }
    }
}
