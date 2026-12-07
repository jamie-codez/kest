package tutorials.servicesmodule

import io.kest.core.Kest
import io.kest.http.client.HttpClientService
import io.kest.mailer.MailerService
import io.kest.queue.QueueService
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.test.assertNotNull

class AppServicesTest {
    @Test fun `importing one configurable module configures mail, HTTP and the queue`() {
        assumeTrue(try { Socket().use { it.connect(InetSocketAddress("localhost", 56379), 500); true } } catch (e: Exception) { false }, "redis is not running (tools/test-infra.sh up brokers)")
        Kest.create<AppServicesApp>().use { c ->
            assertNotNull(c.getOrNull(MailerService::class))
            assertNotNull(c.getOrNull(HttpClientService::class))
            assertNotNull(c.getOrNull(QueueService::class))
        }
    }
}
