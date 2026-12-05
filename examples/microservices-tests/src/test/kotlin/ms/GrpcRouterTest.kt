package ms

import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.Codec
import io.kest.json.jackson.JacksonJsonModule
import io.kest.microservices.grpc.*
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.assertEquals

// A @GrpcRouter is a gRPC entry class: its handlers are the service's methods, and a GrpcContext parameter says which call it is.
@GrpcRouter class GreetRouter {
    @GrpcMethod("Greeter", "SayHello")
    fun sayHello(req: HelloRequest, ctx: GrpcContext) = HelloReply("${req.name} via ${ctx.service}.${ctx.method}")

    @GrpcMethod("Greeter", "Secret")
    fun secret(req: HelloRequest, ctx: GrpcContext) = HelloReply("${ctx.method} for ${req.name}")
}

@Module(imports = [JacksonJsonModule::class], providers = [GreetRouter::class])
class RouterModule

class GrpcRouterTest {
    private val proto = File("src/test/resources/proto/greeter.proto").absolutePath

    @Test fun `a router's methods serve the gRPC service, and get the call's service and method names`() {
        val app = Kest.create<RouterModule>()
        val schema = ProtoSchema.load(proto)
        val server = app.grpc(0, schema)
        val client = GrpcClient("127.0.0.1", server.port, schema) { app.get(Codec::class) }
        try {
            val reply = client.unary<HelloReply>("Greeter", "SayHello", HelloRequest("Ann", 1, emptyList(), Level.LOW))
            assertEquals("Ann via demo.Greeter.SayHello", reply.message, "the GrpcContext parameter names the service and the method")

            val secret = client.unary<HelloReply>("Greeter", "Secret", HelloRequest("Ben", 1, emptyList(), Level.LOW))
            assertEquals("Secret for Ben", secret.message, "each method gets its own call's context")
        } finally { client.close(); server.close(); app.close() }
    }
}
