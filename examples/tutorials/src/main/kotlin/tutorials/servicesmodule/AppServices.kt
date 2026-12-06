package tutorials.servicesmodule

import io.kest.core.ConfigurableModule
import io.kest.core.DynamicModule
import io.kest.core.Module
import io.kest.http.client.HttpClientModule
import io.kest.mailer.MailerModule
import io.kest.queue.QueueModule
import io.kest.queue.redis.RedisQueueStore

// NestJS "Importing feature modules": mail, an HTTP client and a Redis-backed queue are configured in one configurable module,
// the way `imports: [MailerModule.forRoot(...), HttpModule.register(...), BullModule.forRoot(...)]` reads in NestJS.

@Module object AppServices : ConfigurableModule {
    override fun definition(): DynamicModule = DynamicModule.create(AppServices::class) {
        imports(
            MailerModule.forRoot { host = "localhost"; port = 51025 },
            HttpClientModule.forRoot { baseUrl = "http://localhost:51025" },
            QueueModule.forRoot { store = RedisQueueStore("localhost", 56379, "tutorial:") },
        )
    }
}

@Module(imports = [AppServices::class])
class AppServicesApp
