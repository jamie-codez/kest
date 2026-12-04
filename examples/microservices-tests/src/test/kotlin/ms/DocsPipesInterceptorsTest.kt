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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

// The examples from microservices/pipes and microservices/interceptors, as written in the docs.

class DocRegisterDto(@NotBlank val name: String = "", @Size(min = 3) val code: String = "")

@Injectable class DocTrimStrings : Pipe {
    override fun transform(value: Any?, meta: ArgumentMetadata): Any? =
        if (meta.type.classifier == String::class) (value as? String)?.trim() else value
}

@Injectable class DocShout : Interceptor {
    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? = (next.handle() as String) + "!"
}

@Injectable class DocResultCache : Interceptor {
    private val cache = ConcurrentHashMap<String, Any>()
    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? {
        cache[ctx.handler]?.let { return it }
        return next.handle()?.also { cache[ctx.handler] = it }
    }
}

@Injectable class DocTranslateErrors : Interceptor {
    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? =
        try { next.handle() } catch (e: IllegalArgumentException) { throw RpcException(e.message ?: "bad input", status = 422) }
}

@Injectable class DocUsers {
    @UsePipes(ValidationPipe::class) @MessagePattern("doc.register")
    fun register(dto: DocRegisterDto): String = "registered ${dto.name}"

    @UsePipes(DocTrimStrings::class) @MessagePattern("doc.find")
    fun find(name: String): String = "found $name"

    @UseInterceptors(DocShout::class) @MessagePattern("doc.greet")
    fun greet(name: String): String = "hi $name"

    @UseInterceptors(DocResultCache::class) @MessagePattern("doc.count")
    fun count(): Int = calls.incrementAndGet()

    @UseInterceptors(DocTranslateErrors::class) @MessagePattern("doc.parse")
    fun parse(text: String): Int = text.toIntOrNull() ?: throw IllegalArgumentException("not a number: $text")

    companion object { val calls = AtomicInteger() }
}

@Module(
    imports = [JacksonJsonModule::class, ValidationModule::class],
    providers = [DocTrimStrings::class, DocShout::class, DocResultCache::class, DocTranslateErrors::class, DocUsers::class],
)
class DocMicroModule

class DocsPipesInterceptorsTest {
    @Test fun `per-handler pipes, a custom pipe and the interceptor examples run as written`() {
        val app = Kest.create<DocMicroModule>()
        val tcp = TcpServer(0, "127.0.0.1")
        val running = app.microservice(tcp) { }
        val client = ClientProxy(TcpClient("127.0.0.1", tcp.boundPort), { app.get(Codec::class) }, Duration.ofSeconds(5))
        try {
            assertEquals("registered Zed", client.send<String>("doc.register", DocRegisterDto("Zed", "abcd")))
            assertEquals(400, assertFailsWith<RpcException> { client.send<String>("doc.register", DocRegisterDto("", "x")) }.status, "ValidationPipe on the handler")

            assertEquals("found alice", client.send<String>("doc.find", "  alice "), "the custom pipe trims the argument")
            assertEquals("hi alice!", client.send<String>("doc.greet", "alice"), "the interceptor changes the result")

            val before = DocUsers.calls.get()
            val first = client.send<Int>("doc.count")
            assertEquals(before + 1, first)
            assertEquals(first, client.send<Int>("doc.count"), "the cache answers the second call")
            assertEquals(before + 1, DocUsers.calls.get(), "the handler ran once")

            val error = assertFailsWith<RpcException> { client.send<Int>("doc.parse", "x") }
            assertEquals(422, error.status); assertEquals("not a number: x", error.message)
        } finally { client.close(); running.close(); app.close() }
    }
}
