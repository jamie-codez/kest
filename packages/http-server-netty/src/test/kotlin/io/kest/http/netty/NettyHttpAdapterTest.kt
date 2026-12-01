package io.kest.http.netty

import io.kest.core.Module
import io.kest.core.Controller
import io.kest.http.Get
import io.kest.testing.Testing
import kotlin.test.Test

@Controller("/ping") class NettyPingController {
    @Get fun ping(): String = "pong"
}

@Module(controllers = [NettyPingController::class]) class NettyPingModule

class NettyHttpAdapterTest {
    @Test fun `a route answers over Netty`() {
        Testing.createModule<NettyPingModule>().use { m ->
            m.startHttp(NettyHttpAdapter(0)).get("/ping").expectStatus(200).expectBodyContains("pong")
        }
    }
}
