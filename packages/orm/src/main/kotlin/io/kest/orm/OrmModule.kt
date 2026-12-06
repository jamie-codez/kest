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

        /**
         * NestJS `TypeOrmModule.forFeature([User, Order])`: registers the repository of each entity under [repositoryToken] and exports those
         * tokens to the importing module, so `@InjectRepository(User::class)` there finds the repository registered here. The kind follows the
         * data source: a `Repository<T>` on SQL, a `MongoRepository<T>` on MongoDB. The entity's own `@Entity(connection = ...)` is used unless
         * [connection] names another one. An annotation cannot call a function, so the call sits in a configurable module:
         * ```
         * @Module object UserRepositories : ConfigurableModule {
         *     override fun definition() = OrmModule.forFeature(User::class, Order::class)
         * }
         * @Module(imports = [UserRepositories::class], providers = [UserService::class])
         * class UsersModule
         * ```
         * Without it, `@InjectRepository` still builds the repository itself, so existing code keeps working.
         */
        @JvmStatic
        fun forFeature(vararg entities: kotlin.reflect.KClass<*>, connection: String = ""): DynamicModule = DynamicModule(
            module = OrmModule::class,
            providers = entities.map { entity ->
                ProviderDef(type = Any::class, token = repositoryToken(entity, connection), factory = { r ->
                    val orm = r.get(Orm::class)
                    orm.connection(orm.resolveConnection(connection.ifBlank { entityConnectionOf(entity) })).repositoryFor(orm, entityMetaOf(entity))
                })
            },
            global = false,
            exportTokens = entities.map { repositoryToken(it, connection) },
        )

        /**
         * NestJS `TypeOrmModule.forRoot({ ... })` with typed options, one per datasource:
         * ```
         * OrmModule.forRoot(DataSourceOptions(type = DatabaseType.POSTGRES, host = "localhost", username = "app", password = "secret", database = "app"))
         * ```
         */
        @JvmStatic
        fun forRoot(vararg dataSources: DataSourceOptions): DynamicModule = forRoot { dataSources.forEach { dataSource(it) } }

        /** Java: `OrmModule.forRoot(b -> b.postgres("main", url, user, pw, 10))`. */
        @JvmStatic
        fun forRoot(configure: java.util.function.Consumer<Orm.Builder>): DynamicModule = forRoot { configure.accept(this) }
    }
}
