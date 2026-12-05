package plat

import io.kest.core.*
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.*
import org.junit.jupiter.api.Test
import kotlin.test.*

class OrderNotFound(val id: String) : RuntimeException("no order $id")
class OutOfStock(val sku: String) : RuntimeException("out of stock: $sku")
class Teapot : RuntimeException("short and stout")

@ControllerAdvice
class ApiErrors {
    @ExceptionHandler(OrderNotFound::class) @ResponseStatus(404)
    fun notFound(e: OrderNotFound) = mapOf("error" to "order_not_found", "id" to e.id)

    @ExceptionHandler fun stock(e: OutOfStock, request: HttpRequest) = HttpResponse(409, mapOf("content-type" to "text/plain", "x-path" to request.path), "gone: ${e.sku}".toByteArray())

    @ExceptionHandler(Teapot::class) @ResponseStatus(418) fun teapot() = mapOf("error" to "teapot")

    @ExceptionHandler fun invalid(e: IllegalArgumentException) = mapOf("error" to "bad_argument", "message" to e.message)      // status of the exception: 500 unless it is an HttpException

    @ExceptionHandler fun http(e: HttpException) = mapOf("error" to "http", "status" to e.status, "message" to e.message)

    @ExceptionHandler @ResponseStatus(500) fun fallback(e: Exception) = mapOf("error" to "internal", "type" to e.javaClass.simpleName)
}

@Controller("/shop")
class ShopController {
    @Get("/orders/{id}") fun order(@PathParam id: String): String = if (id == "9") throw OrderNotFound(id) else "order $id"
    @Get("/stock/{sku}") fun stock(@PathParam sku: String): String = throw OutOfStock(sku)
    @Get("/tea") fun tea(): String = throw Teapot()
    @Get("/arg") fun arg(): String = throw IllegalArgumentException("nope")
    @Get("/forbidden") fun forbidden(): String = throw ForbiddenException("not yours")
    @Get("/boom") fun boom(): String = throw IllegalStateException("kaput")
}

@Module(imports = [JacksonJsonModule::class], providers = [ApiErrors::class], controllers = [ShopController::class]) class AdviceApp

class AdviceTest {
    @Test fun `a controller advice turns exceptions from any controller into responses`() {
        val m = Testing.createModule<AdviceApp>(); val s = m.startHttp(NettyHttpAdapter(0))
        try {
            assertEquals("order 1", s.get("/shop/orders/1").text)
            val nf = s.get("/shop/orders/9"); assertEquals(404, nf.status); assertContains(nf.text, "order_not_found"); assertContains(nf.text, "\"id\":\"9\"")
            val st = s.get("/shop/stock/A1"); assertEquals(409, st.status); assertEquals("gone: A1", st.text); assertEquals("/shop/stock/A1", st.header("x-path"), "a handler can take the request and return a whole response")
            assertEquals(418, s.get("/shop/tea").status)
            val arg = s.get("/shop/arg"); assertEquals(500, arg.status); assertContains(arg.text, "bad_argument")
            val f = s.get("/shop/forbidden"); assertEquals(403, f.status, "an HttpException keeps its own status"); assertContains(f.text, "\"error\":\"http\"")
            val b = s.get("/shop/boom"); assertEquals(500, b.status); assertContains(b.text, "IllegalStateException"); assertTrue("\"error\":\"internal\"" in b.text, "the most general handler catches the rest")
            val missing = s.get("/shop/nothing-here"); assertEquals(404, missing.status); assertTrue("\"error\":\"http\"" in missing.text, "even the framework's own 404 goes through the advice")
        } finally { m.close() }
    }
}

// ================================================================ exception filters with @Catch
class PaymentFailed(val code: String) : RuntimeException("payment failed")
class Overdrawn : RuntimeException("overdrawn")

@Catch(PaymentFailed::class)
class PaymentFilter : ExceptionFilter {
    override suspend fun catch(exception: Throwable, ctx: ExecutionContext) =
        HttpResponse(402, mapOf("content-type" to "application/json"), """{"error":"payment","code":"${(exception as PaymentFailed).code}"}""".toByteArray())
}

/** Declines (returns null) so the next filter gets a turn. */
@Catch(IllegalStateException::class)
class DecliningFilter : ExceptionFilter { override suspend fun catch(exception: Throwable, ctx: ExecutionContext): HttpResponse? = null }

@Catch(IllegalStateException::class, global = true)
class StateFilter : ExceptionFilter {
    override suspend fun catch(exception: Throwable, ctx: ExecutionContext) = HttpResponse(409, mapOf("content-type" to "application/json"), """{"error":"state","message":"${exception.message}"}""".toByteArray())
}

/** No @Catch types and global: sees everything the more specific filters left alone. */
@Catch(global = true)
class LastResort : ExceptionFilter {
    override suspend fun catch(exception: Throwable, ctx: ExecutionContext) = if (exception is Overdrawn) HttpResponse(422, mapOf("content-type" to "application/json"), """{"error":"overdrawn"}""".toByteArray()) else null
}

@Controller("/filters")
class FilterController {
    @Get("/pay") @UseFilters(PaymentFilter::class) fun pay(): String = throw PaymentFailed("E1")
    @Get("/pay-unfiltered") fun payUnfiltered(): String = throw PaymentFailed("E2")
    @Get("/state") fun state(): String = throw IllegalStateException("bad state")
    @Get("/decline") @UseFilters(DecliningFilter::class) fun decline(): String = throw IllegalStateException("declined then caught globally")
    @Get("/overdrawn") fun overdrawn(): String = throw Overdrawn()
    @Get("/forbidden") fun forbidden(): String = throw ForbiddenException("not yours")
}

@Module(imports = [JacksonJsonModule::class], providers = [PaymentFilter::class, DecliningFilter::class, StateFilter::class, LastResort::class], controllers = [FilterController::class]) class FilterApp

class CatchFilterTest {
    @Test fun `@Catch names what a filter handles, route filters run first, global ones are picked up without registration, a filter can decline`() {
        val m = Testing.createModule<FilterApp>(); val s = m.startHttp(NettyHttpAdapter(0))
        try {
            val pay = s.get("/filters/pay"); assertEquals(402, pay.status); assertTrue("\"code\":\"E1\"" in pay.text, "the filter on the route")
            assertEquals(500, s.get("/filters/pay-unfiltered").status, "PaymentFilter is not global, so another route's exception is not touched by it")
            val st = s.get("/filters/state"); assertEquals(409, st.status); assertTrue("\"error\":\"state\"" in st.text, "@Catch(global = true) with no registration")
            val dec = s.get("/filters/decline"); assertEquals(409, dec.status, "the route filter declined (null), the global one answered"); assertTrue("declined then caught globally" in dec.text)
            assertEquals(422, s.get("/filters/overdrawn").status, "a global filter with no types sees everything")
            assertEquals(403, s.get("/filters/forbidden").status, "a filter that returns null leaves the default handling alone")
            assertEquals(404, s.get("/filters/nowhere").status)
        } finally { m.close() }
    }
}

// ================================================================ request timeout
@Controller("/t")
class TimeoutController {
    @Get("/slow") fun slow(): String { Thread.sleep(3000); return "late" }
    @Get("/fast") fun fast() = "quick"
}
@Module(imports = [JacksonJsonModule::class], controllers = [TimeoutController::class]) class TimeoutApp

class TimeoutTest {
    @Test fun `a slow handler is answered with 408, fast ones are untouched, and requests do not leave threads behind`() {
        val m = Testing.createModule<TimeoutApp>(); val s = m.startHttp(NettyHttpAdapter(0)) { useInterceptors(TimeoutInterceptor(300)) }
        try {
            val t0 = System.nanoTime(); val slow = s.get("/t/slow"); val ms = (System.nanoTime() - t0) / 1_000_000
            assertEquals(408, slow.status); assertTrue(ms < 2500, "answered after the limit, not after the handler: $ms ms")
            val before = Thread.getAllStackTraces().keys.count { it.name == "kest-timeout" }
            repeat(300) { assertEquals("quick", s.get("/t/fast").text) }
            val after = Thread.getAllStackTraces().keys.count { it.name == "kest-timeout" }
            assertTrue(after <= 1 && after - before <= 1, "one shared timer thread, not one per request: $before -> $after")
        } finally { m.close() }
    }
}
