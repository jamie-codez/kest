package plat

import io.kest.core.*
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.*
import org.junit.jupiter.api.Test
import java.net.Socket
import kotlin.test.*

@Controller("/", host = ":tenant.example.com") class TenantHome { @Get fun home(@HostParam("tenant") tenant: String) = "tenant:$tenant" }
@Controller("/", host = "admin.example.com") class AdminHome { @Get fun home() = "admin" }
@Controller("/") class PlainHome { @Get fun home() = "plain" }
@Controller("/only", host = "api.example.com") class ApiOnly { @Get fun only() = "api-only" }
@Module(imports = [JacksonJsonModule::class], controllers = [TenantHome::class, AdminHome::class, PlainHome::class, ApiOnly::class]) class HostApp

class HostRoutingTest {
    private fun get(port: Int, host: String, path: String): Pair<Int, String> = Socket("localhost", port).use { s ->
        s.getOutputStream().write("GET $path HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n".toByteArray())
        val text = s.getInputStream().readBytes().decodeToString()
        text.substringAfter("HTTP/1.1 ").take(3).toInt() to text.substringAfter("\r\n\r\n")
    }

    @Test fun `the host picks the controller and fills host params`() {
        val m = Testing.createModule<HostApp>()
        val s = m.startHttp(NettyHttpAdapter(0)) { }
        try {
            assertEquals("tenant:acme", get(s.port, "acme.example.com:8080", "/").second.trim(), "a :label captures the sub-domain")
            assertEquals("admin", get(s.port, "admin.example.com", "/").second.trim(), "an exact host beats a pattern that also matches it")
            assertEquals("plain", get(s.port, "other.test", "/").second.trim(), "a controller with no host is the fallback")
            assertEquals(200, get(s.port, "api.example.com", "/only").first)
            assertEquals(404, get(s.port, "www.example.com", "/only").first, "a host-restricted route is invisible on other hosts")
        } finally { m.close() }
    }
}
