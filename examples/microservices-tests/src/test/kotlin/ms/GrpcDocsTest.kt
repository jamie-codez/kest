package ms

import io.kest.core.Json
import io.kest.core.Kest
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.grpcdocs.*
import io.kest.microservices.grpc.*
import org.junit.jupiter.api.Test
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest as JReq
import java.net.http.HttpResponse as JRes
import kotlin.test.*

class GrpcDocsTest {
    private val proto = File("src/test/resources/proto/greeter.proto").absolutePath
    private val http = HttpClient.newHttpClient()
    private fun get(url: String) = http.send(JReq.newBuilder(URI(url)).build(), JRes.BodyHandlers.ofString())
    private fun post(url: String, json: String) = http.send(JReq.newBuilder(URI(url)).header("content-type", "application/json").POST(JReq.BodyPublishers.ofString(json)).build(), JRes.BodyHandlers.ofString())

    @Test fun `the docs describe every service and rpc from the proto files, and the sandbox calls the real gRPC server`() {
        val app = Kest.create<GrpcModule>(); val schema = ProtoSchema.load(proto)
        val grpc = app.grpc(0, schema) { }
        val web = app.http(NettyHttpAdapter(0)) { useGrpcDocs(schema) { title = "Greeter API"; targetHost = "localhost"; targetPort = grpc.port } }
        try {
            val base = "http://127.0.0.1:${web.port}/grpc-docs"
            val page = get(base); assertEquals(200, page.statusCode()); assertTrue("Greeter API" in page.body() && "<script>" in page.body())

            @Suppress("UNCHECKED_CAST") val model = Json.parseObject(get("$base/schema.json").body())
            assertEquals("Greeter API", model["title"])
            @Suppress("UNCHECKED_CAST") val services = model["services"] as List<Map<String, Any?>>
            assertEquals("demo.Greeter", services.single()["fullName"])
            @Suppress("UNCHECKED_CAST") val rpcs = (services.single()["rpcs"] as List<Map<String, Any?>>).associateBy { it["name"] }
            assertEquals(setOf("SayHello", "Count", "Sum", "Chat", "Secret", "Missing"), rpcs.keys)
            assertEquals<Any?>(mapOf("SayHello" to "unary", "Count" to "serverStream", "Sum" to "clientStream", "Chat" to "bidi"), rpcs.filterKeys { it in setOf("SayHello", "Count", "Sum", "Chat") }.mapValues { it.value["kind"] })
            assertEquals("Greets someone by name.", rpcs["SayHello"]!!["doc"], "comments in the .proto become documentation")
            @Suppress("UNCHECKED_CAST") val req = rpcs["SayHello"]!!["request"] as Map<String, Any?>
            assertEquals("Who to greet.", req["doc"])
            @Suppress("UNCHECKED_CAST") val fields = (req["fields"] as List<Map<String, Any?>>).associateBy { it["name"] }
            assertEquals(listOf("name", "times", "tags", "level"), fields.keys.toList()); assertEquals(true, fields["tags"]!!["repeated"]); assertEquals("int32", fields["times"]!!["type"])
            @Suppress("UNCHECKED_CAST") assertEquals<Any?>(listOf("LOW", "HIGH"), (fields["level"]!!["message"] as Map<String, Any?>)["enum"], "enums list their values")
            assertEquals<Any?>(mapOf("name" to "", "times" to 0, "tags" to listOf(""), "level" to "LOW"), rpcs["SayHello"]!!["example"].let { (it as Map<*, *>).mapValues { e -> e.value.let { v -> if (v is Number) v.toInt() else v } } }, "a request skeleton")

            // the sandbox: unary, server stream, client stream, a bidi refusal, a bad rpc
            val unary = Json.parseObject(post("$base/call", """{"service":"Greeter","method":"SayHello","request":{"name":"Docs","times":2,"tags":["x"]},"metadata":{"x-trace":"sandbox"}}""").body())
            assertEquals(true, unary["ok"]); assertEquals("Hello Docs x2 [x] trace=sandbox", (unary["response"] as Map<*, *>)["message"])
            @Suppress("UNCHECKED_CAST") val stream = Json.parseObject(post("$base/call", """{"service":"Greeter","method":"Count","request":{"upTo":4}}""").body())["response"] as List<Map<String, Any?>>
            assertEquals(listOf(1L, 2L, 3L, 4L), stream.map { (it["value"] as Number).toLong() })
            val sum = Json.parseObject(post("$base/call", """{"service":"Greeter","method":"Sum","requests":[{"value":5},{"value":6}]}""").body())
            assertEquals(11L, ((sum["response"] as Map<*, *>)["value"] as Number).toLong())
            assertEquals(400, post("$base/call", """{"service":"Greeter","method":"Chat","request":{}}""").statusCode(), "bidirectional streams are not callable")
            assertEquals(404, post("$base/call", """{"service":"Greeter","method":"Nope","request":{}}""").statusCode())
            val failed = Json.parseObject(post("$base/call", """{"service":"Greeter","method":"Missing","request":{"name":"x"}}""").body())
            assertEquals(false, failed["ok"], "an rpc that fails is reported with its error, not as an HTTP failure"); assertNotNull(failed["error"])
        } finally { web.stop(); grpc.close(); app.close() }
    }

    @Test fun `without a target the page is documentation only`() {
        val app = Kest.create<GrpcModule>(); val schema = ProtoSchema.load(proto)
        val web = app.http(NettyHttpAdapter(0)) { useGrpcDocs(schema) { path = "/rpc-docs" } }
        try {
            assertEquals(200, get("http://127.0.0.1:${web.port}/rpc-docs").statusCode()); assertEquals(200, get("http://127.0.0.1:${web.port}/rpc-docs/schema.json").statusCode())
            assertEquals(404, post("http://127.0.0.1:${web.port}/rpc-docs/call", "{}").statusCode(), "no proxy endpoint exists")
        } finally { web.stop(); app.close() }
    }
}
