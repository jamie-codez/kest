package plat

import io.kest.core.*
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.*
import org.junit.jupiter.api.Test
import kotlin.test.*

object GuardLog { val seen = java.util.concurrent.CopyOnWriteArrayList<String>() }

@Injectable class StackFirstGuard : Guard { override suspend fun canActivate(ctx: ExecutionContext): Boolean { GuardLog.seen += "first"; return true } }
@Injectable class StackSecondGuard : Guard { override suspend fun canActivate(ctx: ExecutionContext): Boolean { GuardLog.seen += "second"; return true } }
@Injectable class StackThirdGuard : Guard { override suspend fun canActivate(ctx: ExecutionContext): Boolean { GuardLog.seen += "third"; return true } }

@Guarded(StackFirstGuard::class)
@Guarded(StackSecondGuard::class)
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class FirstAndSecond

@Controller("/stack")
class StackedController {
    @Get("/stacked") @UseGuards(StackFirstGuard::class) @UseGuards(StackSecondGuard::class)
    fun stacked(): String = GuardLog.seen.joinToString(",")

    @Get("/vararg") @UseGuards(StackFirstGuard::class, StackSecondGuard::class, StackThirdGuard::class)
    fun vararg(): String = GuardLog.seen.joinToString(",")

    @Get("/composite") @FirstAndSecond
    fun composite(): String = GuardLog.seen.joinToString(",")
}

@Module(imports = [JacksonJsonModule::class], controllers = [StackedController::class], providers = [StackFirstGuard::class, StackSecondGuard::class, StackThirdGuard::class]) class StackedApp

class StackedDecoratorsTest {
    @Test fun `repeated guard annotations all run, in the order they are written`() {
        val m = Testing.createModule<StackedApp>()
        val s = m.startHttp(NettyHttpAdapter(0)) {}
        try {
            GuardLog.seen.clear(); assertEquals("first,second", s.get("/stack/stacked").text)
            GuardLog.seen.clear(); assertEquals("first,second,third", s.get("/stack/vararg").text, "the vararg form still works")
            GuardLog.seen.clear(); assertEquals("first,second", s.get("/stack/composite").text, "a composite decorator with two @Guarded applies both")
        } finally { m.close() }
    }
}
