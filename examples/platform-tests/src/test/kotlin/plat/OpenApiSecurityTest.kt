package plat

import io.kest.apidocs.ApiBearerAuth
import io.kest.apidocs.useDocs
import io.kest.core.*
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.*
import org.junit.jupiter.api.Test
import kotlin.test.*

@Controller("/sdocs") @ApiBearerAuth class SecuredDocsController { @Get fun listIt(): List<String> = listOf("a") }
@Controller("/pdocs") class PublicDocsController { @Get fun ping(): String = "pong" }
@Module(imports = [JacksonJsonModule::class], controllers = [SecuredDocsController::class, PublicDocsController::class]) class DocsSecApp

class OpenApiSecurityTest {
    @Test fun `declared security schemes appear in the OpenAPI export and on secured endpoints only`() {
        val m = Testing.createModule<DocsSecApp>()
        val s = m.startHttp(NettyHttpAdapter(0)) { useDocs { security {
            bearer(); apiKey("X-API-Key"); basic()
            oauth2("https://idp.example/authorize", "https://idp.example/token", mapOf("read" to "Read data"))
            openIdConnect("https://idp.example/.well-known/pdocsid-configuration")
        } } }
        try {
            val spec = s.get("/docs/openapi.json").text
            for (n in listOf("\"bearerAuth\"", "\"apiKey\"", "\"basicAuth\"", "\"oauth2\"", "\"openId\"", "\"authorizationCode\"", "\"X-API-Key\"", "\"openIdConnectUrl\"")) assertTrue(n in spec, "missing $n in $spec")
            val tree = com.fasterxml.jackson.databind.ObjectMapper().readTree(spec)
            val vault = tree["paths"]["/sdocs"]["get"]; assertEquals(5, vault["security"].size(), "secured endpoint lists every scheme as an alternative")
            assertNull(tree["paths"]["/pdocs"]["get"]["security"], "public endpoint has no requirement")
        } finally { m.close() }
    }
}
