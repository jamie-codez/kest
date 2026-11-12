package plat

import com.sun.net.httpserver.HttpServer
import io.kest.core.*
import io.kest.graphql.Query
import io.kest.graphql.Resolver
import io.kest.graphql.useGraphQL
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.sentry.*
import io.kest.testing.*
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.*

@Resolver class BrokenResolver { @Query fun broken(): String = throw IllegalStateException("resolver blew up") }
@Module(imports = [JacksonJsonModule::class], controllers = [BrokenResolver::class]) class SentryGqlApp

class SentryComponentsTest {
    private fun fakeSentry(inbox: LinkedBlockingQueue<String>): HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex -> inbox += String(ex.requestBody.readAllBytes()); ex.sendResponseHeaders(200, -1); ex.close() }; start()
    }
    private fun event(body: String) = Json.parseObject(body.trim().split("\n").last())

    @Test fun `errors from GraphQL and from a manual capture reach Sentry with their source, extra data and user`() {
        val inbox = LinkedBlockingQueue<String>(); val sentry = fakeSentry(inbox)
        val m = Testing.createModule<SentryGqlApp> { import(SentryModule.forRoot { dsn = "http://k@127.0.0.1:${sentry.address.port}/1" }) }
        val s = m.startHttp(NettyHttpAdapter(0)) { useGraphQL { schema = "type Query { broken: String! }" } }
        try {
            val r = s.post("/graphql", Json.stringify(mapOf("query" to "{ broken }"))).text
            assertTrue("Internal server error" in r && "resolver blew up" !in r, "the client sees a generic message: $r")
            val ev = event(inbox.poll(5, TimeUnit.SECONDS) ?: fail("nothing reached Sentry"))
            @Suppress("UNCHECKED_CAST") val tags = ev["tags"] as Map<String, String>
            assertEquals("graphql", tags["source"]); assertEquals("/broken", tags["path"])

            m.get<SentryReporter>().capture(RuntimeException("manual"), tags = mapOf("plan" to "pro"), extra = mapOf("orderId" to 42), user = mapOf("id" to "u1", "email" to "a@b.c"))
            val ev2 = event(inbox.poll(5, TimeUnit.SECONDS) ?: fail("the manual capture did not arrive"))
            assertEquals(mapOf("plan" to "pro"), ev2["tags"]); assertEquals("42", (ev2["extra"] as Map<*, *>)["orderId"].toString()); assertEquals(mapOf("id" to "u1", "email" to "a@b.c"), ev2["user"])
        } finally { m.close(); sentry.stop(0) }
        ErrorHooks.report(RuntimeException("after shutdown"), "test")      // the sink was removed on shutdown: nothing is sent, nothing throws
        assertNull(inbox.poll(500, TimeUnit.MILLISECONDS))
    }
}
