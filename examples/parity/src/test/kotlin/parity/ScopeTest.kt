package parity

import io.kest.core.Controller
import io.kest.core.Inject
import io.kest.core.Injectable
import io.kest.core.Module
import io.kest.core.Scope
import io.kest.core.Token
import io.kest.http.Get
import io.kest.http.HttpContext
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.Testing
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** One instance per request; closed when the request ends. It can ask for the HttpContext. */
@Injectable(scope = Scope.REQUEST)
class RequestInfo(private val ctx: HttpContext) : AutoCloseable {
    companion object { val created = AtomicInteger(); val closed = AtomicInteger() }
    val id = created.incrementAndGet()
    val path: String get() = ctx.request.path
    override fun close() { closed.incrementAndGet() }
}

/** A singleton by declaration, but it needs a request-scoped provider, so it becomes request-scoped too. */
@Injectable
class AuditService(val info: RequestInfo)

@Injectable
class Settings(@Inject("app.name") val name: String, @Inject("app.retries") val retries: Int)

@Controller("/scope")
class ScopeController(private val audit: AuditService, private val info: RequestInfo, private val settings: Settings) {
    @Get("/who") fun who() = mapOf("same" to (audit.info === info), "id" to info.id, "path" to info.path)
    @Get("/settings") fun settings() = "${settings.name}:${settings.retries}"
}

@Controller("/plain")
class PlainController(private val settings: Settings) {
    companion object { val instances = AtomicInteger() }
    init { instances.incrementAndGet() }
    @Get fun name() = settings.name
}

@Module(imports = [JacksonJsonModule::class], providers = [RequestInfo::class, AuditService::class, Settings::class], controllers = [ScopeController::class, PlainController::class])
class ScopeModule

class ScopeTest {
    @Test fun `tokens inject non-class values and request scope gives each request its own, shared instances`() {
        val m = Testing.createModule<ScopeModule> {
            provide(Token<String>("app.name")) { "Kest" }
            provide(Token<Int>("app.retries")) { 3 }
        }
        val s = m.startHttp()
        try {
            assertEquals("Kest:3", s.get("/scope/settings").expectStatus(200).text, "@Inject(\"...\") resolves a Token provider")

            val a = s.get("/scope/who").expectStatus(200).text; val b = s.get("/scope/who").expectStatus(200).text
            assertTrue("\"same\":true" in a, "the controller and the service it uses share ONE instance within a request: $a")
            assertTrue("\"path\":\"/scope/who\"" in a, "a request-scoped provider can read the request: $a")
            val idA = Regex("\"id\":(\\d+)").find(a)!!.groupValues[1]; val idB = Regex("\"id\":(\\d+)").find(b)!!.groupValues[1]
            assertNotEquals(idA, idB, "each request gets a new instance")

            repeat(3) { assertEquals("Kest", s.get("/plain").text) }
            assertEquals(1, PlainController.instances.get(), "controllers that need no request-scoped provider stay singletons")
            assertTrue(RequestInfo.closed.get() >= 2, "request-scoped AutoCloseable providers are closed when the request ends (closed=${RequestInfo.closed.get()})")
        } finally { m.close() }
    }
}
