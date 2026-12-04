package tutorials.pm

import io.kest.http.jdk.JdkHttpAdapter
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.BlockingQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A board: a client subscribes to the event stream, changes are pushed to it, and a reconnect with Last-Event-ID gets what it missed. */
class ProjectBoardTest {
    private val http = HttpClient.newHttpClient()

    private fun call(base: String, method: String, path: String, json: String? = null): Pair<Int, String> {
        val b = HttpRequest.newBuilder(URI("$base$path")).header("content-type", "application/json")
            .method(method, if (json == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(json))
        val r = http.send(b.build(), HttpResponse.BodyHandlers.ofString())
        return r.statusCode() to r.body()
    }

    /** Reads the SSE lines of a stream in the background, so a test can wait for each event. */
    private class Stream(base: String, path: String, lastId: String? = null) {
        val lines: BlockingQueue<String> = LinkedBlockingQueue()
        private val req = HttpRequest.newBuilder(URI("$base$path")).header("accept", "text/event-stream").apply {
            if (lastId != null) header("last-event-id", lastId)
        }.build()
        private val response = HttpClient.newHttpClient().sendAsync(req, HttpResponse.BodyHandlers.ofLines()).get(5, TimeUnit.SECONDS)
        private val thread = Thread { response.body().forEach { lines.add(it) } }.apply { isDaemon = true; start() }

        /** The next `data:` payload with its `id:` and `event:`, as one string. */
        fun nextEvent(): String {
            val block = mutableListOf<String>()
            while (true) {
                val line = lines.poll(5, TimeUnit.SECONDS) ?: error("no event arrived; so far $block")
                if (line.isEmpty()) { if (block.any { it.startsWith("data:") }) return block.joinToString("\n"); continue }
                if (!line.startsWith(":")) block += line
            }
        }
    }

    @Test fun `changes are pushed to the board and a reconnect replays what was missed`() {
        val app = projectBoardApp()
        val server = app.serveBoard(JdkHttpAdapter(0))
        val base = "http://localhost:${server.port}"
        try {
            val project = Regex("\"id\":\"([^\"]+)\"").find(call(base, "POST", "/projects", """{"name":"Launch"}""").second)!!.groupValues[1]

            val board = Stream(base, "/projects/$project/events")
            val first = call(base, "POST", "/projects/$project/tasks", """{"title":"write copy"}""")
            assertEquals(201, first.first, first.second)
            val taskId = Regex("\"id\":\"(t-[^\"]+)\"").find(first.second)!!.groupValues[1]

            val created = board.nextEvent()
            assertTrue(created.contains("event: task.created") && created.contains("write copy"), created)

            call(base, "PATCH", "/projects/tasks/$taskId", """{"status":"doing"}""")
            val moved = board.nextEvent()
            assertTrue(moved.contains("event: task.updated") && moved.contains("\"status\":\"doing\""), moved)
            val lastSeen = Regex("id: (\\d+)").find(moved)!!.groupValues[1]

            // the browser drops off the board; two more changes happen while it is away
            call(base, "POST", "/projects/$project/tasks", """{"title":"ship it"}""")
            call(base, "PATCH", "/projects/tasks/$taskId", """{"status":"done"}""")

            val back = Stream(base, "/projects/$project/events", lastId = lastSeen)
            val replayed1 = back.nextEvent()
            val replayed2 = back.nextEvent()
            assertTrue(replayed1.contains("ship it") && replayed1.contains("event: task.created"), "the missed task comes back first: $replayed1")
            assertTrue(replayed2.contains("\"status\":\"done\""), "then the missed move: $replayed2")

            assertEquals(404, call(base, "GET", "/projects/nope/events").first, "an unknown project is refused before the stream opens")
            assertEquals(400, call(base, "POST", "/projects/$project/tasks", """{"title":""}""").first)
            assertEquals(400, call(base, "PATCH", "/projects/tasks/$taskId", """{"status":"blocked"}""").first, "only todo, doing or done")
        } finally {
            server.stop()
            app.close()
        }
    }
}
