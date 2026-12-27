package io.kest.reflect

import io.kest.core.*
import io.kest.http.*
import io.kest.http.jdk.JdkHttpAdapter
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest as JReq
import java.net.http.HttpResponse
import kotlin.test.*

@Injectable class Greeter { fun hello(n: String) = "hello $n" }

@Controller("/greet")
class GreetController(private val greeter: Greeter) {
    @Get("/{name}") fun greet(@PathParam("name") name: String, @QueryParam("shout") shout: Boolean?): Map<String, Any> =
        mapOf("message" to (if (shout == true) greeter.hello(name).uppercase() else greeter.hello(name)))
    @Post("") @HttpCode(201) fun create(@Body("title") title: String): Map<String, String> = mapOf("created" to title)
    @Get("/boom/now") fun boom(): String = throw NotFoundException("nothing here")
}

@Module(imports = [io.kest.json.jackson.JacksonJsonModule::class], providers = [Greeter::class], controllers = [GreetController::class]) class ReflectApp

/** The reflective loader builds the same descriptors the processor would, with no KSP involved. */
class ReflectiveAppTest {
    private val http = HttpClient.newHttpClient()
    private fun call(base: String, method: String, path: String, body: String? = null): HttpResponse<String> =
        http.send(JReq.newBuilder(URI("$base$path")).header("Content-Type", "application/json")
            .method(method, if (body == null) JReq.BodyPublishers.noBody() else JReq.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString())

    @Test fun `a module with no generated code is served over real HTTP`() {
        val app = Kest.run(ReflectApp::class.java)
        val server = KestHttp.start(app, JdkHttpAdapter(0))
        try {
            val base = "http://localhost:${server.port}"
            val first = call(base, "GET", "/greet/ada"); assertEquals(200, first.statusCode(), first.body())
            assertTrue(call(base, "GET", "/greet/ada").body().contains("hello ada"))
            assertTrue(call(base, "GET", "/greet/ada?shout=true").body().contains("HELLO ADA"))
            val created = call(base, "POST", "/greet", """{"title":"x"}""")
            assertEquals(201, created.statusCode()); assertTrue(created.body().contains("\"x\""))
            assertEquals(400, call(base, "POST", "/greet", "{}").statusCode())
            assertEquals(404, call(base, "GET", "/greet/boom/now").statusCode())
        } finally { server.stop(); app.close() }
    }
}

@Injectable class Settings(@io.kest.config.Value("app.name") val name: String, @io.kest.config.Value("app.port", default = "8080") val port: Int)
@Module(imports = [io.kest.config.ConfigModule::class], providers = [Settings::class]) class SettingsApp

class ReflectiveValueTest {
    @Test fun `@Value works without generated code`() {
        val app = Kest.create<SettingsApp> { import(io.kest.config.ConfigModule.forRoot { ignoreEnvFile = true; ignoreEnvVars = true; load({ mapOf("app" to mapOf("name" to "kest")) }) }) }
        val s = app.get(Settings::class)
        assertEquals("kest", s.name); assertEquals(8080, s.port)
        app.close()
    }
}

@Controller("/events")
class EventsController {
    @Sse("/ticks") fun ticks(): kotlinx.coroutines.flow.Flow<ServerSentEvent> =
        kotlinx.coroutines.flow.flowOf(ServerSentEvent("a"), ServerSentEvent("b", event = "tick"))
}

@Module(controllers = [EventsController::class]) class SseReflectApp

/** `@Sse` is read by the reflective loader too: the route is a GET that streams its flow as events. */
class ReflectiveSseTest {
    @Test fun `a route marked @Sse streams its flow as server-sent events without generated code`() {
        val app = Kest.run(SseReflectApp::class.java)
        val server = KestHttp.start(app, JdkHttpAdapter(0))
        try {
            val response = HttpClient.newHttpClient().send(
                JReq.newBuilder(URI("http://localhost:${server.port}/events/ticks")).GET().build(), HttpResponse.BodyHandlers.ofString())
            assertEquals(200, response.statusCode())
            assertEquals("text/event-stream; charset=utf-8", response.headers().firstValue("content-type").get())
            assertEquals("data: a\n\nevent: tick\ndata: b\n\n", response.body())
        } finally { server.stop(); app.close() }
    }
}

@Controller("/lists")
class ListSseController {
    /** One value of a generic type is one event: its JSON is the whole return type, not the first type argument. */
    @Sse("/once") fun once(): List<Int> = listOf(1, 2, 3)
    @Sse("/flow") fun flow(): kotlinx.coroutines.flow.Flow<Int> = kotlinx.coroutines.flow.flowOf(4, 5)
}

@Module(imports = [io.kest.json.kotlinx.KotlinxJsonModule::class], controllers = [ListSseController::class]) class KotlinxSseApp

class ReflectiveSingleEventTest {
    private fun get(port: Int, path: String): String =
        HttpClient.newHttpClient().send(JReq.newBuilder(URI("http://localhost:$port$path")).GET().build(), HttpResponse.BodyHandlers.ofString()).body()

    @Test fun `a generic value returned from an @Sse route is one event encoded as its whole type`() {
        val app = Kest.run(KotlinxSseApp::class.java)
        val server = KestHttp.start(app, JdkHttpAdapter(0))
        try {
            assertEquals("data: [1,2,3]\n\n", get(server.port, "/lists/once"))
            assertEquals("data: 4\n\ndata: 5\n\n", get(server.port, "/lists/flow"))
        } finally { server.stop(); app.close() }
    }
}
