package plat

import io.kest.core.Module
import io.kest.graphql.Query
import io.kest.graphql.Resolver
import io.kest.graphql.Subscription
import io.kest.graphql.Topics
import io.kest.graphql.useGraphQL
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.*
import org.reactivestreams.Publisher
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.util.concurrent.CompletionStage
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.*
import org.junit.jupiter.api.Test

data class SubscribedOrder(val id: String, val name: String)

@Resolver class OrderEvents(private val topics: Topics) {
    @Query fun ping(): String = "pong"
    @Subscription fun orderCreated(): Publisher<SubscribedOrder> = topics.publisher("orders")
}

@Module(imports = [JacksonJsonModule::class], providers = [Topics::class], controllers = [OrderEvents::class])
class OrderApp

class GraphQLTransportSubscriptionTest {
    /** A `graphql-transport-ws` client: every text frame the server sends goes into [inbox], as a whole message. */
    private class Gql(port: Int) {
        val inbox = LinkedBlockingQueue<String>()
        private val ws: WebSocket = HttpClient.newHttpClient().newWebSocketBuilder().subprotocols("graphql-transport-ws")
            .buildAsync(URI("ws://127.0.0.1:$port/graphql"), object : WebSocket.Listener {
                private val buf = StringBuilder()
                override fun onText(w: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
                    buf.append(data)
                    if (last) { inbox.add(buf.toString()); buf.setLength(0) }
                    w.request(1)
                    return null
                }
                override fun onOpen(w: WebSocket) { w.request(1) }
            }).get(5, TimeUnit.SECONDS)
        fun send(message: String) { ws.sendText(message, true).get(5, TimeUnit.SECONDS) }
        /** The next message that contains [type] (other messages are kept for later calls). */
        fun until(type: String, ms: Long = 5000): String {
            val end = System.currentTimeMillis() + ms
            val skipped = mutableListOf<String>()
            while (true) {
                val m = inbox.poll(maxOf(1, end - System.currentTimeMillis()), TimeUnit.MILLISECONDS) ?: error("no '$type' message within $ms ms; skipped $skipped")
                if (m.contains("\"type\":\"$type\"")) { inbox.addAll(skipped); return m }
                skipped += m
            }
        }
        fun close() { runCatching { ws.sendClose(1000, "bye") } }
    }

    @Test fun `a subscription receives each event published to its topic, over graphql-transport-ws`() {
        val module = Testing.createModule<OrderApp>()
        val server = module.startHttp(NettyHttpAdapter(0)) { useGraphQL { } }
        val client = Gql(server.port)
        try {
            client.send("""{"type":"connection_init"}""")
            client.until("connection_ack")

            client.send("""{"id":"1","type":"subscribe","payload":{"query":"subscription { orderCreated { id name } }"}}""")
            val topics = module.get<Topics>()
            val deadline = System.currentTimeMillis() + 5000
            while (topics.subscribers("orders") == 0 && System.currentTimeMillis() < deadline) Thread.sleep(10)
            assertEquals(1, topics.subscribers("orders"), "the subscription is listening on its topic")

            topics.publish("orders", SubscribedOrder("7", "book"))
            val next = client.until("next")
            assertTrue("\"id\":\"1\"" in next, next)
            assertTrue("\"orderCreated\"" in next && "\"name\":\"book\"" in next, next)

            topics.publish("orders", SubscribedOrder("8", "lamp"))
            assertTrue("\"name\":\"lamp\"" in client.until("next"), "every event is pushed, not only the first")
        } finally {
            client.close()
            module.close()
        }
    }
}
