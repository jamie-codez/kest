package plat

import io.kest.core.*
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.*
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.*

class NoSuchWidget(id: String) : NotFoundException("widget $id does not exist")      // your own exception, built on a framework one

@Controller("/ex") class ExController {
    @Get("/not-acceptable") fun a(): String = throw NotAcceptableException()
    @Get("/timeout") fun b(): String = throw RequestTimeoutException("too slow")
    @Get("/precondition") fun c(): String = throw PreconditionFailedException()
    @Get("/teapot") fun d(): String = throw ImATeapotException()
    @Get("/not-implemented") fun e(): String = throw NotImplementedException()
    @Get("/bad-gateway") fun f(): String = throw BadGatewayException()
    @Get("/gateway-timeout") fun g(): String = throw GatewayTimeoutException()
    @Get("/version") fun h(): String = throw HttpVersionNotSupportedException()
    @Get("/custom") fun i(): String = throw NoSuchWidget("7")
    @Get("/several") fun j(): String = throw HttpException(422, "invalid", "Unprocessable Entity", listOf("name must not be blank", "age must be 18 or more"))
    @Get("/boom") fun k(): String = throw IllegalStateException("secret detail")
}

@Injectable class CollectingReporter : ErrorReporter { val seen = CopyOnWriteArrayList<String>(); override fun report(error: Throwable, request: HttpRequest?) { seen += "${request?.path}: ${error.message}" } }

/** Extends the built-in filter: does its own thing, then lets the standard answer through. */
@Catch(global = true)
class StampingFilter : BaseExceptionFilter() {
    override suspend fun catch(exception: Throwable, ctx: ExecutionContext): HttpResponse? = super.catch(exception, ctx)?.withHeader("x-handled-by", "stamping-filter")
}

@Module(imports = [JacksonJsonModule::class], controllers = [ExController::class]) class ExApp
@Module(imports = [JacksonJsonModule::class], providers = [StampingFilter::class, CollectingReporter::class], controllers = [ExController::class]) class ExFilterApp

class BuiltinExceptionsTest {
    @Test fun `every framework exception is answered with the standard JSON error`() {
        val m = Testing.createModule<ExApp>(); val s = m.startHttp(NettyHttpAdapter(0))
        try {
            val cases = mapOf("/ex/not-acceptable" to (406 to "Not Acceptable"), "/ex/timeout" to (408 to "Request Timeout"), "/ex/precondition" to (412 to "Precondition Failed"),
                "/ex/teapot" to (418 to "I'm a teapot"), "/ex/not-implemented" to (501 to "Not Implemented"), "/ex/bad-gateway" to (502 to "Bad Gateway"),
                "/ex/gateway-timeout" to (504 to "Gateway Timeout"), "/ex/version" to (505 to "HTTP Version Not Supported"))
            for ((path, want) in cases) {
                val r = s.get(path); val j = Json.parseObject(r.text)
                assertEquals(want.first, r.status, path); assertEquals(want.first, (j["statusCode"] as Number).toInt(), path); assertEquals(want.second, j["error"], path)
            }
            assertEquals("too slow", Json.parseObject(s.get("/ex/timeout").text)["message"], "a message you pass is used")
            val custom = s.get("/ex/custom"); assertEquals(404, custom.status); assertEquals("widget 7 does not exist", Json.parseObject(custom.text)["message"], "a subclass of a framework exception keeps its status")
            val several = Json.parseObject(s.get("/ex/several").text); assertEquals(listOf("name must not be blank", "age must be 18 or more"), several["message"], "several messages become a list")
            val boom = s.get("/ex/boom"); assertEquals(500, boom.status); assertFalse("secret detail" in boom.text, "the cause of an unexpected error is never sent to the client")
            val nope = s.post("/ex/not-acceptable"); assertEquals(405, nope.status); assertNotNull(nope.header("allow"), "a 405 says what is allowed")
        } finally { m.close() }
    }

    @Test fun `a filter that extends BaseExceptionFilter keeps the standard answers and still reports unexpected errors`() {
        val m = Testing.createModule<ExFilterApp>(); val s = m.startHttp(NettyHttpAdapter(0))
        try {
            val nf = s.get("/ex/custom"); assertEquals(404, nf.status); assertEquals("stamping-filter", nf.header("x-handled-by")); assertContains(nf.text, "widget 7")
            val boom = s.get("/ex/boom"); assertEquals(500, boom.status); assertEquals("stamping-filter", boom.header("x-handled-by")); assertContains(boom.text, "Internal server error")
            val reporter = m.get<CollectingReporter>()
            assertEquals(listOf("/ex/boom: secret detail"), reporter.seen.toList(), "super.catch reports the unexpected error, but not the 404")
        } finally { m.close() }
    }
}
