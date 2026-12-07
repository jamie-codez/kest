package ms

import io.kest.core.Injectable
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.Codec
import io.kest.http.ExecutionContext
import io.kest.http.Guard
import io.kest.http.UseGuards
import io.kest.json.jackson.JacksonJsonModule
import io.kest.microservices.grpc.*
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// A guard on a unary gRPC call reads the request message and the gRPC context through switchToRpc(), as a guard on any other transport does.
object GrpcGuardSeen { var data: Any? = null; var context: Any? = null }

@Injectable class GrpcArgumentsGuard : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        val rpc = ctx.switchToRpc()
        GrpcGuardSeen.data = rpc.getData(); GrpcGuardSeen.context = rpc.getContext()
        val context = rpc.getContext() as? GrpcContext ?: return false
        return rpc.getData() != null && context.service.endsWith("Greeter") && context.method == "SayHello"
    }
}

@Injectable class SayHelloGreeter {
    @UseGuards(GrpcArgumentsGuard::class)
    @GrpcMethod("Greeter", "SayHello") fun sayHello(req: HelloRequest) = HelloReply("ok ${req.name}")
}

@Module(imports = [JacksonJsonModule::class], providers = [GrpcArgumentsGuard::class, SayHelloGreeter::class])
class SayHelloGrpcModule

class GrpcGuardArgumentsTest {
    private val proto = File("src/test/resources/proto/greeter.proto").absolutePath

    @Test fun `a guard on a unary gRPC call gets the request message and the gRPC context from switchToRpc`() {
        val app = Kest.create<SayHelloGrpcModule>()
        val schema = ProtoSchema.load(proto)
        val server = app.grpc(0, schema)
        val client = GrpcClient("127.0.0.1", server.port, schema) { app.get(Codec::class) }
        try {
            val reply = client.unary<HelloReply>("Greeter", "SayHello", HelloRequest("Ann", 1, emptyList(), Level.LOW))
            assertEquals("ok Ann", reply.message, "the guard let the call through, so it saw the message and the context")
            assertEquals("Ann", (GrpcGuardSeen.data as Map<*, *>)["name"], "getData() is the decoded request message: ${GrpcGuardSeen.data}")
            assertTrue((GrpcGuardSeen.context as GrpcContext).service.endsWith("Greeter"), "getContext() names the service")
            assertEquals("SayHello", (GrpcGuardSeen.context as GrpcContext).method, "getContext() names the method")
        } finally { client.close(); server.close(); app.close() }
    }
}
