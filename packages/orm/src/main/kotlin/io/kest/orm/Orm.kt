package io.kest.orm

import io.kest.core.OnShutdown

/**
 * Holds every database the application talks to, by name. Several can be open at once, of different kinds:
 * ```
 * val orm = Orm {
 *     postgres("main", "jdbc:postgresql://localhost/app", user = "app", password = "...")
 *     mysql("reports", "jdbc:mysql://localhost/reports", user = "ro", password = "...")
 *     mongo("events", "mongodb://localhost", database = "events")
 * }
 * ```
 * Each plugin (orm-postgres, orm-mysql, orm-mongo) adds its own builder function. Provide it with
 * `Kest.run<AppModule> { override<Orm>(orm) }`; repositories bind to a connection with `@Repository(connection = "main")`.
 */
@io.kest.core.Provided
class Orm private constructor(
    private val stores: Map<String, Datastore>,
    private val caches: Map<String, QueryResultCache>,
) : OnShutdown, AutoCloseable {

    /** What repositories write through: connections with a query cache drop its results after each write. [connection] returns the plain store. */
    private val writers: Map<String, Datastore> = stores.mapValues { (name, store) -> caches[name]?.let { CachingWrites(store, it) } ?: store }

    class Builder {
        @PublishedApi internal val stores = LinkedHashMap<String, Datastore>()
        @PublishedApi internal val queryCaches = LinkedHashMap<String, QueryCacheOptions>()

        /** Create missing tables / collections as repositories start (like TypeORM `synchronize`). For development; use migrations in production. */
        var synchronize: Boolean = false

        /** Connections written with `postgres(...)`, `mysql(...)` or `mongo(...)`, which become datastores when the `Orm` is built. */
        internal val pending = ArrayList<DatabaseSettings>()

        /** `postgres("main", "jdbc:postgresql://localhost/app", user = "app", password = "secret")`. Needs the `orm-postgres` artifact. */
        @JvmOverloads
        fun postgres(name: String, url: String, user: String? = null, password: String? = null, poolSize: Int = 10) {
            pending += DatabaseSettings("postgres", name, url, user, password, poolSize)
        }

        /** `mysql("reports", "jdbc:mysql://localhost/reports", user = "ro", password = "secret")`. Needs the `orm-mysql` artifact. */
        @JvmOverloads
        fun mysql(name: String, url: String, user: String? = null, password: String? = null, poolSize: Int = 10) {
            pending += DatabaseSettings("mysql", name, url, user, password, poolSize)
        }

        /** `mongo("events", "mongodb://localhost:27017/?replicaSet=rs0", database = "events")`. Needs the `orm-mongo` artifact. */
        @JvmOverloads
        fun mongo(name: String, uri: String, database: String, transactions: Boolean = true) {
            pending += DatabaseSettings("mongo", name, uri, database = database, transactions = transactions)
        }

        /** NestJS `TypeOrmModule.forRoot({ type, host, ... })`: a connection from its typed options, see [DataSourceOptions]. */
        fun dataSource(options: DataSourceOptions) {
            pending += options.toSettings()
        }

        /** What database plugins call to add a datastore they built themselves. */
        fun add(store: Datastore) {
            if (stores.put(store.name, store) != null) throw OrmException("Two connections are named '${store.name}'")
        }

        /**
         * Caches the results of the `@QueryCache` methods of connection [connection], like TypeORM's `cache` option. The provider is the
         * [QueryCacheOptions.store]. Configure it once per connection. The connection must be added to the same Orm (checked when it is built).
         */
        fun queryCache(connection: String = DEFAULT, configure: QueryCacheOptions.() -> Unit = {}) {
            if (queryCaches.put(connection, QueryCacheOptions().apply(configure)) != null) throw OrmException("Connection '$connection' has two query caches")
        }
    }

    val connections: Set<String> get() = stores.keys

    /**
     * The query cache of [connection]: [QueryResultCache.remove] and [QueryResultCache.clear] drop cached results. Throws when the
     * connection has none configured (see [Builder.queryCache]).
     */
    fun queryResultCache(connection: String = DEFAULT): QueryResultCache {
        val name = resolveConnection(connection)
        return caches[name] ?: throw OrmException("Connection '$name' has no query cache. Add queryCache(\"$name\") { } to Orm { }")
    }

    internal fun cacheOrNull(name: String): QueryResultCache? = caches[name]
    internal fun writerFor(name: String): Datastore = writers[name] ?: connection(name)

    /** [name], or when empty the application's only connection (or the one called `default`). */
    fun resolveConnection(name: String): String = when {
        name.isNotEmpty() -> name
        DEFAULT in stores -> DEFAULT
        stores.size == 1 -> stores.keys.first()
        else -> throw OrmException("There is more than one connection (${stores.keys.joinToString()}): say which one, with @InjectRepository(Entity::class, \"name\") or @Entity(connection = \"name\")")
    }

    fun connection(name: String = DEFAULT): Datastore = stores[name]
        ?: throw OrmException("No connection named '$name'. Configured: ${stores.keys.joinToString().ifEmpty { "none" }}")

    /** Runs [block] in one atomic transaction on connection [name]. Nested calls on the same connection join it. */
    fun <R> transaction(name: String = DEFAULT, block: () -> R): R = connection(name).transaction(block)

    fun <R> transaction(name: String = DEFAULT, options: TransactionOptions, block: () -> R): R = connection(name).transaction(options, block)

    /** A [QueryRunner] holding one connection of [name] (default: the default connection). Release it when done. */
    fun queryRunner(name: String = DEFAULT): QueryRunner = connection(name).createQueryRunner()

    /** The transaction managers of every connection. */
    val transactions: TransactionManagers by lazy { TransactionManagers(this) }

    /** Creates missing tables / collections on every connection (development convenience, like TypeORM `synchronize`). */
    fun createSchema() = stores.values.forEach { it.createSchema() }

    override fun onShutdown() = close()
    override fun close() = stores.values.forEach { runCatching { it.close() } }.let { }

    companion object {
        const val DEFAULT = "default"
        operator fun invoke(configure: Builder.() -> Unit): Orm {
            val b = Builder().apply(configure)
            if (b.pending.isNotEmpty()) {
                val providers = java.util.ServiceLoader.load(DatastoreProvider::class.java).toList()
                for (settings in b.pending) {
                    val provider = providers.firstOrNull { it.kind == settings.kind }
                        ?: throw OrmException("No driver for ${settings.kind} connections (\"${settings.name}\"). Add the orm-${settings.kind} artifact to your dependencies.")
                    b.add(provider.create(settings).also { if (settings.synchronize) it.synchronize = true })
                }
            }
            b.stores.values.forEach { it.synchronize = b.synchronize || it.synchronize }
            b.queryCaches.keys.firstOrNull { it !in b.stores }?.let {
                throw OrmException("queryCache(\"$it\") names no connection. Configured: ${b.stores.keys.joinToString().ifEmpty { "none" }}")
            }
            return Orm(b.stores.toMap(), b.queryCaches.mapValues { (name, options) -> QueryResultCache(name, options) })
        }
    }
}
