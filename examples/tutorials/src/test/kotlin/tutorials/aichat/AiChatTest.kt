package tutorials.aichat

import io.kest.ai.ChatMessage
import io.kest.ai.FakeChatModel
import io.kest.ai.Role
import io.kest.http.jdk.JdkHttpAdapter
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The agent calls the order tool, answers from its result, and the next message in the same conversation sees the history. */
class AiChatTest {
    private val http = HttpClient.newHttpClient()

    private fun send(base: String, path: String, json: String? = null): Pair<Int, String> {
        val b = HttpRequest.newBuilder(URI("$base$path")).header("content-type", "application/json")
            .method(if (json == null) "GET" else "POST", if (json == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(json))
        val r = http.send(b.build(), HttpResponse.BodyHandlers.ofString())
        return r.statusCode() to r.body()
    }

    @Test fun `the agent uses the order tool, and a conversation keeps its history`() {
        val model = FakeChatModel.scripted(
            FakeChatModel.call("order_status", mapOf("orderId" to "A-100")),
            FakeChatModel.text("Your order A-100 has shipped and arrives tomorrow."),
            FakeChatModel.text("Yes, that is the one you asked about."),
        )
        val app = aiChatApp(model)
        val server = app.serveAiChat(JdkHttpAdapter(0))
        val base = "http://localhost:${server.port}"
        try {
            val first = send(base, "/conversations/c1/messages", """{"message":"Where is order A-100?"}""")
            assertEquals(201, first.first, first.second)
            assertTrue(first.second.contains("has shipped and arrives tomorrow"), first.second)
            assertTrue(first.second.contains("\"toolsUsed\":[\"order_status\"]"), first.second)

            // the tool's answer went back to the model before its final reply
            val toolResult = model.requests[1].messages.single { it.role == Role.TOOL }
            assertEquals("Order A-100 is shipped, arriving tomorrow", toolResult.content)

            val second = send(base, "/conversations/c1/messages", """{"message":"Is that the one I asked about?"}""")
            assertTrue(second.second.contains("Yes, that is the one"), second.second)
            val seenBySecond = model.requests.last().messages.map { it.content }
            assertTrue("Where is order A-100?" in seenBySecond, "the second request carries the first question")

            val transcript = send(base, "/conversations/c1/messages").second
            assertTrue(transcript.contains("\"role\":\"user\"") && transcript.contains("\"role\":\"assistant\""), transcript)
            assertTrue(!transcript.contains("\"role\":\"tool\""), "tool results stay out of the transcript")

            assertEquals(400, send(base, "/conversations/c1/messages", """{"message":""}""").first)
        } finally {
            server.stop()
            app.close()
        }
    }
}
