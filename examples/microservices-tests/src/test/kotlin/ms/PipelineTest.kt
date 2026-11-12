package ms

import io.kest.core.Injectable
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.*
import io.kest.json.jackson.JacksonJsonModule
import io.kest.microservices.*
import io.kest.validation.NotBlank
import io.kest.validation.Size
import io.kest.validation.ValidationModule
import io.kest.validation.ValidationPipe
import org.junit.jupiter.api.Test
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RegisterDto(@NotBlank val name: String = "", @Size(min = 3) val code: String = "")
class Denied : RuntimeException("denied")

/** Authenticates from a message header, exactly like an HTTP guard would from a request header. */
@Injectable class TokenGuard : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        val token = ctx.request.header("x-token") ?: throw UnauthorizedException("token required")
        ctx.principal = SimplePrincipal(token, if (token == "admin-token") setOf("ADMIN") else setOf("USER"))
        return true
    }
}

@Injectable class Bang : Interceptor {
    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? = (next.handle() as String) + "!"
}

@Injectable class DeniedFilter : ExceptionFilter {
    override val catches = listOf(Denied::class)
    override suspend fun catch(exception: Throwable, ctx: ExecutionContext) = HttpResponse(403, body = "custom: ${exception.message} in ${ctx.handler}".toByteArray())
}

@Injectable @UseGuards(TokenGuard::class)
class SecureService {
    @MessagePattern("secure.hello") fun hello(name: String) = "hi $name"
    @Role("ADMIN") @MessagePattern("secure.admin") fun admin() = "admin ok"
    @UseInterceptors(Bang::class) @MessagePattern("secure.loud") fun loud(name: String) = name.uppercase()
    @UseFilters(DeniedFilter::class) @MessagePattern("secure.denied") fun denied(): String = throw Denied()
    @MessagePattern("secure.register") fun register(dto: RegisterDto) = "registered ${dto.name}"
}

@Module(imports = [JacksonJsonModule::class, ValidationModule::class], providers = [TokenGuard::class, Bang::class, DeniedFilter::class, SecureService::class])
class SecureModule

class PipelineTest {
    @Test fun `guards, roles, interceptors, filters and validation pipes run around microservice handlers`() {
        val app = Kest.create<SecureModule>()
        val tcp = TcpServer(0, "127.0.0.1")
        val running = app.microservice(tcp) { usePipes(ValidationPipe::class) }
        val client = ClientProxy(TcpClient("127.0.0.1", tcp.boundPort), { app.get(Codec::class) }, Duration.ofSeconds(5))
        try {
            fun user(extra: Map<String, String> = mapOf("x-token" to "user-token")) = extra
            assertEquals(401, assertFailsWith<RpcException> { client.send<String>("secure.hello", "bob") }.status, "no token: the guard refuses")
            assertEquals("hi bob", client.send<String>("secure.hello", "bob", headers = user()), "the header reaches the guard")

            assertEquals(403, assertFailsWith<RpcException> { client.send<String>("secure.admin", headers = user()) }.status, "@Role(ADMIN) with a USER principal")
            assertEquals("admin ok", client.send<String>("secure.admin", headers = mapOf("x-token" to "admin-token")))

            client.headers["x-token"] = "user-token"          // default headers, like a bearer token on a client
            assertEquals("ALICE!", client.send<String>("secure.loud", "alice"), "the interceptor wraps the result")
            val denied = assertFailsWith<RpcException> { client.send<String>("secure.denied") }
            assertEquals(403, denied.status); assertEquals("custom: denied in denied", denied.message, "the exception filter sees the handler")

            assertEquals(400, assertFailsWith<RpcException> { client.send<String>("secure.register", RegisterDto("", "x")) }.status, "ValidationPipe rejects a bad payload")
            assertEquals("registered Zed", client.send<String>("secure.register", RegisterDto("Zed", "abcd")))
        } finally { client.close(); running.close(); app.close() }
    }
}
