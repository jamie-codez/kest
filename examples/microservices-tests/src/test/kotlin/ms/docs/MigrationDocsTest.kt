package ms.docs

import io.kest.core.Controller
import io.kest.core.Injectable
import io.kest.core.Module
import io.kest.http.CallHandler
import io.kest.http.ExecutionContext
import io.kest.http.Get
import io.kest.http.Guard
import io.kest.http.Interceptor
import io.kest.http.NotFoundException
import io.kest.http.PathParam
import io.kest.http.Post
import io.kest.http.UseGuards
import io.kest.http.UseInterceptors
import io.kest.http.UsePipes
import io.kest.http.Body
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.Testing
import io.kest.validation.Min
import io.kest.validation.NotBlank
import io.kest.validation.ValidationModule
import io.kest.validation.ValidationPipe
import org.junit.jupiter.api.Test
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertEquals

// The migrating-from-Fastify examples in website/content/reference/migrating-from-fastify.mdx, run as a test.

data class DocNewOrder(@NotBlank val sku: String, @Min(1) val quantity: Int)

// Fastify's decorate('orders', ...) becomes a provider injected through the constructor.
@Injectable
class DocOrders {
    private val placed = ConcurrentHashMap<String, DocNewOrder>()
    fun place(order: DocNewOrder): String { placed[order.sku] = order; return "placed ${order.sku}" }
    fun find(sku: String): String = if (placed.containsKey(sku)) "found $sku" else throw NotFoundException("no order for $sku")
}

// Fastify's onRequest / preHandler hook that checks a key becomes a guard.
@Injectable
class DocApiKeyGuard : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean = ctx.request.header("x-api-key") == "secret"
}

// Fastify's onSend / onResponse hook becomes an interceptor around the handler.
@Injectable
class DocTiming : Interceptor {
    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? = next.handle()
}

// Fastify's schema on the route becomes constraint annotations on the request class, checked by ValidationPipe.
@Controller("/orders")
@UseGuards(DocApiKeyGuard::class)
class DocOrdersController(private val orders: DocOrders) {
    @UseInterceptors(DocTiming::class)
    @UsePipes(ValidationPipe::class)
    @Post fun place(@Body input: DocNewOrder): String = orders.place(input)

    @Get("/{sku}") fun find(@PathParam("sku") sku: String): String = orders.find(sku)
}

@Module(imports = [JacksonJsonModule::class, ValidationModule::class], providers = [DocOrders::class, DocApiKeyGuard::class, DocTiming::class], controllers = [DocOrdersController::class])
class DocMigrationApp

class MigrationDocsTest {
    @Test fun `guards, interceptors, validation and not-found errors behave like the Fastify hooks they replace`() {
        Testing.createModule<DocMigrationApp>().use { m ->
            val s = m.startHttp(NettyHttpAdapter(0)) { }
            val body = """{"sku":"A1","quantity":2}"""
            assertEquals(403, s.post("/orders", body).status, "no key, no entry (the guard refuses)")
            val key = mapOf("x-api-key" to "secret")
            s.post("/orders", body, key).expectStatus(201).expectBodyContains("placed A1")
            assertEquals(400, s.post("/orders", """{"sku":"","quantity":0}""", key).status, "constraints are checked")
            s.get("/orders/A1", key).expectBodyContains("found A1")
            assertEquals(404, s.get("/orders/missing", key).status)
        }
    }
}
