package io.kest.orm.sql

import io.kest.orm.*

/**
 * The repository of an entity on a SQL data source (PostgreSQL, MySQL): TypeORM's `Repository<T>`. Inject it with `@InjectRepository(User::class, "main")`.
 * Besides the `CrudRepository` and `EntityRepository` methods it can run SQL for the entity.
 */
interface Repository<T : Any> : EntityRepository<T> {
    /** Runs a SELECT that returns the entity's columns, with `?` placeholders: `users.query("select * from users where age > ?", 30)`. */
    fun query(sql: String, vararg args: Any?): List<T>
    /** Runs an INSERT, UPDATE or DELETE; returns the number of rows changed. */
    fun execute(sql: String, vararg args: Any?): Long
    /** The data source, for anything the repository does not cover (`SqlDatastore.executeDdl`, `nativeScalarText`...). */
    val datastore: SqlDatastore
}

internal class SqlRepository<T : Any>(override val datastore: SqlDatastore, meta: EntityMeta<T>, orm: Orm) : GenericRepository<T>(datastore, meta, orm), Repository<T> {
    override fun query(sql: String, vararg args: Any?): List<T> = datastore.nativeQuery(meta, sql, arrayOf(*args))
    override fun execute(sql: String, vararg args: Any?): Long = datastore.nativeUpdate(sql, arrayOf(*args))
}

/** Used by generated code for `@InjectRepository(Entity::class, "conn") Repository<Entity>`. */
object SqlRepositories {
    @JvmStatic fun <T : Any> of(orm: Orm, meta: EntityMeta<T>, connection: String): Repository<T> =
        RepositoryCache.get(orm, meta, connection, "sql") { store ->
            val sql = store as? SqlDatastore ?: throw OrmException("Connection '${orm.resolveConnection(connection)}' is not a SQL database, so ${meta.type.simpleName} cannot be a Repository<T> there. For MongoDB inject a MongoRepository<T>.")
            SqlRepository(sql, meta, orm)
        }
}
