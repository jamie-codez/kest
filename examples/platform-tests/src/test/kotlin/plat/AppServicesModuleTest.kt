package plat

import io.kest.core.ConfigurableModule
import io.kest.core.DynamicModule
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.client.HttpClientModule
import io.kest.http.client.HttpClientService
import io.kest.mailer.MailerModule
import io.kest.mailer.MailerService
import io.kest.queue.QueueModule
import io.kest.queue.QueueService
import io.kest.queue.redis.RedisQueueStore
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import kotlin.test.*

/** Mail, HTTP and a Redis-backed queue in one configurable object, imported by name: `imports: [MailerModule.forRoot(...), ...]` in NestJS. */
@Module object AppServices : ConfigurableModule {
    override fun definition(): DynamicModule = DynamicModule.create(AppServices::class) {
        imports(
            MailerModule.forRoot { host = "localhost"; port = 51025 },
            HttpClientModule.forRoot { baseUrl = "http://localhost:51025" },
            QueueModule.forRoot { store = RedisQueueStore("localhost", 56379, "svc:") },
        )
    }
}

@Module(imports = [AppServices::class])
class AppServicesRoot

class AppServicesModuleTest {
    @Test fun `mail, HTTP and a Redis queue are configured by importing one object`() {
        assumeTrue(try { java.net.Socket().use { it.connect(java.net.InetSocketAddress("localhost", 56379), 500) }; true } catch (e: Exception) { false }, "redis is not running")
        Kest.create<AppServicesRoot>().use { c ->
            assertNotNull(c.getOrNull(MailerService::class), "MailerModule.forRoot is configured")
            assertNotNull(c.getOrNull(HttpClientService::class), "HttpClientModule.forRoot is configured")
            assertNotNull(c.getOrNull(QueueService::class), "QueueModule.forRoot is configured")
        }
    }
}
