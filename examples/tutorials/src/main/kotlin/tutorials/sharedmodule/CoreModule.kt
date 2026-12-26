package tutorials.sharedmodule

import io.kest.config.ConfigModule
import io.kest.config.ConfigService
import io.kest.core.*
import io.kest.ktorm.KtormModule
import io.kest.security.JwtModule
import java.util.concurrent.CopyOnWriteArrayList

// One module that gathers the parts every feature needs: configuration, JWT, the database and an audit log.
// The application imports CoreModule once, in AppModule. Feature modules below it use these parts without importing anything.

/** Records what happened in the application, and writes it to the log. A provider of CoreModule, so every module shares one instance. `@Provided` tells the compiler that CoreModule supplies it at run time, so feature modules can inject it. */
@Provided
class AuditLog {
    private val log = Logger("Audit")
    private val recorded = CopyOnWriteArrayList<String>()

    fun record(event: String) {
        recorded += event
        log.log(event)
    }

    fun events(): List<String> = recorded.toList()
}

/**
 * Makes the shared parts available to the whole application. `global = true` means every module can inject what this module exports
 * without importing it, and `exports` lists the modules it re-exports: a module class in `exports` passes on what that module registered.
 *
 * The configuration values have defaults so the tutorial runs anywhere. In production set `JWT_SECRET` and `DATABASE_URL` in the
 * environment or in `.env`.
 */
@Module
object CoreModule : ConfigurableModule {
    override fun definition(): DynamicModule = DynamicModule.create(CoreModule::class) {
        global = true
        imports(
            ConfigModule.forRoot(),
            JwtModule.registerAsync { r -> secret = r.get(ConfigService::class).get("JWT_SECRET", "tutorial-secret-that-is-long-enough-for-hs256") },
            KtormModule.registerAsync { r -> url = r.get(ConfigService::class).get("DATABASE_URL", "jdbc:h2:mem:shared;DB_CLOSE_DELAY=-1") },
        )
        provide(AuditLog::class) { AuditLog() }
        exports(ConfigModule::class, JwtModule::class, KtormModule::class, AuditLog::class)
    }
}
