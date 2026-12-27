package tutorials.sharedmodule

import io.kest.core.Kest
import io.kest.http.http
import io.kest.http.jdk.JdkHttpAdapter
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.*
import org.junit.jupiter.api.Test

/** One import of CoreModule in AppModule gives the feature modules their config, JWT, database and audit log. */
class SharedModuleTest {
    private val http = HttpClient.newHttpClient()

    private fun send(base: String, method: String, path: String, body: String? = null, token: String? = null): Pair<Int, String> {
        val builder = HttpRequest.newBuilder(URI("$base$path"))
        token?.let { builder.header("authorization", "Bearer $it") }
        if (body != null) builder.header("content-type", "application/json")
        builder.method(method, if (body == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(body))
        val response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
        return response.statusCode() to response.body()
    }

    @Test fun `AppModule imports CoreModule once, and feature modules use its parts without importing it`() {
        val app = Kest.create<AppModule>()
        val server = app.serveApp(JdkHttpAdapter(0))
        try {
            val base = "http://127.0.0.1:${server.port}"

            // the application itself uses the config and the JWT service that CoreModule exports
            val (infoStatus, info) = send(base, "GET", "/app/info")
            assertEquals(200, infoStatus)
            assertTrue(info.contains("shared-module"), "ConfigService from CoreModule: $info")
            val (loggedIn, login) = send(base, "POST", "/auth/login", """{"email":"ada@example.com"}""")
            assertEquals(200, loggedIn)
            val token = Regex("\"token\":\"([^\"]+)\"").find(login)?.groupValues?.get(1) ?: error("no token in $login")

            // OrdersModule, a feature module that imports nothing, uses the JWT guard, the database and the audit log
            assertEquals(401, send(base, "POST", "/orders", """{"item":"book","quantity":2}""").first, "no token, no order")
            assertEquals(201, send(base, "POST", "/orders", """{"item":"book","quantity":2}""", token).first)
            val (_, mine) = send(base, "GET", "/orders", token = token)
            assertTrue(mine.contains("\"book\""), "the order is stored in the database from CoreModule: $mine")

            val audit = app.get(AuditLog::class)
            assertTrue(audit.events().any { it.endsWith("placed by ada@example.com") }, "OrderStore recorded the event in the shared AuditLog: ${audit.events()}")
        } finally {
            server.stop()
            app.close()
        }
    }
}
