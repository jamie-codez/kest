package ms

import io.kest.core.Kest
import io.kest.http.Codec
import io.kest.microservices.grpc.*
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.assertEquals

/** A typed stub: the Greeter service as a Kotlin interface, with no generated code. */
interface GreeterStub {
    fun sayHello(req: HelloRequest): HelloReply          // unary
    fun count(req: CountRequest): Sequence<Num>          // server stream
    fun sum(numbers: Iterable<Num>): Num                 // client stream
}

class GrpcStubTest {
    private val proto = File("src/test/resources/proto/greeter.proto").absolutePath

    @Test fun `a typed stub calls unary, server-stream and client-stream methods by name`() {
        val app = Kest.create<GrpcModule>()
        val schema = ProtoSchema.load(proto)
        val server = app.grpc(0, schema)
        val client = GrpcClient("localhost", server.port, schema) { app.get(Codec::class) }
        try {
            val greeter = client.stub<GreeterStub>("Greeter")
            assertEquals("Hello Ann x2 [] trace=null", greeter.sayHello(HelloRequest("Ann", 2, emptyList(), Level.LOW)).message)
            assertEquals(listOf(1, 2, 3), greeter.count(CountRequest(3)).map { it.value }.toList(), "a server stream is a Sequence")
            assertEquals(6, greeter.sum(listOf(Num(1), Num(2), Num(3))).value, "a client stream takes an Iterable")
        } finally { client.close(); server.close(); app.close() }
    }
}
