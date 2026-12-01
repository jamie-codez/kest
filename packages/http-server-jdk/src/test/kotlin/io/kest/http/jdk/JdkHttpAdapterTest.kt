package io.kest.http.jdk

import io.kest.core.Module
import io.kest.core.Controller
import io.kest.http.Get
import io.kest.testing.Testing
import kotlin.test.Test

@Controller("/ping") class PingController {
    @Get fun ping(): String = "pong"
}

@Module(controllers = [PingController::class]) class PingModule

class JdkHttpAdapterTest {
    @Test fun `a route answers over the JDK HTTP server`() {
        Testing.createModule<PingModule>().use { m ->
            m.startHttp(JdkHttpAdapter(0)).get("/ping").expectStatus(200).expectBodyContains("pong")
        }
    }

    @Test fun `an unknown path is a 404`() {
        Testing.createModule<PingModule>().use { m ->
            m.startHttp(JdkHttpAdapter(0)).get("/nope").expectStatus(404)
        }
    }
}
