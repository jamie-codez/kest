package io.kest.http.vertx

import io.kest.core.Controller
import io.kest.core.Module
import io.kest.http.Body
import io.kest.http.Get
import io.kest.http.Header
import io.kest.http.Post
import io.kest.http.QueryParam
import io.kest.http.RawResponse
import io.kest.http.Response
import io.kest.http.ResponseStream
import io.kest.http.StreamSink
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.Testing
import kotlin.test.Test
import kotlin.test.assertEquals

data class EchoDto(val text: String)

@Controller("/ping") class PingController {
    @Get fun ping(): String = "pong"
    @Get("/params") fun params(@QueryParam name: String, @Header("x-team") team: String): String = "$name/$team"
    @Post("/echo") fun echo(@Body body: EchoDto): EchoDto = body
    @Get("/stream") fun stream(@Response res: RawResponse) {
        res.type("text/plain").stream(object : ResponseStream {
            override val contentType = "text/plain"
            override fun writeTo(sink: StreamSink) { sink.write("one ".toByteArray()); sink.write("two".toByteArray()) }
        })
    }
}

@Module(imports = [JacksonJsonModule::class], controllers = [PingController::class]) class PingModule

class VertxHttpAdapterTest {
    @Test fun `a route answers over Vert x`() {
        Testing.createModule<PingModule>().use { m ->
            m.startHttp(VertxHttpAdapter(0)).get("/ping").expectStatus(200).expectBodyContains("pong")
        }
    }

    @Test fun `an unknown path is a 404`() {
        Testing.createModule<PingModule>().use { m ->
            m.startHttp(VertxHttpAdapter(0)).get("/nope").expectStatus(404)
        }
    }

    @Test fun `the body, the query string and the headers arrive decoded`() {
        Testing.createModule<PingModule>().use { m ->
            val s = m.startHttp(VertxHttpAdapter(0))
            s.post("/ping/echo", """{"text":"hello"}""").expectStatus(201).expectBodyContains("\"text\":\"hello\"")
            s.get("/ping/params?name=a%20b", mapOf("x-team" to "core")).expectStatus(200).expectBodyContains("a b/core")
        }
    }

    @Test fun `a streamed response is sent in full`() {
        Testing.createModule<PingModule>().use { m ->
            m.startHttp(VertxHttpAdapter(0)).get("/ping/stream").expectStatus(200).expectBodyContains("one two")
        }
    }

    @Test fun `the engine can share a Vert x instance it was given`() {
        val vertx = io.vertx.core.Vertx.vertx()
        try {
            Testing.createModule<PingModule>().use { m ->
                m.startHttp(VertxHttpAdapter(0, vertx = vertx)).get("/ping").expectStatus(200)
            }
            // stopping the engine leaves the shared instance running: it still runs a task
            assertEquals(42, vertx.executeBlocking(java.util.concurrent.Callable { 42 }).toCompletionStage().toCompletableFuture().get())
        } finally { vertx.close() }
    }
}
