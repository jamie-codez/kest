package jdemo;

import static org.junit.jupiter.api.Assertions.*;

import io.kest.core.Kest;
import io.kest.http.KestHttp;
import io.kest.http.jdk.JdkHttpAdapter;
import java.net.URI;
import java.net.http.*;
import org.junit.jupiter.api.Test;

class MavenJavaTest {
    @Test void javaAppBuiltByMavenIsServedOverRealHttp() throws Exception {
        var app = Kest.run(AppModule.class);
        var server = KestHttp.start(app, new JdkHttpAdapter(0), c -> c.usePipes(io.kest.validation.ValidationPipe.class));
        try {
            var http = HttpClient.newHttpClient();
            var base = "http://127.0.0.1:" + server.getPort();
            assertTrue(send(http, base, "GET", "/notes/3?tag=x", null).body().contains("note 3 #x"));
            assertEquals(201, send(http, base, "POST", "/notes", "{\"text\":\"hi\",\"priority\":2}").statusCode());
            assertEquals(400, send(http, base, "POST", "/notes", "{\"text\":\"\",\"priority\":0}").statusCode());
            assertTrue(send(http, base, "GET", "/notes/count", null).body().contains("1"));
        } finally { server.stop(); app.close(); }
    }

    private static HttpResponse<String> send(HttpClient http, String base, String m, String p, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base + p)).header("Content-Type", "application/json")
            .method(m, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
