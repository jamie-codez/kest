package tutorials.restjwt

import io.kest.http.jdk.JdkHttpAdapter
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The tutorial, end to end over HTTP: sign up, log in, notes that belong to their owner, refresh, and the refusals. */
class NotesApiTest {
    private val http = HttpClient.newHttpClient()

    private class Reply(val status: Int, val body: String, val headers: java.net.http.HttpHeaders)

    private fun call(base: String, method: String, path: String, json: String? = null, token: String? = null): Reply {
        val b = HttpRequest.newBuilder(URI("$base$path"))
            .method(method, if (json == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(json))
        if (json != null) b.header("content-type", "application/json")
        if (token != null) b.header("authorization", "Bearer $token")
        val r = http.send(b.build(), HttpResponse.BodyHandlers.ofString())
        return Reply(r.statusCode(), r.body(), r.headers())
    }

    private fun field(json: String, name: String): String = Regex("\"$name\":\"([^\"]*)\"").find(json)!!.groupValues[1]

    @Test fun `sign up, log in, keep notes private, refresh, and refuse what must be refused`() {
        val app = notesApp()
        val server = app.serveNotes(JdkHttpAdapter(0))
        val base = "http://127.0.0.1:${server.port}"
        try {
            val signup = call(base, "POST", "/auth/signup", """{"email":"ann@example.com","password":"correct horse"}""")
            assertEquals(201, signup.status, signup.body)
            assertEquals(400, call(base, "POST", "/auth/signup", """{"email":"not-an-email","password":"correct horse"}""").status, "a bad email is a 400")
            assertEquals(400, call(base, "POST", "/auth/signup", """{"email":"bob@example.com","password":"short"}""").status, "a short password is a 400")
            assertEquals(409, call(base, "POST", "/auth/signup", """{"email":"ann@example.com","password":"correct horse"}""").status, "an email can sign up once")

            assertEquals(401, call(base, "POST", "/auth/login", """{"email":"ann@example.com","password":"wrong one"}""").status)
            val login = call(base, "POST", "/auth/login", """{"email":"ann@example.com","password":"correct horse"}""")
            assertEquals(201, login.status, login.body)   // POST answers 201 Created, as in NestJS
            val access = field(login.body, "accessToken")
            val refresh = field(login.body, "refreshToken")

            assertEquals(401, call(base, "GET", "/notes").status, "no token, no notes")
            assertEquals(401, call(base, "GET", "/notes", token = "not.a.token").status, "a broken token is refused")

            val created = call(base, "POST", "/notes", """{"title":"groceries","body":"milk"}""", access)
            assertEquals(201, created.status, created.body)
            val noteId = Regex("\"id\":(\\d+)").find(created.body)!!.groupValues[1]
            assertEquals(1, Regex("\"title\"").findAll(call(base, "GET", "/notes", token = access).body).count())

            // another user cannot see or delete Ann's note
            call(base, "POST", "/auth/signup", """{"email":"bob@example.com","password":"another pass"}""")
            val bob = field(call(base, "POST", "/auth/login", """{"email":"bob@example.com","password":"another pass"}""").body, "accessToken")
            assertEquals(404, call(base, "GET", "/notes/$noteId", token = bob).status, "Bob cannot read Ann's note")
            assertEquals(404, call(base, "DELETE", "/notes/$noteId", token = bob).status, "Bob cannot delete it")
            assertEquals("[]", call(base, "GET", "/notes", token = bob).body.trim(), "Bob's list is empty")
            assertEquals(200, call(base, "GET", "/notes/$noteId", token = access).status, "Ann still has it")

            // refresh: a refresh token gives a new pair; an access token is not accepted as a refresh token
            val refreshed = call(base, "POST", "/auth/refresh", """{"refreshToken":"$refresh"}""")
            assertEquals(201, refreshed.status, refreshed.body)
            assertEquals(401, call(base, "POST", "/auth/refresh", """{"refreshToken":"$access"}""").status, "an access token cannot refresh")

            assertEquals(200, call(base, "DELETE", "/notes/$noteId", token = access).status)
            assertEquals(404, call(base, "GET", "/notes/$noteId", token = access).status, "a deleted note is gone")

            assertTrue(signup.headers.firstValue("x-content-type-options").isPresent, "security headers are on")
        } finally { server.stop(); app.close() }
    }
}
