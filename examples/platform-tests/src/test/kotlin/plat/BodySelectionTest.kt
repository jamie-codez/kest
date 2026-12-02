package plat

import com.fasterxml.jackson.databind.ObjectMapper
import io.kest.apidocs.useDocs
import io.kest.core.*
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.*
import org.junit.jupiter.api.Test
import kotlin.test.*

data class Address(val city: String)

@Controller("/bodies")
class BodySelectController {
    @Post("/city") fun city(@Body("user.address") address: Address): String = address.city
    @Post("/first") fun first(@Body("items.0.name") name: String): String = name
    @Post("/nick") fun nick(@Body("nick") nick: String?): String = nick ?: "none"
    @Post("/whole") fun whole(@Body address: Address): String = address.city
}

@Module(imports = [JacksonJsonModule::class], controllers = [BodySelectController::class]) class BodySelectApp

class BodySelectionTest {
    private val json = ObjectMapper()

    @Test fun `a nested object and a list item are selected by path, and missing parts are reported by name`() {
        val m = Testing.createModule<BodySelectApp>()
        val s = m.startHttp(NettyHttpAdapter(0)) {}
        try {
            assertEquals("Oslo", s.post("/bodies/city", """{"user":{"address":{"city":"Oslo"}}}""").text)
            assertEquals("first", s.post("/bodies/first", """{"items":[{"name":"first"},{"name":"second"}]}""").text)

            val missing = s.post("/bodies/city", """{"user":{}}""")
            assertEquals(400, missing.status)
            assertTrue("Missing body field 'user.address'" in missing.text, missing.text)

            assertEquals("none", s.post("/bodies/nick", "{}").text, "a nullable selection may be absent")
            assertEquals("Ann", s.post("/bodies/nick", """{"nick":"Ann"}""").text)
        } finally { m.close() }
    }

    @Test fun `the OpenAPI document shows the selected shape, not the whole parameter type`() {
        val m = Testing.createModule<BodySelectApp>()
        val s = m.startHttp(NettyHttpAdapter(0)) { useDocs {} }
        try {
            val spec = json.readTree(s.get("/docs/openapi.json").text)
            val schema = spec["paths"]["/bodies/city"]["post"]["requestBody"]["content"]["application/json"]["schema"]
            val top = spec["components"]["schemas"][schema["\$ref"].asText().substringAfterLast('/')]
            assertNotNull(top, "the body is a named schema")
            assertTrue(top["properties"].has("user"), "the body has a user property: $top")
            assertTrue(!top["properties"].has("city"), "the body is not the Address itself")
        } finally { m.close() }
    }
}
