package parity

import com.fasterxml.jackson.databind.ObjectMapper
import io.kest.apidocs.ApiBody
import io.kest.apidocs.ApiOperation
import io.kest.apidocs.ApiProperty
import io.kest.apidocs.ApiResponse
import io.kest.apidocs.ApiTag
import io.kest.apidocs.useDocs
import io.kest.core.*
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.Testing
import io.kest.validation.NotBlank
import io.kest.validation.ValidationModule
import io.kest.validation.ValidationPipe
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// The NestJS chapters on middleware, exception filters, pipes, guards, interceptors, custom decorators, async providers and
// dynamic modules, each as runnable checks, plus the decorators that document operations (OpenAPI).

// ======================================================================= middleware (NestModule.configure)

@Injectable class NestTagMiddleware : Middleware {
    override suspend fun handle(request: HttpRequest, next: suspend (HttpRequest) -> HttpResponse): HttpResponse = next(request).withHeader("x-tag", "on")
}

@Injectable class NestAllMiddleware : Middleware {
    override suspend fun handle(request: HttpRequest, next: suspend (HttpRequest) -> HttpResponse): HttpResponse = next(request).withHeader("x-all", "yes")
}

@Controller("/cats") class NestCatsController {
    @Get fun list(): String = "cats"
    @Get("/secret") fun secret(): String = "hidden"
    @Get("/{id}") fun one(@PathParam("id") id: String): String = "cat $id"
}

@Controller("/dogs") class NestDogsController {
    @Get fun list(): String = "dogs"
    @Post fun create(): String = "dog created"
}

@Controller("/files") class NestFilesController {
    @Get fun index(): String = "files"
    @Get("/{name}") fun one(@PathParam("name") name: String): String = name
}

@Controller("/health") class NestHealthController { @Get fun ok(): String = "ok" }

@Module(
    providers = [NestTagMiddleware::class, NestAllMiddleware::class],
    controllers = [NestCatsController::class, NestDogsController::class, NestFilesController::class, NestHealthController::class],
)
class NestMiddlewareApp : NestModule {
    override fun configure(consumer: MiddlewareConsumer) {
        // every route of a controller class; one route excluded by path
        consumer.apply(NestTagMiddleware::class).exclude("cats/secret").forRoutes(NestCatsController::class)
        // one method of a path, by RouteInfo
        consumer.apply(NestTagMiddleware::class).forRoutes(RouteInfo("dogs", HttpMethod.POST))
        // a function is middleware too, and a plain path matches only itself
        consumer.apply(Middleware { request, next -> next(request).withHeader("x-fn", "yes") }).forRoutes("dogs")
        // the optional wildcard: the files route itself, and anything below it (the slash sits inside the optional part)
        consumer.apply(Middleware { request, next -> next(request).withHeader("x-wild", "yes") }).forRoutes("files{/*splat}")
        // every route, minus health (paths written without the global prefix)
        consumer.apply(NestAllMiddleware::class).exclude("health").forRoutes("{*splat}")
    }
}

// ======================================================================= exception filters and HttpException options

@Controller("/errors") class NestErrorsController {
    @Get("/coded") fun coded(): String = throw BadRequestException("Password is too weak", errorCode = "WEAK_PASSWORD")
    @Get("/custom") fun custom(): String = throw HttpException.withBody(mapOf("status" to 403, "error" to "This is a custom message"), 403, cause = IllegalStateException("inner"))
    @Get("/described") fun described(): String = throw BadRequestException("Bad input", description = "Some error description")
    @Get("/teapot") fun teapot(): String = throw ImATeapotException()
    @Get("/plain") fun plain(): String = throw HttpException(422, "Unprocessable", errorCode = "BAD_SKU")
}

@Module(imports = [JacksonJsonModule::class], controllers = [NestErrorsController::class])
class NestErrorsApp

// ======================================================================= pipes bound to parameters

enum class NestColor { RED, GREEN }

@Controller("/parse") class NestParseController {
    @Get("/int/{id}") fun int(@PathParam("id", ParseIntPipe::class) id: Int): String = "int ${id + 1}"
    @Get("/float") fun float(@QueryParam("v", ParseFloatPipe::class) v: Double): String = "float $v"
    @Get("/flag") fun flag(@QueryParam("on", ParseBoolPipe::class) on: Boolean): String = "flag $on"
    @Get("/uuid/{id}") fun uuid(@PathParam("id", ParseUUIDPipe::class) id: UUID): String = "uuid $id"
    @Get("/color") fun color(@QueryParam("c", ParseEnumPipe::class) c: NestColor): String = "color ${c.name}"
    @Get("/list") fun list(@QueryParam("ids", ParseArrayPipe::class) ids: List<Int>): String = "list ${ids.sum()}"
    @Get("/day") fun day(@QueryParam("d", ParseDatePipe::class) d: LocalDate): String = "day $d"
    @Get("/optional") fun optional(@QueryParam("n", ParseIntPipe::class, defaultValue = "7") n: Int): String = "n $n"
}

@Module(imports = [JacksonJsonModule::class], controllers = [NestParseController::class])
class NestParseApp

// ======================================================================= custom decorators and validateCustomDecorators

data class NestNamed(@NotBlank val name: String)

@ParamDecorator(NestNameResolver::class) @Target(AnnotationTarget.VALUE_PARAMETER) @Retention(AnnotationRetention.RUNTIME)
annotation class NestCurrentName

class NestNameResolver : ParamResolver<NestCurrentName> {
    override fun resolve(annotation: NestCurrentName, ctx: HttpContext): Any? = NestNamed("")
}

@Controller("/who") class NestWhoController {
    @Get fun who(@NestCurrentName me: NestNamed): String = "hello [${me.name}]"
}

@Module(imports = [JacksonJsonModule::class], controllers = [NestWhoController::class])
class NestWhoApp

// ======================================================================= app-wide guards, interceptors and pipes; Reflector

@AppGuard @Injectable class NestKeyGuard : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean = ctx.request.header("x-key") == "k"
}

@AppInterceptor @Injectable class NestWrapInterceptor : Interceptor {
    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? = "wrapped(${next.handle()})"
}

@AppPipe @Injectable class NestTrimPipe : Pipe {
    override fun transform(value: Any?, meta: ArgumentMetadata): Any? = if (value is String && meta.kind == ParamKind.QUERY) value.trim() else value
}

@Metadata annotation class NestTier(val value: String)

@Injectable class NestTierGuard : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        val tier = Reflector.getAllAndOverride<NestTier>(ctx)?.value ?: return true
        return ctx.request.header("x-tier") == tier
    }
}

@Controller("/global") class NestGlobalController {
    @Get("/echo") fun echo(@QueryParam("q") q: String): String = "[$q]"
    @Get("/ping") fun ping(): String = "pong"
}

@Controller("/tiers") @UseGuards(NestTierGuard::class) class NestTierController {
    @NestTier("gold") @Get("/gold") fun gold(): String = "gold"
    @Get("/open") fun open(): String = "open"
}

@Module(
    imports = [JacksonJsonModule::class],
    providers = [NestKeyGuard::class, NestWrapInterceptor::class, NestTrimPipe::class, NestTierGuard::class],
    controllers = [NestGlobalController::class, NestTierController::class],
)
class NestGlobalApp

// ======================================================================= dynamic modules and async providers

// supplied at start-up by the configurable module below, so the processor takes them as given
@io.kest.core.Provided class NestGreeting(val text: String)
@io.kest.core.Provided class NestAsyncValue(val text: String)

@Injectable class NestGreeter(private val greeting: NestGreeting, private val async: NestAsyncValue) {
    fun greet(): String = "${greeting.text} / ${async.text}"
}

@Controller("/dyn") class NestDynController(private val greeter: NestGreeter) {
    @Get fun greet(): String = greeter.greet()
}

/** Named in `@Module(imports = [...])`: its definition is the configured module. */
@Module object NestConfigured : ConfigurableModule {
    override fun definition(): DynamicModule = DynamicModule.create(NestConfigured::class) {
        provide(NestGreeting::class, NestGreeting("hello from config"))
        provideAsync(NestAsyncValue::class) { NestAsyncValue("async ready") }
    }
}

@Module(imports = [JacksonJsonModule::class, NestConfigured::class], providers = [NestGreeter::class], controllers = [NestDynController::class])
class NestDynApp

// ======================================================================= OpenAPI: body and response types, operation responses, security

data class NestUser(@ApiProperty("Full name") @NotBlank val name: String, @ApiProperty("Contact address") val email: String, val phone: String?)
data class NestProblem(val statusCode: Int, val message: String)

@Controller("/users") @ApiTag("Users", "Accounts.") @io.kest.http.Authenticated
class NestUsersController {
    /** Looks a user up. */
    @Get("/{id}") fun one(@PathParam id: String): NestUser = NestUser("ann", "ann@acme.test", null)

    @ApiOperation(
        summary = "Create a user",
        body = ApiBody("The user to create", type = NestUser::class),
        responses = [ApiResponse(409, "Already registered", NestProblem::class)],
    )
    @ApiResponse(422, "Invalid email", NestProblem::class)
    @Post fun create(@Body body: Map<String, String>): NestUser = NestUser("bo", "bo@acme.test", null)

    @io.kest.security.Public @Get("/health") fun health(): String = "ok"
}

@Module(imports = [JacksonJsonModule::class, ValidationModule::class], controllers = [NestUsersController::class])
class NestDocsApp

class NestDocsParityTest {

    @Test fun `NestModule middleware binds to a controller, a method, a function and a wildcard, and exclude leaves routes out`() {
        Testing.createModule<NestMiddlewareApp>().use { m ->
            val s = m.startHttp(NettyHttpAdapter(0)) { }
            val cats = s.get("/cats")
            assertEquals("cats", cats.text)
            assertEquals("on", cats.header("x-tag"), "forRoutes(CatsController) reaches the controller's routes")
            assertEquals("on", s.get("/cats/1").header("x-tag"))
            assertNull(s.get("/cats/secret").header("x-tag"), "exclude(\"cats/secret\") leaves that route out")
            assertEquals("hidden", s.get("/cats/secret").text)
            assertNull(s.get("/dogs").header("x-tag"), "forRoutes(CatsController) does not reach DogsController")
            val created = s.post("/dogs", "")
            assertEquals(201, created.status)
            assertEquals("on", created.header("x-tag"), "RouteInfo(\"dogs\", POST) binds that method")
            assertNull(s.get("/dogs").header("x-tag"), "the GET of the same path is not bound")
            assertEquals("yes", s.get("/dogs").header("x-fn"), "a function is middleware too, bound to the plain path")
            assertEquals("yes", s.get("/files").header("x-wild"), "files{/*splat} matches the files route itself")
            assertEquals("x", s.get("/files/x").text)
            assertEquals("yes", s.get("/files/x").header("x-wild"))
            val deep = s.get("/files/a/b")
            assertEquals(404, deep.status, "no route for two segments")
            assertEquals("yes", deep.header("x-wild"), "the wildcard reaches any depth, even on a 404")
        }
    }

    @Test fun `middleware paths are written without the global prefix, and an exclude keeps its path out of the prefix`() {
        Testing.createModule<NestMiddlewareApp>().use { m ->
            val s = m.startHttp(NettyHttpAdapter(0)) { setGlobalPrefix("api", exclude = listOf("/health")) }
            assertEquals("cats", s.get("/api/cats").text)
            assertEquals("yes", s.get("/api/cats").header("x-all"), "forRoutes(\"{*splat}\") reaches the prefixed route")
            assertEquals("ok", s.get("/health").text, "health is served without the prefix")
            assertNull(s.get("/health").header("x-all"), "exclude(\"health\") matches the unprefixed path")
        }
    }

    @Test fun `HttpException carries an errorCode, a description and a whole body, and the cause stays out of the response`() {
        Testing.createModule<NestErrorsApp>().use { m ->
            val s = m.startHttp(NettyHttpAdapter(0)) { }
            val coded = s.get("/errors/coded")
            assertEquals(400, coded.status)
            assertEquals("""{"statusCode":400,"message":"Password is too weak","error":"Bad Request","errorCode":"WEAK_PASSWORD"}""", coded.text)
            val custom = s.get("/errors/custom")
            assertEquals(403, custom.status)
            assertEquals("""{"status":403,"error":"This is a custom message"}""", custom.text, "a whole body replaces the default one; the cause is not sent")
            assertEquals("""{"statusCode":400,"message":"Bad input","error":"Some error description"}""", s.get("/errors/described").text, "description is the error field")
            assertEquals(418, s.get("/errors/teapot").status)
            assertEquals("""{"statusCode":422,"message":"Unprocessable","error":"Unprocessable Entity","errorCode":"BAD_SKU"}""", s.get("/errors/plain").text)
        }
    }

    @Test fun `Parse pipes convert each parameter and answer 400 with NestJS's messages`() {
        Testing.createModule<NestParseApp>().use { m ->
            val s = m.startHttp(NettyHttpAdapter(0)) { }
            assertEquals("int 42", s.get("/parse/int/41").text)
            val bad = s.get("/parse/int/abc")
            assertEquals(400, bad.status)
            assertTrue("Validation failed (numeric string is expected)" in bad.text, bad.text)
            assertEquals("float 2.5", s.get("/parse/float?v=2.5").text)
            assertEquals(400, s.get("/parse/float?v=x").status)
            assertEquals("flag true", s.get("/parse/flag?on=true").text)
            assertTrue("Validation failed (boolean string is expected)" in s.get("/parse/flag?on=yes").text)
            assertEquals(400, s.get("/parse/flag").status, "a missing required query value is a 400")
            val id = UUID.randomUUID()
            assertEquals("uuid $id", s.get("/parse/uuid/$id").text)
            assertTrue("Validation failed (uuid is expected)" in s.get("/parse/uuid/not-a-uuid").text)
            assertEquals("color GREEN", s.get("/parse/color?c=GREEN").text)
            assertTrue("Validation failed (one of [RED, GREEN] is expected)" in s.get("/parse/color?c=BLUE").text)
            assertEquals("list 6", s.get("/parse/list?ids=1,2,3").text)
            assertEquals("day 2026-01-02", s.get("/parse/day?d=2026-01-02").text)
            assertTrue("Validation failed (ISO 8601 date string is expected)" in s.get("/parse/day?d=yesterday").text)
            assertEquals("n 7", s.get("/parse/optional").text, "the defaultValue is used before the pipe")
        }
    }

    @Test fun `app-wide guards, interceptors and pipes apply to every route, and Reflector reads the decorator a guard protects`() {
        Testing.createModule<NestGlobalApp>().use { m ->
            val s = m.startHttp(NettyHttpAdapter(0)) { }
            assertEquals(403, s.get("/global/ping").status, "@AppGuard refuses without the key")
            val key = mapOf("x-key" to "k")
            assertEquals("wrapped(pong)", s.get("/global/ping", key).text, "@AppInterceptor wraps the handler's result")
            assertEquals("wrapped([hi])", s.get("/global/echo?q=%20hi%20", key).text, "@AppPipe trims the query value before the handler, and @AppInterceptor wraps the result")
            assertEquals("wrapped(gold)", s.get("/tiers/gold", mapOf("x-key" to "k", "x-tier" to "gold")).text, "Reflector finds @NestTier and the guard lets the matching tier in (the global interceptor wraps the result)")
            assertEquals(403, s.get("/tiers/gold", key).status, "the tier is required on the decorated route")
            assertEquals("wrapped(open)", s.get("/tiers/open", key).text, "a route without the decorator is not checked against a tier")
        }
    }

    @Test fun `a ConfigurableModule named in imports and an async provider both reach the controllers`() {
        Testing.createModule<NestDynApp>().use { m ->
            val s = m.startHttp(NettyHttpAdapter(0)) { }
            assertEquals("hello from config / async ready", s.get("/dyn").text)
        }
    }

    @Test fun `validateCustomDecorators validates custom decorator values only when it is switched on`() {
        Testing.createModule<NestWhoApp>().use { m ->
            assertEquals(200, m.startHttp(NettyHttpAdapter(0)) { }.get("/who").status, "custom decorator values are not validated by default")
        }
        Testing.createModule<NestWhoApp>().use { m ->
            val s = m.startHttp(NettyHttpAdapter(0)) { usePipes(ValidationPipe(validateCustomDecorators = true)) }
            assertEquals(400, s.get("/who").status, "with validateCustomDecorators the blank name is refused")
        }
    }

    @Test fun `OpenAPI describes the body by its DTO, lists operation responses, and marks secured operations`() {
        Testing.createModule<NestDocsApp>().use { m ->
            val s = m.startHttp(NettyHttpAdapter(0)) { useDocs { } }
            val spec = ObjectMapper().readTree(s.get("/docs/openapi.json").text)
            val user = spec["components"]["schemas"]["NestUser"]
            assertNotNull(user, "the DTO named by ApiBody(type = ...) is in the components")
            assertEquals("Full name", user["properties"]["name"]["description"].asText())
            val create = spec["paths"]["/users"]["post"]
            assertEquals("The user to create", create["requestBody"]["description"].asText())
            assertNotNull(create["responses"]["409"], "responses listed in @ApiOperation(responses = ...)")
            assertNotNull(create["responses"]["422"], "and repeated @ApiResponse on the handler")
            assertNotNull(create["security"], "@Authenticated on the class secures the operation")
            assertNotNull(spec["paths"]["/users/{id}"]["get"]["security"])
            assertNull(spec["paths"]["/users/health"]["get"]["security"], "@Public on the method opens it again")
        }
    }
}
