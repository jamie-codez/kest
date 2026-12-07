package io.kest.orm

/**
 * One connection as written in `Orm { postgres(...) }`: the kind of database and its settings. Core keeps these for every kind, so
 * the configuration is the same whichever driver artifact is on the classpath. A driver turns them into a [Datastore].
 */
class DatabaseSettings(
    /** The database kind, which picks the [DatastoreProvider]: "postgres", "mysql" or "mongo". */
    val kind: String,
    val name: String,
    val url: String,
    val user: String? = null,
    val password: String? = null,
    val poolSize: Int = 10,
    /** MongoDB only: the database inside the server. */
    val database: String? = null,
    /** MongoDB only: whether writes may join a multi-document transaction. */
    val transactions: Boolean = true,
    /** Creates the missing tables or collections for this connection at start-up. */
    val synchronize: Boolean = false,
)

/**
 * What a driver artifact provides for one database kind. Each driver registers its provider under
 * `META-INF/services/io.kest.orm.DatastoreProvider`, and `Orm { }` finds it on the classpath. Core has the configuration for every kind;
 * the driver supplies the connection.
 */
interface DatastoreProvider {
    /** The kind this provider serves, e.g. "postgres". */
    val kind: String

    fun create(settings: DatabaseSettings): Datastore
}
