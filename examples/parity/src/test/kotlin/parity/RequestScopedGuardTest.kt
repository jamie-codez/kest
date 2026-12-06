package parity

import io.kest.core.Controller
import io.kest.core.Injectable
import io.kest.core.Module
import io.kest.core.Scope
import io.kest.http.*
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.Testing
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals

// NestJS request-scoped guards, interceptors and filters: `@Injectable({ scope: Scope.REQUEST })` on a class given to @UseGuards,
// @UseInterceptors or @UseFilters is built for every request, and the one built for a request sees that request.

object PerRequestCounts {
    val guardsBuilt = AtomicInteger()
    val interceptorsBuilt = AtomicInteger()
    val singletonGuardsBuilt = AtomicInteger()
}

/** A new guard for each request; it gets the request it checks from the request scope. */
@Injectable(scope = Scope.REQUEST)
class PerRequestGuard(private val request: HttpRequest) : Guard {
    init { PerRequestCounts.guardsBuilt.incrementAndGet() }
    override suspend fun canActivate(ctx: ExecutionContext): Boolean = request.path.startsWith("/scoped")
}

/** A singleton guard, for comparison: built once. */
@Injectable
class SingletonGuard : Guard {
    init { PerRequestCounts.singletonGuardsBuilt.incrementAndGet() }
    override suspend fun canActivate(ctx: ExecutionContext): Boolean = true
}

/** A request-scoped interceptor that stamps the response with its own build number. */
@Injectable(scope = Scope.REQUEST)
class StampInterceptor : Interceptor {
    private val number = PerRequestCounts.interceptorsBuilt.incrementAndGet()
    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? = "${next.handle()}#$number"
}

@Controller("/scoped")
class ScopedGuardController {
    @UseGuards(PerRequestGuard::class, SingletonGuard::class)
    @UseInterceptors(StampInterceptor::class)
    @Get("/ping") fun ping(): String = "pong"
}

@Module(imports = [JacksonJsonModule::class], providers = [PerRequestGuard::class, SingletonGuard::class, StampInterceptor::class], controllers = [ScopedGuardController::class])
class ScopedGuardModule

class RequestScopedGuardTest {
    @Test fun `request-scoped guards and interceptors are built per request, singletons once`() {
        PerRequestCounts.guardsBuilt.set(0); PerRequestCounts.interceptorsBuilt.set(0); PerRequestCounts.singletonGuardsBuilt.set(0)
        Testing.createModule<ScopedGuardModule> { }.use { m ->
            val s = m.startHttp(io.kest.http.netty.NettyHttpAdapter(0)) { }
            assertEquals("pong#1", s.get("/scoped/ping").text, "the interceptor is built for this request")
            assertEquals("pong#2", s.get("/scoped/ping").text, "and a new one for the next request")
            assertEquals(2, PerRequestCounts.guardsBuilt.get(), "one request-scoped guard per request")
            assertEquals(2, PerRequestCounts.interceptorsBuilt.get(), "one request-scoped interceptor per request")
            assertEquals(1, PerRequestCounts.singletonGuardsBuilt.get(), "a singleton guard is built once, at start-up")
        }
    }
}
