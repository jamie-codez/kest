package io.kest.orm

import io.kest.core.DynamicModule
import io.kest.core.Module
import io.kest.core.ProviderDef

/**
 * The ORM as a module, like NestJS `TypeOrmModule`. Import it, and configure the databases at startup:
 * ```
 * @Module(imports = [OrmModule::class], providers = [UserRepository::class])
 * class AppModule
 *
 * Kest.run<AppModule> {
 *     import(OrmModule.forRoot {
 *         postgres("main", "jdbc:postgresql://localhost/app", "app", "secret")
 *         mongo("events", "mongodb://localhost", database = "events")
 *     })
 * }
 * ```
 * [Orm] then becomes injectable everywhere; repositories bind to a connection with `@Repository("main")`.
 */
@Module(global = true)
class OrmModule {
    companion object {
        @JvmStatic fun register(configure: Orm.Builder.() -> Unit): DynamicModule = forRoot(configure)
        @JvmStatic fun register(configure: java.util.function.Consumer<Orm.Builder>): DynamicModule = forRoot(configure)
        @JvmStatic fun registerAsync(configure: Orm.Builder.(io.kest.core.Resolver) -> Unit): DynamicModule = forRootAsync(configure)
        @JvmStatic
        fun forRoot(configure: Orm.Builder.() -> Unit): DynamicModule {
            val orm = Orm(configure)
            val defs = arrayListOf(
                ProviderDef(type = Orm::class, factory = { orm }),
                ProviderDef(type = TransactionManagers::class, factory = { orm.transactions }),
            )
            // `TransactionManager` itself is the manager of the only connection (or the one called "default"); with several named connections, ask TransactionManagers for one
            if (Orm.DEFAULT in orm.connections || orm.connections.size == 1) defs += ProviderDef(type = TransactionManager::class, factory = { orm.transactions.get() })
            return DynamicModule(OrmModule::class, defs)
        }

        /**
         * Connections whose settings come from other providers, like NestJS `TypeOrmModule.forRootAsync({ inject: [ConfigService], useFactory })`:
         * ```
         * OrmModule.forRootAsync { r ->
         *     val config = r.get(ConfigService::class)
         *     synchronize = config.getBoolean("db.sync", false)
         *     postgres("main", config.getOrThrow("db.url"), config.getOrThrow("db.user"), config.getOrThrow("db.password"))
         * }
         * ```
         * Only [Orm] and [TransactionManagers] are provided this way (the one-connection `TransactionManager` shortcut needs `forRoot`).
         */
        @JvmStatic fun forRootAsync(configure: Orm.Builder.(io.kest.core.Resolver) -> Unit): DynamicModule =
            DynamicModule.async(OrmModule::class, listOf(Orm::class, TransactionManagers::class)) { r -> forRoot { configure(r) } }

        /** `forRootAsync { config: ConfigService -> ... }`: one injected provider, typed. */
        @kotlin.jvm.JvmName("typedAsync")
        inline fun <reified A : Any> forRootAsync(crossinline configure: Orm.Builder.(A) -> Unit): DynamicModule = forRootAsync { r -> configure(r.get(A::class)) }

        /** Java: `OrmModule.forRoot(b -> Postgres.postgres(b, "main", url, user, pw, 10))`. */
        @JvmStatic
        fun forRoot(configure: java.util.function.Consumer<Orm.Builder>): DynamicModule = forRoot { configure.accept(this) }
    }
}
