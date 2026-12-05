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

@Controller("/people")
class NamedParamsController {
    @Get("/{uid}") fun one(@PathParam("uid") id: String, @QueryParam("page_size") size: Int?, @Header("x-tenant-id") tenant: String?): String =
        "$id:${size ?: 0}:${tenant ?: "-"}"
}

@Module(imports = [JacksonJsonModule::class], controllers = [NamedParamsController::class]) class NamedParamsApp

class RestNamesTest {
    @Test fun `path, query and header names are read by their custom names, and the docs use the same names`() {
        val m = Testing.createModule<NamedParamsApp>()
        val s = m.startHttp(NettyHttpAdapter(0)) { useDocs {} }
        try {
            assertEquals("7:3:acme", s.get("/people/7?page_size=3", mapOf("x-tenant-id" to "acme")).text)

            val spec = ObjectMapper().readTree(s.get("/docs/openapi.json").text)
            val params = spec["paths"]["/people/{uid}"]["get"]["parameters"]
            val names = params.map { "${it["in"].asText()}:${it["name"].asText()}" }.toSet()
            assertTrue("path:uid" in names, "path parameter documented under its custom name: $names")
            assertTrue("query:page_size" in names, "query parameter documented under its custom name: $names")
            assertTrue("header:x-tenant-id" in names, "header documented under its name: $names")
        } finally { m.close() }
    }
}
