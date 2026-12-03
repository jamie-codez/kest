package plat

import io.kest.core.*
import io.kest.http.HttpAdapter
import io.kest.http.Get
import io.kest.http.http
import io.kest.http.jdk.JdkHttpAdapter
import io.kest.http.netty.NettyHttpAdapter
import io.kest.http.vertx.VertxHttpAdapter
import io.kest.testing.TestServer
import org.junit.jupiter.api.Test

@Controller("/engine") class InjectedEngineController {
    @Get fun hi(): String = "served"
}

@Module(controllers = [InjectedEngineController::class]) class InjectedEngineApp

/** The engine is a provider like any other: the application decides which one it gets, and the code that starts the server asks the container for it. */
@Module class EngineChooserModule { companion object {
    fun forEngine(name: String): DynamicModule = DynamicModule.create(EngineChooserModule::class) {
        provide(HttpAdapter::class) { _ -> engineNamed(name) }
    }
    fun engineNamed(name: String): HttpAdapter = when (name) {
        "vertx" -> VertxHttpAdapter(0)
        "netty" -> NettyHttpAdapter(0)
        "jdk" -> JdkHttpAdapter(0)
        else -> error("no engine called $name")
    }
} }

class EngineInjectionTest {
    @Test fun `the same application starts on whichever engine it is given`() {
        for (engine in listOf("vertx", "netty", "jdk")) {
            val container = Kest.create<InjectedEngineApp> { import(EngineChooserModule.forEngine(engine)) }
            val running = container.http(container.get(HttpAdapter::class))
            try {
                TestServer(running).get("/engine").expectStatus(200).expectBodyContains("served")
            } finally {
                running.stop(); container.close()
            }
        }
    }
}
