package plat

import io.kest.core.*
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.*
import org.junit.jupiter.api.Test
import kotlin.test.*

@Controller("/tools") class ToolsController { @Get("/list") fun list(): List<String> = listOf("x") }
@Module(imports = [JacksonJsonModule::class], controllers = [ToolsController::class]) class DevtoolsApp

class DevtoolsTest {
    @Test fun `graph and routes describe the application, and a token protects them`() {
        val m = Testing.createModule<DevtoolsApp>()
        val s = m.startHttp(NettyHttpAdapter(0)) { useDevtools { token = "s3cret" } }
        try {
            assertEquals(401, s.get("/_devtools/graph").status, "no token, no graph")
            val g = s.get("/_devtools/graph", mapOf("x-devtools-token" to "s3cret"))
            assertEquals(200, g.status); assertTrue("DevtoolsApp" in g.text && "ToolsController" in g.text && "JacksonJsonModule" in g.text, g.text)
            val r = s.get("/_devtools/routes", mapOf("x-devtools-token" to "s3cret")).text
            assertTrue("\"/tools/list\"" in r && "\"GET\"" in r && "ToolsController" in r, r)
            assertTrue("DevtoolsApp" in Devtools.graphJson(m.container), "the graph can be exported for CI")
        } finally { m.close() }
    }
}
