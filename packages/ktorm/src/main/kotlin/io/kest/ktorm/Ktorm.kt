package io.kest.ktorm

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import io.kest.core.DynamicModule
import io.kest.core.Module
import io.kest.core.OnApplicationShutdown
import io.kest.core.ProviderDef
import io.kest.core.Resolver
import org.ktorm.database.Database
import org.ktorm.database.SqlDialect
import org.ktorm.logging.ConsoleLogger
import org.ktorm.logging.LogLevel

/**
 * Where the database is and how the connection pool is sized. `url` is a JDBC url, for example `jdbc:postgresql://localhost/app`.
 * The SQL dialect (what Ktorm writes for pagination, for example) is detected from the `ktorm-support-*` artifact on the classpath;
 * set [dialect] when more than one is present.
 */
class KtormOptions {
    var url: String = ""
    var user: String? = null
    var password: String? = null
    var poolSize: Int = 10
    /** Print each SQL statement, with its parameters, to the console. */
    var logSql: Boolean = false
    /** An explicit dialect, such as `PostgreSqlDialect()` from `ktorm-support-postgresql`. Null detects it from the classpath. */
    var dialect: SqlDialect? = null
}

/** The pool and the Ktorm [database] built on it. Closed when the application shuts down. Provided by [KtormModule]. */
@io.kest.core.Provided
class KtormService(options: KtormOptions) : OnApplicationShutdown, AutoCloseable {
    private val pool = HikariDataSource(HikariConfig().apply {
        jdbcUrl = options.url
        username = options.user
        password = options.password
        maximumPoolSize = options.poolSize
        poolName = "kest-ktorm"
    })
    private val logger = if (options.logSql) ConsoleLogger(LogLevel.DEBUG) else org.ktorm.logging.NoOpLogger
    val database: Database = options.dialect?.let { Database.connect(pool, dialect = it, logger = logger) } ?: Database.connect(pool, logger = logger)

    override fun onApplicationShutdown(signal: String?) = close()
    override fun close() = pool.close()
}

/**
 * Ktorm as a module: `KtormModule.register { url = "jdbc:h2:mem:app"; poolSize = 5 }`. Inject [Database] for queries, or [KtormService]
 * for the pool itself. Tables are plain Kotlin objects (see the tutorial), and transactions are `database.useTransaction { }`.
 */
@Module(global = true)
class KtormModule {
    companion object {
        @JvmStatic fun register(configure: KtormOptions.() -> Unit): DynamicModule = forRoot(configure)
        @JvmStatic fun register(configure: java.util.function.Consumer<KtormOptions>): DynamicModule = forRoot { configure.accept(this) }
        @JvmStatic fun registerAsync(configure: KtormOptions.(Resolver) -> Unit): DynamicModule = forRootAsync(configure)

        @JvmStatic fun forRoot(configure: KtormOptions.() -> Unit = {}): DynamicModule {
            val service = KtormService(KtormOptions().apply(configure))
            return DynamicModule(KtormModule::class, listOf(
                ProviderDef(type = KtormService::class, factory = { service }),
                ProviderDef(type = Database::class, factory = { service.database }),
            ))
        }
        @JvmStatic fun forRoot(configure: java.util.function.Consumer<KtormOptions>): DynamicModule = forRoot { configure.accept(this) }

        @JvmStatic fun forRootAsync(configure: KtormOptions.(Resolver) -> Unit): DynamicModule =
            DynamicModule.async(KtormModule::class, listOf(KtormService::class, Database::class)) { r -> forRoot { configure(r) } }
        @kotlin.jvm.JvmName("typedAsync")
        inline fun <reified A : Any> forRootAsync(crossinline configure: KtormOptions.(A) -> Unit): DynamicModule = forRootAsync { r -> configure(r.get(A::class)) }
    }
}
