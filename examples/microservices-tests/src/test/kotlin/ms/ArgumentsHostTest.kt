package ms

import io.kest.core.Injectable
import io.kest.core.Kest
import io.kest.core.Scope
import io.kest.core.Module
import io.kest.http.*
import io.kest.json.jackson.JacksonJsonModule
import io.kest.microservices.*
import io.kest.validation.ValidationModule
import org.junit.jupiter.api.Test
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import java.util.concurrent.atomic.AtomicInteger

// NestJS `ArgumentsHost`: a guard and a filter that ask which transport the handler arrived on, and read its payload and context.

/** Refuses a message whose payload is "forbidden". The payload comes from `switchToRpc().getData()`, already decoded. */
@Injectable class TransportGuard : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        val host: ArgumentsHost = ctx
        if (host.getType() != "rpc") return false
        return host.switchToRpc().getData() != "forbidden"
    }
}

/** Answers an `IllegalArgumentException` with 422 and says which transport and handler it came from. */
@Injectable class TransportFilter : ExceptionFilter {
    override val catches = listOf(IllegalArgumentException::class)
    override suspend fun catch(exception: Throwable, ctx: ExecutionContext): HttpResponse {
        val where = "${ctx.getType()} ${exception.message} ${ctx.handler}"
        return HttpResponse(422, body = where.toByteArray())
    }
}

object MessageGuardBuilds { val built = AtomicInteger() }

/** A request-scoped guard on a message handler: built once per message, from that message's scope. */
@Injectable(scope = Scope.REQUEST) class PerMessageGuard : Guard {
    init { MessageGuardBuilds.built.incrementAndGet() }
    override suspend fun canActivate(ctx: ExecutionContext): Boolean = true
}

@Handler @UseGuards(TransportGuard::class, PerMessageGuard::class)
class HostService {
    @UseFilters(TransportFilter::class)
    @MessagePattern("host.check") fun check(name: String): String = if (name == "bad") throw IllegalArgumentException("bad name") else "ok $name"
}

@Module(imports = [JacksonJsonModule::class, ValidationModule::class], providers = [TransportGuard::class, TransportFilter::class, PerMessageGuard::class, HostService::class])
class HostModule

class ArgumentsHostTest {
    @Test fun `guards and filters ask the transport through ArgumentsHost, and read the payload from switchToRpc`() {
        val app = Kest.create<HostModule>()
        val tcp = TcpServer(0, "127.0.0.1")
        val running = app.microservice(tcp) { }
        val client = ClientProxy(TcpClient("127.0.0.1", tcp.boundPort), { app.get(Codec::class) }, Duration.ofSeconds(5))
        try {
            val builds = MessageGuardBuilds.built.get()
            assertEquals("ok ann", client.send<String>("host.check", "ann"), "the guard lets an ordinary payload through")
            assertEquals("ok ann", client.send<String>("host.check", "ann"))
            assertEquals(builds + 2, MessageGuardBuilds.built.get(), "a request-scoped guard is built for each message")
            assertEquals(403, assertFailsWith<RpcException> { client.send<String>("host.check", "forbidden") }.status,
                "the guard reads the decoded payload from switchToRpc().getData()")
            val bad = assertFailsWith<RpcException> { client.send<String>("host.check", "bad") }
            assertEquals(422, bad.status, "the filter answers the exception")
            assertTrue(bad.message.orEmpty().startsWith("rpc bad name check"), "the filter saw getType() == rpc and the handler method name ${bad.message}")
        } finally { client.close(); running.close(); app.close() }
    }
}
