package tutorials.booking

import io.kest.http.jdk.JdkHttpAdapter
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Bookings over HTTP: a slot is taken once, touching ends do not clash, and a cancelled slot is free again. */
class BookingsTest {
    private val http = HttpClient.newHttpClient()

    private fun call(base: String, method: String, path: String, json: String? = null): Pair<Int, String> {
        val b = HttpRequest.newBuilder(URI("$base$path"))
            .method(method, if (json == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(json))
        if (json != null) b.header("content-type", "application/json")
        val r = http.send(b.build(), HttpResponse.BodyHandlers.ofString())
        return r.statusCode() to r.body()
    }

    @Test fun `bookings may not overlap, touching is fine, and a cancelled slot frees up`() {
        val app = bookingApp()
        val server = app.serveBookings(JdkHttpAdapter(0))
        val base = "http://localhost:${server.port}"
        try {
            assertTrue(call(base, "GET", "/rooms").second.contains("Blue room"))
            val nine = 9 * 3600L
            val ten = 10 * 3600L

            val first = call(base, "POST", "/rooms/1/bookings", """{"guest":"ada","startsAt":$nine,"endsAt":$ten}""")
            assertEquals(201, first.first, first.second)
            val id = Regex("\"id\":(\\d+)").find(first.second)!!.groupValues[1]

            assertEquals(409, call(base, "POST", "/rooms/1/bookings", """{"guest":"grace","startsAt":${nine + 1800},"endsAt":${ten + 1800}}""").first,
                "half an hour into ada's slot is a clash")
            assertEquals(201, call(base, "POST", "/rooms/1/bookings", """{"guest":"grace","startsAt":$ten,"endsAt":${ten + 3600}}""").first,
                "a booking that starts when another ends is fine")
            assertEquals(201, call(base, "POST", "/rooms/2/bookings", """{"guest":"grace","startsAt":$nine,"endsAt":$ten}""").first,
                "the other room is free at the same time")

            assertEquals(400, call(base, "POST", "/rooms/1/bookings", """{"guest":"x","startsAt":$ten,"endsAt":$nine}""").first, "ending before starting is a 400")
            assertEquals(404, call(base, "POST", "/rooms/99/bookings", """{"guest":"x","startsAt":$nine,"endsAt":$ten}""").first)

            val listed = call(base, "GET", "/rooms/1/bookings").second
            assertEquals(2, Regex("\"guest\"").findAll(listed).count(), listed)

            assertEquals(200, call(base, "DELETE", "/bookings/$id").first)
            assertEquals(201, call(base, "POST", "/rooms/1/bookings", """{"guest":"linus","startsAt":$nine,"endsAt":$ten}""").first,
                "once ada cancels, the nine o'clock slot is free")
            assertEquals(404, call(base, "DELETE", "/bookings/$id").first)
            assertFalse(call(base, "GET", "/rooms/1/bookings").second.contains("\"guest\":\"ada\""))
        } finally {
            server.stop()
            app.close()
        }
    }
}
