package store.pipeline

import io.kest.core.*
import io.kest.http.*
import io.kest.json.jackson.JacksonJsonModule
import java.util.concurrent.atomic.AtomicInteger

// A small app that exercises the whole request pipeline. It needs no database.

class Echo(val msg: String)
class FormDto(val title: String, val count: Int)
class TeapotException(message: String) : RuntimeException(message)

@Provided class Greeting(val text: String)

@Injectable class TeapotFilter : ExceptionFilter {
    override val catches = listOf(TeapotException::class)
    override suspend fun catch(exception: Throwable, ctx: ExecutionContext) =
        HttpResponse(418, mapOf("content-type" to "application/json"), """{"teapot":"${exception.message}","handler":"${ctx.handler}"}""".toByteArray())
}

@Injectable class WrapInterceptor : Interceptor {
    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? = mapOf("data" to next.handle())
}

@Injectable class ShoutInterceptor : Interceptor {
    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? =
        (next.handle() as String).let { it.uppercase() + "!".repeat(ctx.annotation<Shout>()?.bangs ?: 1) }
}

/** A custom decorator that brings its own interceptor. */
@Intercepted(ShoutInterceptor::class)
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.BINARY)
annotation class Shout(val bangs: Int = 1)

@Injectable class HeaderMiddleware : Middleware {
    override suspend fun handle(request: HttpRequest, next: suspend (HttpRequest) -> HttpResponse) = next(request).withHeader("x-mw", "1")
}

@Injectable class Lifecycle : OnModuleInit, OnApplicationBootstrap, OnModuleDestroy, BeforeApplicationShutdown, OnApplicationShutdown {
    companion object { val events = java.util.Collections.synchronizedList(ArrayList<String>()) }
    override fun onModuleInit() { events += "init" }
    override fun onApplicationBootstrap() { events += "bootstrap" }
    override fun onModuleDestroy() { events += "destroy" }
    override fun beforeApplicationShutdown(signal: String?) { events += "before:$signal" }
    override fun onApplicationShutdown(signal: String?) { events += "shutdown:$signal" }
}

@Controller("/pipe")
class PipeController(private val greeting: Greeting) {
    @UseInterceptors(WrapInterceptor::class) @Get("/wrapped") fun wrapped() = Echo("hello")
    @UseFilters(TeapotFilter::class) @Get("/teapot") fun teapot(): Echo = throw TeapotException("short and stout")
    @HttpCode(202) @SetHeader("x-custom", "yes") @Post("/accepted") fun accepted() = Echo("later")
    @Redirect("/pipe/wrapped", 301) @Get("/old") fun old() {}
    @Get("/params") fun params(@QueryParam ids: List<Int>, @QueryParam(defaultValue = "10") limit: Int, @Header(defaultValue = "none") xtra: String) = "ids=$ids limit=$limit xtra=$xtra"
    @Get("/ip") fun ip(@Ip ip: String) = if (ip.isNotEmpty()) "has-ip" else "no-ip"
    @Get("/cookie") fun cookie(@Cookie("seen") seen: String?, ctx: HttpContext): String {
        ctx.setCookie(ResponseCookie("seen", "yes please", httpOnly = true)); return "before=$seen"
    }
    @Post("/upload") fun upload(@FormFile("doc") doc: UploadedFile, @Body form: FormDto) = "${doc.filename}:${doc.size}:${doc.contentType}:${form.title}:${form.count}"
    @Get("/sse") fun sse() = SseStream { out -> repeat(3) { out.send("tick $it", "t") } }
    @Get("/file") fun file() = StreamableFile("a,b\n1,2\n".toByteArray(), "text/csv", "data.csv")
    @Shout(bangs = 2) @Get("/shout") fun shout() = "hello"
    @Get("/greet") fun greet() = greeting.text
    @Get("/big") fun big() = Echo("x".repeat(5000))
    @Get("/thread") fun thread() = Threads.isVirtual(Thread.currentThread()).toString()
    @NonBlocking @Get("/thread-nb") fun threadNb() = Threads.isVirtual(Thread.currentThread()).toString()
}

@Controller("/items") @Version("1") class ItemsV1 { @Get fun list() = "v1" }
@Controller("/items") @Version("2") class ItemsV2 { @Get fun list() = "v2" }

@Module(
    imports = [JacksonJsonModule::class],
    providers = [TeapotFilter::class, WrapInterceptor::class, ShoutInterceptor::class, HeaderMiddleware::class, Lifecycle::class],
    controllers = [PipeController::class, ItemsV1::class, ItemsV2::class],
)
class PipeModule
