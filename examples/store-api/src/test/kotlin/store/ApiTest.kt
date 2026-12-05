package store

import io.kest.apidocs.useDocs
import io.kest.core.Kest
import io.kest.http.RunningServer
import io.kest.http.http
import io.kest.http.netty.NettyHttpAdapter
import io.kest.validation.ValidationPipe
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import store.auth.AuthGuard
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The real application on a real Netty server, talking to the three real databases. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ApiTest {
    private var server: RunningServer? = null
    private val client = HttpClient.newHttpClient()
    private val base get() = "http://127.0.0.1:${server!!.port}"
    private val run = System.nanoTime()

    @BeforeAll fun start() {
        try {
            val app = Kest.create<AppModule> { import(ormModule()) }
            server = app.http(NettyHttpAdapter(port = 0)) { usePipes(ValidationPipe::class); useGuards(AuthGuard::class); useDocs { title = "Test" } }
        } catch (e: Exception) { println("app could not start, skipping: ${e.message}") }
    }
    @AfterAll fun stop() { server?.stop() }

    private class Res(val status: Int, val body: String)
    private fun call(method: String, path: String, token: String? = null, body: String? = null): Res {
        assumeTrue(server != null, "databases not reachable")
        val b = HttpRequest.newBuilder(URI("$base$path"))
            .method(method, if (body == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(body))
        if (body != null) b.header("content-type", "application/json")
        if (token != null) b.header("authorization", "Bearer $token")
        val r = client.send(b.build(), HttpResponse.BodyHandlers.ofString())
        return Res(r.statusCode(), r.body())
    }
    private fun login(email: String) = Regex("\"token\":\"([^\"]+)\"").find(call("POST", "/auth/login", body = """{"email":"$email"}""").body)!!.groupValues[1]

    @Test fun `a protected route without a token is 401 and a bad token is 401`() {
        assertEquals(401, call("GET", "/users").status)
        assertEquals(401, call("GET", "/users", token = "nope").status)
    }

    @Test fun `public routes need no token`() {
        assertEquals(200, call("GET", "/products").status)
    }

    @Test fun `Role and Roles decide who gets through`() {
        val email = "cust$run@example.com"
        assertEquals(201, call("POST", "/users", body = """{"email":"$email","name":"Cust"}""").status)
        val customer = login(email); val admin = login("admin@kest.dev")
        assertEquals(403, call("GET", "/users", customer).status, "a customer must not reach an @Role(ADMIN) route")
        assertEquals(200, call("GET", "/users", admin).status)
        assertEquals(200, call("GET", "/orders/mine", customer).status, "@Roles(CUSTOMER, ADMIN) admits either")
        assertEquals(200, call("GET", "/orders/mine", admin).status)
        assertEquals(403, call("GET", "/admin/audit", customer).status, "a class-level @Role applies to every handler")
        assertEquals(403, call("POST", "/orders/bulk", admin, "[]").status, "ADMIN is not CUSTOMER: the handler's @Role overrides")
    }

    @Test fun `a unique email cannot be registered twice`() {
        val body = """{"email":"dup$run@example.com","name":"Dup"}"""
        assertEquals(201, call("POST", "/users", body = body).status)
        assertEquals(409, call("POST", "/users", body = body).status)
    }

    @Test fun `validation errors are 400 with one message per broken rule`() {
        val r = call("POST", "/users", body = """{"email":"nope","name":"A"}""")
        assertEquals(400, r.status)
        assertTrue("email must be an email" in r.body && "name must be between 2 and 60" in r.body, r.body)
    }

    @Test fun `the custom RateLimit decorator limits calls and answers 429`() {
        val codes = (1..25).map { call("POST", "/auth/login", body = """{"email":"nobody$run@example.com"}""").status }
        assertTrue(429 in codes, "after 20 calls the rate limit guard must answer 429: $codes")
        assertTrue(codes.first() == 401, "before the limit the guard lets the call reach the handler")
    }

    @Test fun `an order is atomic and cannot oversell`() {
        val admin = login("admin@kest.dev")
        val email = "buyer$run@example.com"
        call("POST", "/users", body = """{"email":"$email","name":"Buyer"}""")
        val buyer = login(email)
        val product = Regex("\"id\":\"([^\"]+)\"").find(call("POST", "/products", admin, """{"name":"Last","price":3,"stock":1}""").body)!!.groupValues[1]
        val codes = java.util.Collections.synchronizedList(ArrayList<Int>())
        (1..10).map { platformThread { codes += call("POST", "/orders", buyer, """{"productId":"$product","quantity":1}""").status } }.forEach { it.join() }
        assertEquals(1, codes.count { it == 201 }, "exactly one buyer gets the last unit: $codes")
        assertEquals(9, codes.count { it == 409 })
        assertTrue("\"stock\":0" in call("GET", "/products/$product").body)
        // a failing line rolls the whole bulk order back
        val other = Regex("\"id\":\"([^\"]+)\"").find(call("POST", "/products", admin, """{"name":"Plenty","price":3,"stock":5}""").body)!!.groupValues[1]
        val bulk = call("POST", "/orders/bulk", buyer, """[{"productId":"$other","quantity":2},{"productId":"$product","quantity":1}]""")
        assertEquals(409, bulk.status, bulk.body)
        assertTrue("\"stock\":5" in call("GET", "/products/$other").body, "the first line must have been rolled back")
    }

    @Test fun `docs are served without a token and describe the real routes`() {
        assertEquals(200, call("GET", "/docs").status)
        val spec = call("GET", "/docs/spec.json")
        assertEquals(200, spec.status)
        for (needle in listOf("\"/orders/bulk\"", "\"roles\":[\"ADMIN\"]", "RateLimit(perMinute=20)", "Size min=2 max=60", "\"ErrorResponse\"")) assertTrue(needle in spec.body, "spec is missing $needle")
        val openapi = call("GET", "/docs/openapi.json")
        assertTrue("\"openapi\":\"3.0.3\"" in openapi.body && "\"/users/{id}\"" in openapi.body)
        // the page loads its bundle from the mount point, never from the build placeholder
        val page = call("GET", "/docs").body
        assertTrue("id=\"kest-config\"" in page && "__KEST_ASSETS__" !in page, "the page is wired to its own assets")
        val chunk = Regex("/docs/assets/(_next/static/chunks/[^\"]+\\.js)").find(page)!!.value
        assertEquals(200, call("GET", chunk).status)
    }

    @Test fun `the OpenAPI document groups operations by @ApiTags and documents their parameters`() {
        val openapi = call("GET", "/docs/openapi.json").body
        // the group descriptions come from the KDoc of each controller
        assertTrue("{\"name\":\"Products\",\"description\":\"The catalogue. Reading is public.\"}" in openapi, "top-level tag Products with its description")
        assertTrue("{\"name\":\"Users\",\"description\":\"Accounts. Anyone can sign up; everything else is for administrators.\"}" in openapi, "top-level tag Users")
        // @ApiTag gives the description of its tag, in place of the KDoc
        assertTrue("{\"name\":\"Auth\",\"description\":\"Sign in and get a bearer token; the token is sent as `Authorization: Bearer ...`.\"}" in openapi, "top-level tag Auth with the @ApiTag description")
        // every operation names its group
        assertTrue("\"tags\":[\"Products\"]" in openapi && "\"tags\":[\"Users\"]" in openapi, "operations carry their tags")
        // parameters declared inside @ApiOperation keep their name, location, description and example
        assertTrue("\"name\":\"lowStock\",\"in\":\"query\"" in openapi && "Only products with fewer than this many in stock" in openapi, "lowStock query param is documented")
        assertTrue("\"name\":\"name\",\"in\":\"query\"" in openapi && "Part of the name, case-insensitive" in openapi, "name query param is documented")
        assertTrue("\"name\":\"id\",\"in\":\"path\"" in openapi && "\"example\":\"1\"" in openapi, "id path param is documented with its example")
    }
}

/** A platform thread, started at once. Java 11 has no Thread.ofPlatform(). */
private fun platformThread(block: () -> Unit): Thread = Thread(Runnable { block() }).apply { start() }
