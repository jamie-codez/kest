package ms

import io.kest.core.Injectable
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.Codec
import io.kest.json.jackson.JacksonJsonModule
import io.kest.microservices.*
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Where the events a service has seen are kept. A provider like any other, so the handler gets it by injection. */
@Injectable class SeenLog {
    val names = CopyOnWriteArrayList<String>()
}

/** No `@Handler` here: an injectable service that answers messages and receives events, as a NestJS provider can. */
@Injectable class GreetingService(private val seen: SeenLog) {
    @MessagePattern("greet.hello") fun hello(name: String) = "hi $name"
    @EventPattern("greet.seen") fun seen(name: String) { seen.names += name }
}

@Module(imports = [JacksonJsonModule::class], providers = [SeenLog::class, GreetingService::class])
class GreetingModule

class InjectableHandlerTest {
    @Test fun `an injectable class answers messages and receives events`() {
        val app = Kest.create<GreetingModule>()
        val tcp = TcpServer(0, "127.0.0.1")
        val running = app.microservice(tcp)
        val client = ClientProxy(TcpClient("127.0.0.1", tcp.boundPort), { app.get(Codec::class) }, Duration.ofSeconds(5))
        try {
            assertEquals("hi bob", client.send<String>("greet.hello", "bob"), "the message reaches the injectable's pattern")

            client.emit("greet.seen", "bob")
            val deadline = System.currentTimeMillis() + 5_000
            while (app.get(SeenLog::class).names.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(20)
            assertTrue("bob" in app.get(SeenLog::class).names, "the event reaches the injectable's event pattern, and its dependency is injected")
        } finally { client.close(); running.close(); app.close() }
    }
}
