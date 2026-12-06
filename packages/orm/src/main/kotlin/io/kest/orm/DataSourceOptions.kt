package io.kest.orm

/** The kinds of database Kest has drivers for. Each one is served by an `orm-<kind>` artifact. */
enum class DatabaseType(val kind: String, val defaultPort: Int?) {
    POSTGRES("postgres", 5432),
    MYSQL("mysql", 3306),
    MONGO("mongo", 27017),
}

/**
 * A connection as NestJS `TypeOrmModule.forRoot({ type, host, port, username, password, database, synchronize })` writes it:
 * ```
 * OrmModule.forRoot(DataSourceOptions(type = DatabaseType.MYSQL, host = "localhost", port = 3306,
 *     username = "root", password = "root", database = "test", synchronize = true))
 * ```
 * Entities are not listed: the processor finds every `@Entity` class, as the `entities` of TypeORM would. For a driver option that the
 * fields do not cover (`useSSL=false`), write the whole connection string in [url]; it then replaces `host` and `port`.
 */
data class DataSourceOptions @JvmOverloads constructor(
    val type: DatabaseType,
    /** The connection's name, used by `@Entity(connection = ...)`. The default connection is "default". */
    val name: String = Orm.DEFAULT,
    val host: String = "localhost",
    val port: Int? = null,
    val username: String? = null,
    val password: String? = null,
    /** The database or schema. MongoDB requires it. */
    val database: String? = null,
    /** Creates the missing tables or collections at start-up, like TypeORM `synchronize`. For development. */
    val synchronize: Boolean = false,
    /** Connections kept open for this datasource. */
    val poolSize: Int = 10,
    /** MongoDB only: whether writes may join a multi-document transaction. */
    val transactions: Boolean = true,
    /** The whole connection string, when the fields are not enough. */
    val url: String? = null,
) {
    init {
        require(type != DatabaseType.MONGO || url != null || database != null) { "A MongoDB datasource needs a database = \"...\"" }
        require(url != null || database != null) { "A ${type.kind} datasource needs a database, or a url" }
    }

    /** The settings a driver builds the connection from. */
    fun toSettings(): DatabaseSettings {
        val resolvedPort = port ?: type.defaultPort
        return when (type) {
            DatabaseType.POSTGRES, DatabaseType.MYSQL -> {
                val jdbc = if (type == DatabaseType.POSTGRES) "postgresql" else "mysql"
                DatabaseSettings(type.kind, name, url ?: "jdbc:$jdbc://$host:$resolvedPort/$database", username, password, poolSize, synchronize = synchronize)
            }
            DatabaseType.MONGO ->
                DatabaseSettings(type.kind, name, url ?: "mongodb://$host:$resolvedPort", username, password, poolSize,
                    database = database, transactions = transactions, synchronize = synchronize)
        }
    }
}
