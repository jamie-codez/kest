package ms

import com.google.protobuf.DescriptorProtos.FileDescriptorProto
import io.grpc.ManagedChannel
import io.grpc.ManagedChannelBuilder
import io.grpc.Status
import io.grpc.StatusRuntimeException
import io.grpc.health.v1.HealthCheckRequest
import io.grpc.health.v1.HealthCheckResponse.ServingStatus
import io.grpc.health.v1.HealthGrpc
import io.grpc.reflection.v1.ServerReflectionGrpc
import io.grpc.reflection.v1.ServerReflectionRequest
import io.grpc.reflection.v1.ServerReflectionResponse
import io.grpc.stub.StreamObserver
import io.kest.core.Injectable
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.Codec
import io.kest.json.jackson.JacksonJsonModule
import io.kest.microservices.RpcException
import io.kest.microservices.grpc.*
import org.junit.jupiter.api.Test
import java.io.File
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

// Two hosts of the same Greeter, told apart by their answer.
@Injectable class NodeA { @GrpcMethod("Greeter", "SayHello") fun sayHello(req: HelloRequest) = HelloReply("A") }
@Injectable class NodeB { @GrpcMethod("Greeter", "SayHello") fun sayHello(req: HelloRequest) = HelloReply("B") }
@Module(imports = [JacksonJsonModule::class], providers = [NodeA::class]) class NodeAModule
@Module(imports = [JacksonJsonModule::class], providers = [NodeB::class]) class NodeBModule

// A call chain: Front forwards to Backend. Backend reports the deadline it was given; "slow" takes six seconds, far longer than any deadline the tests set.
@Injectable class Backend {
    @GrpcMethod("Greeter", "SayHello") fun sayHello(req: HelloRequest, meta: GrpcMetadata): HelloReply {
        if (req.name == "slow") Thread.sleep(6000)
        return HelloReply("left=${meta.remaining()?.toMillis() ?: -1}")
    }
}
@Module(imports = [JacksonJsonModule::class], providers = [Backend::class]) class BackendModule

/** How the front's call to the backend ended, and how long it took. */
object Upstream {
    @Volatile var client: GrpcClient? = null
    @Volatile var outcome: String? = null
}

@Injectable class Front {
    @GrpcMethod("Greeter", "SayHello") fun sayHello(req: HelloRequest): HelloReply {
        val started = System.nanoTime()
        try {
            return Upstream.client!!.unary<HelloReply>("Greeter", "SayHello", req)
        } catch (e: RpcException) {
            Upstream.outcome = "status ${e.status} after ${(System.nanoTime() - started) / 1_000_000} ms"
            throw e
        }
    }
}
@Module(imports = [JacksonJsonModule::class], providers = [Front::class]) class FrontModule

class GrpcServicesTest {
    private val proto = File("src/test/resources/proto/greeter.proto").absolutePath
    private val schema by lazy { ProtoSchema.load(proto) }

    private fun channel(port: Int): ManagedChannel = ManagedChannelBuilder.forAddress("localhost", port).usePlaintext().build()

    @Test fun `the standard health service reports each served service, and can be changed`() {
        val app = Kest.create<GrpcModule>(); val server = app.grpc(0, schema)
        val channel = channel(server.port)
        try {
            val health = HealthGrpc.newBlockingStub(channel)
            val service = schema.services().single().type.toString()
            assertEquals(ServingStatus.SERVING, health.check(HealthCheckRequest.newBuilder().setService(service).build()).status, "a served service starts SERVING")
            assertEquals(ServingStatus.SERVING, health.check(HealthCheckRequest.getDefaultInstance()).status, "the whole server is SERVING")
            server.health.setStatus(service, ServingStatus.NOT_SERVING)
            assertEquals(ServingStatus.NOT_SERVING, health.check(HealthCheckRequest.newBuilder().setService(service).build()).status, "a change made by the application is reported")
            assertEquals(Status.Code.NOT_FOUND, assertFailsWith<StatusRuntimeException> { health.check(HealthCheckRequest.newBuilder().setService("no.Such").build()) }.status.code)
        } finally { channel.shutdownNow(); server.close(); app.close() }
    }

    @Test fun `reflection describes the services and their proto files when it is switched on, and is absent otherwise`() {
        val app = Kest.create<GrpcModule>()
        val service = schema.services().single().type.toString()
        val off = app.grpc(0, schema)
        val offChannel = channel(off.port)
        try {
            assertEquals(Status.Code.UNIMPLEMENTED, assertFailsWith<StatusRuntimeException> { ask(offChannel, ServerReflectionRequest.newBuilder().setListServices("").build()) }.status.code, "reflection is opt-in")
        } finally { offChannel.shutdownNow(); off.close() }

        val on = app.grpc(0, schema, reflection = true)
        val channel = channel(on.port)
        try {
            val names = ask(channel, ServerReflectionRequest.newBuilder().setListServices("").build()).listServicesResponse.serviceList.map { it.name }
            assertTrue(service in names, "the Greeter service is listed: $names")
            assertTrue("grpc.health.v1.Health" in names, "the health service is listed too")

            val message = ask(channel, ServerReflectionRequest.newBuilder().setFileContainingSymbol("demo.HelloReply").build())
            val file = FileDescriptorProto.parseFrom(message.fileDescriptorResponse.getFileDescriptorProto(0))
            assertEquals("demo", file.`package`)
            assertTrue(file.messageTypeList.any { it.name == "HelloReply" }, "the message is described")

            val svc = ask(channel, ServerReflectionRequest.newBuilder().setFileContainingSymbol(service).build())
            val greeter = FileDescriptorProto.parseFrom(svc.fileDescriptorResponse.getFileDescriptorProto(0)).serviceList.single()
            val chat = greeter.methodList.single { it.name == "Chat" }
            assertTrue(chat.clientStreaming && chat.serverStreaming, "bidirectional streaming is described")
        } finally { channel.shutdownNow(); on.close(); app.close() }
    }

    /** One request on the reflection stream, and its answer. */
    private fun ask(channel: ManagedChannel, request: ServerReflectionRequest): ServerReflectionResponse {
        val answer = CompletableFuture<ServerReflectionResponse>()
        val requests = ServerReflectionGrpc.newStub(channel).serverReflectionInfo(object : StreamObserver<ServerReflectionResponse> {
            override fun onNext(value: ServerReflectionResponse) { answer.complete(value) }
            override fun onError(t: Throwable) { answer.completeExceptionally(t) }
            override fun onCompleted() { }
        })
        requests.onNext(request)
        try { return answer.get(10, TimeUnit.SECONDS) } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e } finally { requests.onCompleted() }
    }

    @Test fun `a kest name spreads calls over its hosts with round-robin, and follows changes to its hosts`() {
        val a = Kest.create<NodeAModule>(); val b = Kest.create<NodeBModule>()
        val nodeA = a.grpc(0, schema); val nodeB = b.grpc(0, schema)
        val client = GrpcClient.forTarget("kest:///greeter-hosts", schema, { a.get(Codec::class) })
        try {
            GrpcNames.update("greeter-hosts", "127.0.0.1:${nodeA.port}", "127.0.0.1:${nodeB.port}")
            // until both connections are ready, the calls go to whichever is up; then they alternate
            val warm = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (System.nanoTime() < warm) {
                val seen = (1..2).map { client.unary<HelloReply>("Greeter", "SayHello", HelloRequest("x")).message }.toSet()
                if (seen == setOf("A", "B")) break
            }
            val answers = (1..6).map { client.unary<HelloReply>("Greeter", "SayHello", HelloRequest("x")).message }
            assertEquals(3, answers.count { it == "A" }, "round-robin: each host gets half the calls: $answers")
            assertEquals(3, answers.count { it == "B" }, "round-robin: each host gets half the calls: $answers")

            GrpcNames.update("greeter-hosts", "127.0.0.1:${nodeB.port}")
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            var last: List<String> = emptyList()
            while (System.nanoTime() < deadline) {
                last = (1..3).map { client.unary<HelloReply>("Greeter", "SayHello", HelloRequest("x")).message }
                if (last.all { it == "B" }) break
                Thread.sleep(50)
            }
            assertEquals(listOf("B", "B", "B"), last, "after the host list changed, the calls reach the remaining host")
        } finally { client.close(); nodeA.close(); nodeB.close(); a.close(); b.close() }
    }

    @Test fun `a deadline set by the caller reaches the handlers it calls`() {
        val backendApp = Kest.create<BackendModule>(); val backend = backendApp.grpc(0, schema)
        val frontApp = Kest.create<FrontModule>(); val front = frontApp.grpc(0, schema)
        Upstream.client = GrpcClient("127.0.0.1", backend.port, schema) { backendApp.get(Codec::class) }
        val caller = GrpcClient("127.0.0.1", front.port, schema) { frontApp.get(Codec::class) }
        try {
            val seen = caller.unary<HelloReply>("Greeter", "SayHello", HelloRequest("quick"), timeout = Duration.ofSeconds(2)).message
            val left = seen.removePrefix("left=").toLong()
            assertTrue(left in 1..2000, "the backend saw the caller's 2 s deadline (not the 10 s default of its own call): $seen")
        } finally { caller.close(); front.close(); backend.close(); frontApp.close(); backendApp.close() }
    }

    @Test fun `when the caller gives up, the calls its handlers are making are cut short too`() {
        val backendApp = Kest.create<BackendModule>(); val backend = backendApp.grpc(0, schema)
        val frontApp = Kest.create<FrontModule>(); val front = frontApp.grpc(0, schema)
        Upstream.outcome = null
        Upstream.client = GrpcClient("127.0.0.1", backend.port, schema) { backendApp.get(Codec::class) }
        val caller = GrpcClient("127.0.0.1", front.port, schema) { frontApp.get(Codec::class) }
        try {
            // The caller's deadline is two seconds: long enough that the front has started its upstream call before it expires, so the
            // test does not depend on how fast the front starts under load.
            assertFailsWith<RpcException>("the caller's own deadline") {
                caller.unary<HelloReply>("Greeter", "SayHello", HelloRequest("slow"), timeout = Duration.ofSeconds(2))
            }
            val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (Upstream.outcome == null && System.nanoTime() < until) Thread.sleep(20)
            val outcome = Upstream.outcome
            // Cut short either by its own deadline (408), or, when the caller's cancellation reaches the front first, as CANCELLED (500).
            // Which one wins is a race, and both mean the call stopped early.
            assertTrue(outcome != null && (outcome.startsWith("status 408") || outcome.startsWith("status 500")) &&
                outcome.removeSuffix(" ms").substringAfter("after ").toLong() < 4000,
                "the upstream call ends at the caller's 2 s deadline, not after the backend's 6 s: $outcome")
        } finally { caller.close(); front.close(); backend.close(); frontApp.close(); backendApp.close() }
    }
}
