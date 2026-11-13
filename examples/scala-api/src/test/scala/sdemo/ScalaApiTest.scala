package sdemo

import io.kest.core.Kest
import io.kest.http.KestHttp
import io.kest.http.jdk.JdkHttpAdapter
import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import org.junit.jupiter.api.Assertions._
import org.junit.jupiter.api.Test

class ScalaApiTest {
  @Test def `scala backend served over real http`(): Unit = {
    val app = Kest.run(classOf[AppModule])
    val server = KestHttp.start(app, new JdkHttpAdapter(0), c => c.usePipes(classOf[io.kest.validation.ValidationPipe]))
    try {
      val base = s"http://localhost:${server.getPort()}"
      val http = HttpClient.newHttpClient()
      def call(m: String, p: String, body: String = null): HttpResponse[String] = http.send(
        HttpRequest.newBuilder(new URI(base + p)).header("Content-Type", "application/json")
          .method(m, if (body == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString())
      assertTrue(call("GET", "/books/7?verbose=true").body().contains("book 7 (verbose)"))
      assertEquals(201, call("POST", "/books", """{"title":"Dune","pages":412}""").statusCode())
      assertEquals(400, call("POST", "/books", """{"title":"","pages":0}""").statusCode())
      assertTrue(call("GET", "/books/count").body().contains("1"))
    } finally { server.stop(); app.close() }
  }
}
