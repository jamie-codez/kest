package tutorials.jobs

import io.kest.http.jdk.JdkHttpAdapter
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The report is accepted at once (202), a worker builds it, a failed attempt is retried, and the schedule keeps ticking. */
class JobsTest {
    private val http = HttpClient.newHttpClient()

    private fun call(base: String, method: String, path: String, json: String? = null): Pair<Int, String> {
        val b = HttpRequest.newBuilder(URI("$base$path"))
            .method(method, if (json == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(json))
        if (json != null) b.header("content-type", "application/json")
        val r = http.send(b.build(), HttpResponse.BodyHandlers.ofString())
        return r.statusCode() to r.body()
    }

    private fun awaitStatus(base: String, id: String, want: String): String {
        val deadline = System.currentTimeMillis() + 10_000
        while (true) {
            val body = call(base, "GET", "/reports/$id").second
            if (body.contains("\"status\":\"$want\"") || System.currentTimeMillis() > deadline) return body
            Thread.sleep(20)
        }
    }

    @Test fun `requests return at once, workers build them, and retries and the schedule run`() {
        val app = jobsApp()
        val server = app.serveJobs(JdkHttpAdapter(0))
        val base = "http://localhost:${server.port}"
        try {
            val accepted = call(base, "POST", "/reports", """{"owner":"ada"}""")
            assertEquals(202, accepted.first, accepted.second)
            val id = Regex("\"reportId\":\"([^\"]+)\"").find(accepted.second)!!.groupValues[1]
            assertTrue(awaitStatus(base, id, "ready").contains("\"status\":\"ready\""), "the worker builds the report")

            val flaky = call(base, "POST", "/reports", """{"owner":"flaky","attempts":3}""")
            val flakyId = Regex("\"reportId\":\"([^\"]+)\"").find(flaky.second)!!.groupValues[1]
            assertTrue(awaitStatus(base, flakyId, "ready").contains("\"status\":\"ready\""), "the second attempt succeeds")

            val housekeeping = app.get(Housekeeping::class)
            val until = System.currentTimeMillis() + 5_000
            while (housekeeping.ticks.get() < 3 && System.currentTimeMillis() < until) Thread.sleep(20)
            assertTrue(housekeeping.ticks.get() >= 3, "the scheduled sweep runs on its interval")

            assertEquals(404, call(base, "GET", "/reports/nope").first)
            assertEquals(400, call(base, "POST", "/reports", """{"owner":""}""").first, "a blank owner is refused before anything is queued")
        } finally {
            server.stop()
            app.close()
        }
    }
}
