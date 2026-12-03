package ms

import io.kest.core.Injectable
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.Codec
import io.kest.json.jackson.JacksonJsonModule
import io.kest.microservices.grpc.*
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A class the .proto form cannot hold: `Any` has no protobuf type. */
class OpaqueBag(val anything: Any? = null)

@Injectable class OpaqueService { @GrpcMethod fun put(b: OpaqueBag): OpaqueBag = b }
@Module(imports = [JacksonJsonModule::class], providers = [OpaqueService::class]) class OpaqueModule

@Injectable class NoArgService { @GrpcMethod fun ping(): Num = Num(7) }
@Module(imports = [JacksonJsonModule::class], providers = [NoArgService::class]) class NoArgModule

class GrpcGeneratorTest {
    @Test fun `the proto written from the handlers names every service, rpc, message and enum, with streaming where the signature streams`() {
        val proto = ProtoGenerator.generate(Kest.create<GrpcModule>())
        for (line in listOf(
            "service Greeter {",
            "  rpc SayHello(HelloRequest) returns (HelloReply);",
            "  rpc Count(CountRequest) returns (stream Num);",
            "  rpc Sum(stream Num) returns (Num);",
            "  rpc Chat(stream ChatMsg) returns (stream ChatMsg);",
            "  rpc Secret(HelloRequest) returns (HelloReply);",
            "enum Level {", "  LOW = 0;", "  HIGH = 1;",
            "message HelloRequest {", "  string name = 1;", "  int32 times = 2;", "  repeated string tags = 3;", "  Level level = 4;",
            "message HelloReply {", "  string message = 1;", "  int64 total = 2;", "  bytes blob = 3;",
        )) assertTrue(line in proto, "missing `$line` in:\n$proto")
        assertTrue("package " !in proto, "no package unless asked for")
    }

    @Test fun `the generated file serves the handlers when a client calls them through it, with the package in the names`() {
        val app = Kest.create<GrpcModule>()
        val file = File(Files.createTempDirectory("proto").toFile().also { it.deleteOnExit() }, "greeter.proto")
        ProtoGenerator.writeTo(file, app, packageName = "demo")
        assertTrue("package demo;" in file.readText())
        val schema = ProtoSchema.load(file.path)
        val server = app.grpc(0, schema)
        try {
            GrpcClient("localhost", server.port, schema) { app.get(Codec::class) }.use { client ->
                val reply = client.unary<HelloReply>("demo.Greeter", "SayHello", HelloRequest("Ann", 2, listOf("a", "b"), Level.HIGH))
                assertEquals("Hello Ann x2 [a,b] trace=null", reply.message, "the request fields arrive under their Kotlin names")
                assertEquals(Level.HIGH, reply.level)
                assertEquals((1..3).toList(), client.serverStream<Num>("Greeter", "Count", CountRequest(3)).asSequence().map { it.value }.toList())
                assertEquals(6, client.clientStream<Num>("Greeter", "Sum", (1..3).map { Num(it) }).value)
            }
        } finally { server.close(); app.close() }
    }

    @Test fun `a handler with no request and a result uses google protobuf Empty for the request`() {
        val app = Kest.create<NoArgModule>()
        val file = File(Files.createTempDirectory("proto").toFile().also { it.deleteOnExit() }, "noarg.proto")
        ProtoGenerator.writeTo(file, app)
        val text = file.readText()
        assertTrue("import \"google/protobuf/empty.proto\";" in text && "rpc Ping(google.protobuf.Empty) returns (Num);" in text, text)
        val schema = ProtoSchema.load(file.path)
        val server = app.grpc(0, schema)
        try {
            GrpcClient("localhost", server.port, schema) { app.get(Codec::class) }.use { client ->
                assertEquals(7, client.unary<Num>("NoArg", "Ping").value)
            }
        } finally { server.close(); app.close() }
    }

    @Test fun `a type with no protobuf form is refused by name instead of written wrongly`() {
        val error = assertFailsWith<IllegalArgumentException> { ProtoGenerator.generate(Kest.create<OpaqueModule>()) }
        assertTrue("Any" in (error.message ?: ""), error.message)
    }
}
