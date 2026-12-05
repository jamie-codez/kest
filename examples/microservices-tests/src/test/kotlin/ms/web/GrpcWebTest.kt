package ms.web

import io.kest.core.Injectable
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.microservices.grpc.*
import org.junit.jupiter.api.Test
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest as JReq
import java.net.http.HttpResponse as JRes
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

// The same @GrpcRouter / @GrpcMethod handlers the native gRPC server serves, reached over HTTP as gRPC-Web.
data class WebHello(val name: String)
data class WebReply(val message: String)
data class WebCount(val upTo: Int)
data class WebNum(val value: Long)

@GrpcRouter class WebGreeter {
    @GrpcMethod("Greeter", "SayHello") fun sayHello(req: WebHello, meta: GrpcMetadata) = WebReply("Hello ${req.name} trace=${meta.headers["x-trace"]}")
    @GrpcMethod("Greeter", "Count") fun count(req: WebCount): Sequence<WebNum> = (1..req.upTo).asSequence().map { WebNum(it.toLong()) }
    @GrpcMethod("Greeter", "Sum") fun sum(numbers: Sequence<WebNum>): WebNum = WebNum(numbers.sumOf { it.value })
    @GrpcMethod("Greeter", "Budget") fun budget(req: WebHello, meta: GrpcMetadata) = WebReply(meta.remaining()?.let { if (it.toMillis() <= 500) "short" else "long" } ?: "none")
    @UseGuards(WebDeny::class) @GrpcMethod("Greeter", "Secret") fun secret(req: WebHello) = WebReply("top secret")
    @GrpcMethod("Greeter", "Missing") fun missing(req: WebHello): WebReply = throw NotFoundException("no one called ${req.name}")
}

@Injectable class WebDeny : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean = false
}

@Module(imports = [JacksonJsonModule::class], providers = [WebGreeter::class, WebDeny::class])
class WebModule

/** One gRPC-Web reply: the data messages, and the trailer's status and message. */
private class WebReplyFrames(val messages: List<ByteArray>, val status: Int, val message: String?)

class GrpcWebTest {
    private val http = HttpClient.newHttpClient()
    private val base = "application/grpc-web+proto"

    /** The `.proto` the server generates from the handlers: the same one a client would be given. */
    private fun schemaOf(app: io.kest.core.Container): ProtoSchema = ProtoSchema.parse(ProtoGenerator.generate(app, emptyList(), "web"))

    private fun rpcOf(schema: ProtoSchema, name: String) = schema.services().single().rpcs.single { it.name == name }

    /** The gRPC-Web request body for [messages] of an rpc: one data frame each. */
    private fun body(schema: ProtoSchema, rpc: com.squareup.wire.schema.Rpc, messages: List<Map<String, Any?>>): ByteArray =
        messages.fold(java.io.ByteArrayOutputStream()) { out, m -> out.also { it.write(grpcWebFrame(0, schema.encode(rpc.requestType!!, m))) } }.toByteArray()

    private fun frames(bytes: ByteArray): WebReplyFrames {
        val data = ArrayList<ByteArray>()
        var status = -1; var message: String? = null
        var i = 0
        while (i < bytes.size) {
            val flag = bytes[i].toInt() and 0xFF
            val length = java.nio.ByteBuffer.wrap(bytes, i + 1, 4).int
            val payload = bytes.copyOfRange(i + 5, i + 5 + length)
            if (flag == 0x80) {
                for (line in String(payload).split("\r\n").filter { it.isNotBlank() }) {
                    val (k, v) = line.split(": ", limit = 2)
                    when (k) { "grpc-status" -> status = v.toInt(); "grpc-message" -> message = v }
                }
            } else data += payload
            i += 5 + length
        }
        return WebReplyFrames(data, status, message)
    }

    private fun post(url: String, body: ByteArray, contentType: String = base, headers: Map<String, String> = emptyMap()): JRes<ByteArray> {
        val b = JReq.newBuilder(URI(url)).header("content-type", contentType).POST(JReq.BodyPublishers.ofByteArray(body))
        headers.forEach { (k, v) -> b.header(k, v) }
        return http.send(b.build(), JRes.BodyHandlers.ofByteArray())
    }

    @Test fun `a unary rpc answers with its message frame and an OK trailer, and the call's headers reach the handler`() {
        val app = Kest.create<WebModule>()
        val server = app.http(NettyHttpAdapter(0)) { useGrpc { packageName = "web" } }
        try {
            val schema = schemaOf(app); val rpc = rpcOf(schema, "SayHello")
            val res = post("http://localhost:${server.port}/web.Greeter/SayHello", body(schema, rpc, listOf(mapOf("name" to "Ann"))), headers = mapOf("x-trace" to "t-1"))
            assertEquals(200, res.statusCode())
            assertEquals("application/grpc-web+proto", res.headers().firstValue("content-type").orElseThrow())
            val reply = frames(res.body())
            assertEquals(0, reply.status)
            assertEquals("Hello Ann trace=t-1", schema.decode(rpc.responseType!!, reply.messages.single())["message"])
        } finally { server.stop(); app.close() }
    }

    @Test fun `a server stream writes one frame per message before its trailer`() {
        val app = Kest.create<WebModule>()
        val server = app.http(NettyHttpAdapter(0)) { useGrpc { packageName = "web" } }
        try {
            val schema = schemaOf(app); val rpc = rpcOf(schema, "Count")
            val reply = frames(post("http://localhost:${server.port}/web.Greeter/Count", body(schema, rpc, listOf(mapOf("upTo" to 3)))).body())
            assertEquals(0, reply.status)
            assertEquals(listOf(1L, 2L, 3L), reply.messages.map { (schema.decode(rpc.responseType!!, it)["value"] as Number).toLong() })
        } finally { server.stop(); app.close() }
    }

    @Test fun `a client stream is read in full and answered with one message`() {
        val app = Kest.create<WebModule>()
        val server = app.http(NettyHttpAdapter(0)) { useGrpc { packageName = "web" } }
        try {
            val schema = schemaOf(app); val rpc = rpcOf(schema, "Sum")
            val reply = frames(post("http://localhost:${server.port}/web.Greeter/Sum", body(schema, rpc, listOf(mapOf("value" to 5), mapOf("value" to 6), mapOf("value" to 7)))).body())
            assertEquals(0, reply.status)
            assertEquals(18L, (schema.decode(rpc.responseType!!, reply.messages.single())["value"] as Number).toLong())
        } finally { server.stop(); app.close() }
    }

    @Test fun `a handler's error is its gRPC status in the trailer, with HTTP 200`() {
        val app = Kest.create<WebModule>()
        val server = app.http(NettyHttpAdapter(0)) { useGrpc { packageName = "web" } }
        try {
            val schema = schemaOf(app); val rpc = rpcOf(schema, "Missing")
            val res = post("http://localhost:${server.port}/web.Greeter/Missing", body(schema, rpc, listOf(mapOf("name" to "Ben"))))
            assertEquals(200, res.statusCode(), "gRPC-Web reports errors in the trailer, not the HTTP status")
            val reply = frames(res.body())
            assertEquals(5, reply.status, "NOT_FOUND")
            assertEquals("no one called Ben", reply.message)
            assertTrue(reply.messages.isEmpty())
        } finally { server.stop(); app.close() }
    }

    @Test fun `the guards on the handler run, and a refusal is PERMISSION_DENIED`() {
        val app = Kest.create<WebModule>()
        val server = app.http(NettyHttpAdapter(0)) { useGrpc { packageName = "web" } }
        try {
            val schema = schemaOf(app); val rpc = rpcOf(schema, "Secret")
            val reply = frames(post("http://localhost:${server.port}/web.Greeter/Secret", body(schema, rpc, listOf(mapOf("name" to "x")))).body())
            assertEquals(7, reply.status, "PERMISSION_DENIED")
        } finally { server.stop(); app.close() }
    }

    @Test fun `grpc-timeout is the caller's deadline, and the handler can read what is left of it`() {
        val app = Kest.create<WebModule>()
        val server = app.http(NettyHttpAdapter(0)) { useGrpc { packageName = "web" } }
        try {
            val schema = schemaOf(app); val rpc = rpcOf(schema, "Budget")
            val url = "http://localhost:${server.port}/web.Greeter/Budget"
            val with = frames(post(url, body(schema, rpc, listOf(mapOf("name" to "x"))), headers = mapOf("grpc-timeout" to "300m")).body())
            assertEquals("short", schema.decode(rpc.responseType!!, with.messages.single())["message"], "300 ms is at most half a second")
            val without = frames(post(url, body(schema, rpc, listOf(mapOf("name" to "x")))).body())
            assertEquals("none", schema.decode(rpc.responseType!!, without.messages.single())["message"], "no timeout header, no deadline")
        } finally { server.stop(); app.close() }
    }

    @Test fun `grpc-web-text carries the same frames base64-encoded both ways`() {
        val app = Kest.create<WebModule>()
        val server = app.http(NettyHttpAdapter(0)) { useGrpc { packageName = "web" } }
        try {
            val schema = schemaOf(app); val rpc = rpcOf(schema, "SayHello")
            val encoded = Base64.getEncoder().encode(body(schema, rpc, listOf(mapOf("name" to "Cy"))))
            val res = post("http://localhost:${server.port}/web.Greeter/SayHello", encoded, contentType = "application/grpc-web-text")
            assertEquals("application/grpc-web-text+proto", res.headers().firstValue("content-type").orElseThrow())
            val reply = frames(Base64.getDecoder().decode(res.body()))
            assertEquals(0, reply.status)
            assertEquals("Hello Cy trace=null", schema.decode(rpc.responseType!!, reply.messages.single())["message"])
        } finally { server.stop(); app.close() }
    }

    @Test fun `a native gRPC request on the HTTP port is refused, and a malformed body is INVALID_ARGUMENT`() {
        val app = Kest.create<WebModule>()
        val server = app.http(NettyHttpAdapter(0)) { useGrpc { packageName = "web" } }
        try {
            val schema = schemaOf(app); val rpc = rpcOf(schema, "SayHello")
            val url = "http://localhost:${server.port}/web.Greeter/SayHello"
            assertEquals(415, post(url, body(schema, rpc, listOf(mapOf("name" to "x"))), contentType = "application/grpc").statusCode())
            val cutShort = frames(post(url, byteArrayOf(0, 0, 0, 0, 9, 1)).body())
            assertEquals(3, cutShort.status, "INVALID_ARGUMENT")
        } finally { server.stop(); app.close() }
    }

    @Test fun `the generated proto is served on request and written when asked, and an unknown rpc is not found`() {
        val app = Kest.create<WebModule>()
        val written = File("build/grpc-web/greeter.proto")
        written.delete()
        val server = app.http(NettyHttpAdapter(0)) { useGrpc { packageName = "web"; protoPath = "/web/greeter.proto"; autoProtoFile = written.path } }
        try {
            val res = http.send(JReq.newBuilder(URI("http://localhost:${server.port}/web/greeter.proto")).build(), JRes.BodyHandlers.ofString())
            assertEquals(200, res.statusCode())
            assertTrue("service Greeter {" in res.body() && "rpc SayHello(WebHello) returns (WebReply);" in res.body(), res.body())
            assertTrue(written.exists(), "autoProtoFile writes the same text at startup")
            assertEquals(res.body().trim(), written.readText().trim())
            assertEquals(404, post("http://localhost:${server.port}/web.Greeter/Nope", ByteArray(0)).statusCode())
        } finally { server.stop(); app.close() }
    }
}
