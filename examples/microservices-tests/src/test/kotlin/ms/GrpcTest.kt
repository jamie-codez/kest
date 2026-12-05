package ms

import io.kest.core.Injectable
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.*
import io.kest.json.jackson.JacksonJsonModule
import io.kest.microservices.RpcException
import io.kest.microservices.grpc.*
import io.kest.validation.NotBlank
import io.kest.validation.ValidationModule
import io.kest.validation.ValidationPipe
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

enum class Level { LOW, HIGH }
class HelloRequest(@NotBlank val name: String = "", val times: Int = 0, val tags: List<String> = emptyList(), val level: Level = Level.LOW)
class HelloReply(val message: String = "", val total: Long = 0, val blob: ByteArray = ByteArray(0), val level: Level = Level.LOW)
class CountRequest(val upTo: Int = 0)
class Num(val value: Int = 0)
class ChatMsg(val from: String = "", val text: String = "")

@Injectable
class GreeterService {
    @GrpcMethod fun sayHello(req: HelloRequest, meta: GrpcMetadata) =
        HelloReply("Hello ${req.name} x${req.times} [${req.tags.joinToString(",")}] trace=${meta.headers["x-trace"]}", req.times * 3_000_000_000L, "bytes".toByteArray(), req.level)

    @GrpcMethod fun count(req: CountRequest): Sequence<Num> = (1..req.upTo).asSequence().map { Num(it) }
    @GrpcMethod fun sum(numbers: Sequence<Num>): Num = Num(numbers.sumOf { it.value })
    @GrpcMethod fun chat(messages: Iterator<ChatMsg>): Sequence<ChatMsg> = sequence { for (m in messages) yield(ChatMsg("server", "echo: ${m.text}")) }

    @UseGuards(TokenGuard::class) @Role("ADMIN") @GrpcMethod fun secret(req: HelloRequest) = HelloReply("top secret for ${req.name}")
}

@Module(imports = [JacksonJsonModule::class, ValidationModule::class], providers = [GreeterService::class, TokenGuard::class])
class GrpcModule

class GrpcTest {
    private val proto = File("src/test/resources/proto/greeter.proto").absolutePath

    @Test fun `unary, server stream, client stream and bidirectional calls with typed messages, metadata, guards and status codes`() {
        val app = Kest.create<GrpcModule>()
        val schema = ProtoSchema.load(proto)
        val server = app.grpc(0, schema) { usePipes(ValidationPipe::class) }
        val client = GrpcClient("127.0.0.1", server.port, schema) { app.get(Codec::class) }
        try {
            // unary: strings, int32, repeated, enum, int64 beyond Int range, bytes
            val reply = client.unary<HelloReply>("Greeter", "SayHello", HelloRequest("Ann", 2, listOf("a", "b"), Level.HIGH), headers = mapOf("x-trace" to "t-1"))
            assertEquals("Hello Ann x2 [a,b] trace=t-1", reply.message, "the request and the call metadata arrive")
            assertEquals(6_000_000_000L, reply.total, "int64 round-trips past the int range"); assertEquals("bytes", String(reply.blob)); assertEquals(Level.HIGH, reply.level)

            // server streaming: lazy, in order
            assertEquals((1..5).toList(), client.serverStream<Num>("Greeter", "Count", CountRequest(5)).asSequence().map { it.value }.toList())

            // client streaming: one answer after the stream ends
            assertEquals(15, client.clientStream<Num>("Greeter", "Sum", (1..5).map { Num(it) }).value)

            // bidirectional: each reply arrives while the client is still sending (real interleaving, not batched)
            val chat = client.bidi<ChatMsg>("Greeter", "Chat")
            chat.send(ChatMsg("me", "one")); assertEquals("echo: one", chat.receive()!!.text)
            chat.send(ChatMsg("me", "two")); assertEquals("echo: two", chat.receive()!!.text)
            chat.finish(); assertEquals(null, chat.receive(), "the server ends its stream when the client does")

            // pipes run on the decoded message: ValidationPipe rejects a blank name -> INVALID_ARGUMENT -> 400
            assertEquals(400, assertFailsWith<RpcException> { client.unary<HelloReply>("Greeter", "SayHello", HelloRequest("", 1)) }.status)

            // guards read metadata exactly like HTTP headers; @Role applies; status codes map back
            assertEquals(401, assertFailsWith<RpcException> { client.unary<HelloReply>("Greeter", "Secret", HelloRequest("x")) }.status, "no token: UNAUTHENTICATED")
            assertEquals(403, assertFailsWith<RpcException> { client.unary<HelloReply>("Greeter", "Secret", HelloRequest("x"), headers = mapOf("x-token" to "user-token")) }.status, "@Role(ADMIN): PERMISSION_DENIED")
            assertEquals("top secret for x", client.unary<HelloReply>("Greeter", "Secret", HelloRequest("x"), headers = mapOf("x-token" to "admin-token")).message)
            client.headers["x-token"] = "admin-token"
            assertEquals("top secret for y", client.unary<HelloReply>("Greeter", "Secret", HelloRequest("y")).message, "default headers apply to every call")

            // a rpc declared in the proto with no handler is UNIMPLEMENTED
            assertEquals(501, assertFailsWith<RpcException> { client.unary<HelloReply>("Greeter", "Missing", HelloRequest("x")) }.status)
        } finally { client.close(); server.close(); app.close() }
    }

    @Test fun `an independent gRPC client (grpcurl, written in Go) can call the server`() {
        val docker = runCatching { ProcessBuilder("docker", "image", "inspect", "fullstorydev/grpcurl").redirectErrorStream(true).start().waitFor() == 0 }.getOrDefault(false)
        assumeTrue(docker, "grpcurl image is not available")
        val app = Kest.create<GrpcModule>(); val schema = ProtoSchema.load(proto); val server = app.grpc(0, schema)
        try {
            val dir = File(proto).parentFile.absolutePath
            fun grpcurl(vararg args: String): String {
                val p = ProcessBuilder(listOf("docker", "run", "--rm", "-v", "$dir:/protos", "fullstorydev/grpcurl", "-plaintext", "-import-path", "/protos", "-proto", "greeter.proto") + args.toList())
                    .redirectErrorStream(true).start()
                val out = p.inputStream.bufferedReader().readText(); p.waitFor(30, TimeUnit.SECONDS); return out
            }
            val unary = grpcurl("-d", """{"name":"curl","times":2,"tags":["x"],"level":"HIGH"}""", "host.docker.internal:${server.port}", "demo.Greeter/SayHello")
            assertTrue("\"message\": \"Hello curl x2 [x] trace=null\"" in unary, unary)
            assertTrue("\"total\": \"6000000000\"" in unary && "\"level\": \"HIGH\"" in unary && "\"blob\": \"Ynl0ZXM=\"" in unary, "int64 as a string and bytes as base64 is how every protobuf JSON mapping shows them: $unary")
            val stream = grpcurl("-d", """{"upTo":3}""", "host.docker.internal:${server.port}", "demo.Greeter/Count")
            assertEquals(listOf(1, 2, 3), Regex("\"value\": (\\d+)").findAll(stream).map { it.groupValues[1].toInt() }.toList(), stream)
        } finally { server.close(); app.close() }
    }

    /** A throwaway CA with a server certificate for localhost and a client certificate, made with openssl. */
    private class Pki(val dir: File) {
        private fun sh(vararg cmd: String) { val p = ProcessBuilder(*cmd).directory(dir).redirectErrorStream(true).start(); val out = p.inputStream.bufferedReader().readText(); check(p.waitFor() == 0) { "${cmd.joinToString(" ")}: $out" } }
        init {
            File(dir, "san.cnf").writeText("subjectAltName=DNS:localhost,IP:127.0.0.1\n")
            sh("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", "ca.key", "-out", "ca.crt", "-days", "2", "-subj", "/CN=Test CA")
            for (who in listOf("server", "client")) {
                sh("openssl", "req", "-newkey", "rsa:2048", "-nodes", "-keyout", "$who.pem", "-out", "$who.csr", "-subj", "/CN=${if (who == "server") "localhost" else "client"}")
                sh("openssl", "x509", "-req", "-in", "$who.csr", "-CA", "ca.crt", "-CAkey", "ca.key", "-CAcreateserial", "-out", "$who.crt", "-days", "2", "-extfile", "san.cnf")
                sh("openssl", "pkcs8", "-topk8", "-nocrypt", "-in", "$who.pem", "-out", "$who.key")
            }
            sh("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", "other-ca.key", "-out", "other-ca.crt", "-days", "2", "-subj", "/CN=Other CA")
        }
        fun f(n: String) = File(dir, n)
    }

    @Test fun `TLS and mutual TLS protect a gRPC server`() {
        assumeTrue(runCatching { ProcessBuilder("openssl", "version").start().waitFor() == 0 }.getOrDefault(false), "openssl is not available")
        val pki = Pki(kotlin.io.path.createTempDirectory("kest-pki").toFile().also { it.deleteOnExit() })
        val app = Kest.create<GrpcModule>(); val schema = ProtoSchema.load(proto)
        fun hello(c: GrpcClient) = c.unary<HelloReply>("Greeter", "SayHello", HelloRequest("Ann"), timeout = java.time.Duration.ofSeconds(5)).message
        val tlsServer = app.grpc(0, schema, GrpcTls(pki.f("server.crt"), pki.f("server.key")))
        try {
            GrpcClient("localhost", tlsServer.port, schema, GrpcClientTls(trustCerts = pki.f("ca.crt"))) { app.get(io.kest.http.Codec::class) }.use { c ->
                assertTrue(hello(c).startsWith("Hello Ann"), "a client that trusts the CA gets through, and everything is encrypted")
            }
            GrpcClient("localhost", tlsServer.port, schema, GrpcClientTls(trustCerts = pki.f("other-ca.crt"))) { app.get(io.kest.http.Codec::class) }.use { c ->
                assertFailsWith<RpcException>("a client that does not trust the server's CA is refused") { hello(c) }
            }
            GrpcClient("127.0.0.1", tlsServer.port, schema) { app.get(io.kest.http.Codec::class) }.use { c ->
                assertFailsWith<RpcException>("a plaintext client cannot talk to a TLS server") { hello(c) }
            }
        } finally { tlsServer.close() }
        val mtls = app.grpc(0, schema, GrpcTls(pki.f("server.crt"), pki.f("server.key"), trustCerts = pki.f("ca.crt"), requireClientCert = true))
        try {
            GrpcClient("localhost", mtls.port, schema, GrpcClientTls(pki.f("ca.crt"), pki.f("client.crt"), pki.f("client.key"))) { app.get(io.kest.http.Codec::class) }.use { c -> assertTrue(hello(c).startsWith("Hello Ann"), "with a client certificate signed by the CA") }
            GrpcClient("localhost", mtls.port, schema, GrpcClientTls(trustCerts = pki.f("ca.crt"))) { app.get(io.kest.http.Codec::class) }.use { c -> assertFailsWith<RpcException>("no client certificate: refused") { hello(c) } }
            assertFailsWith<IllegalArgumentException> { app.grpc(0, schema, GrpcTls(pki.f("server.crt"), pki.f("server.key"), requireClientCert = true)) }
        } finally { mtls.close(); app.close() }
    }
}
