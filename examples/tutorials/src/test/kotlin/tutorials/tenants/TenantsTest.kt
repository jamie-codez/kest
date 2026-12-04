package tutorials.tenants

import io.kest.http.jdk.JdkHttpAdapter
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Two customers on one app: each sees only its own widgets, a free plan stops at two, and an unknown tenant is refused. */
class TenantsTest {
    private val http = HttpClient.newHttpClient()

    private fun call(base: String, tenant: String?, method: String, path: String, json: String? = null): Pair<Int, String> {
        val b = HttpRequest.newBuilder(URI("$base$path")).header("content-type", "application/json")
        if (tenant != null) b.header("x-tenant", tenant)
        b.method(method, if (json == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(json))
        val r = http.send(b.build(), HttpResponse.BodyHandlers.ofString())
        return r.statusCode() to r.body()
    }

    @Test fun `each tenant sees only its own data, and the plan limits what it can hold`() {
        val app = tenantsApp()
        val server = app.serveTenants(JdkHttpAdapter(0))
        val base = "http://localhost:${server.port}"
        try {
            assertEquals(400, call(base, null, "GET", "/widgets").first, "a request without a tenant is refused")
            assertEquals(404, call(base, "initech", "GET", "/widgets").first, "an unknown tenant is not found")

            val acme = call(base, "ACME", "POST", "/widgets", """{"label":"acme anvil"}""")
            assertEquals(201, acme.first, acme.second)
            val acmeId = Regex("\"id\":(\\d+)").find(acme.second)!!.groupValues[1]
            assertEquals(201, call(base, "acme", "POST", "/widgets", """{"label":"acme rope"}""").first)
            assertEquals(403, call(base, "acme", "POST", "/widgets", """{"label":"third"}""").first, "a free plan holds two widgets")

            assertEquals(201, call(base, "globex", "POST", "/widgets", """{"label":"globex 1"}""").first)
            assertEquals(201, call(base, "globex", "POST", "/widgets", """{"label":"globex 2"}""").first)
            assertEquals(201, call(base, "globex", "POST", "/widgets", """{"label":"globex 3"}""").first, "a pro plan holds more")

            val globexList = call(base, "globex", "GET", "/widgets").second
            assertFalse(globexList.contains("acme"), "globex does not see acme's widgets: $globexList")
            val acmeList = call(base, "Acme", "GET", "/widgets").second
            assertEquals(2, Regex("\"label\"").findAll(acmeList).count(), acmeList)

            assertEquals(404, call(base, "globex", "GET", "/widgets/$acmeId").first, "a widget id from another tenant is not found")
            assertEquals(404, call(base, "globex", "DELETE", "/widgets/$acmeId").first, "nor can it be deleted")
            assertTrue(call(base, "acme", "GET", "/widgets/$acmeId").second.contains("acme anvil"), "acme still has it")
            assertEquals(200, call(base, "acme", "DELETE", "/widgets/$acmeId").first)
            assertEquals(201, call(base, "acme", "POST", "/widgets", """{"label":"after delete"}""").first, "a deleted widget frees a place on the plan")
        } finally {
            server.stop()
            app.close()
        }
    }
}
