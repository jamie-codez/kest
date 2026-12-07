package parity

import io.kest.core.ConfigurableModule
import io.kest.core.Controller
import io.kest.core.DynamicModule
import io.kest.core.Inject
import io.kest.core.Injectable
import io.kest.core.Module
import io.kest.core.Scope
import io.kest.core.Token
import io.kest.http.Get
import io.kest.http.HttpContext
import io.kest.testing.Testing
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

// A request-scoped controller declared by a configured module. The application root also provides a value of the same token,
// so the application-wide scope could build the controller from the wrong registration. The route must use its own module's value.

@Injectable(scope = Scope.REQUEST)
class RqInfo(private val ctx: HttpContext) { val path: String get() = ctx.request.path }

@Controller("/rq")
class RqController(private val info: RqInfo, @Inject("rq.label") private val label: String) { @Get("/who") fun who() = "$label:${info.path}" }

@Module(controllers = [RqController::class], providers = [RqInfo::class]) object RqFeature : ConfigurableModule {
    override fun definition() = DynamicModule.create(RqFeature::class) { global = false; provide(Token<String>("rq.label")) { "module" } }
}

@Module(imports = [RqFeature::class], providers = [RqInfo::class, RqController::class]) class RqRoot

class RequestScopedControllerTest {
    @Test fun `a request-scoped controller is built from its own module, not from a same-named value of the application`() {
        val m = Testing.createModule<RqRoot> { provide(Token<String>("rq.label")) { "application" } }
        try {
            val s = m.startHttp()
            assertEquals("module:/rq/who", s.get("/rq/who").expectStatus(200).text)
        } finally { m.close() }
    }
}
