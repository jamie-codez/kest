package io.kest.orm

/**
 * TypeORM's `@InjectRepository(User)`: asks for the repository of an entity on a data source, without declaring a repository interface.
 * ```
 * @Injectable
 * class UserService(
 *     @InjectRepository(User::class, "main") private val users: Repository<User>,              // SQL data source
 *     @InjectRepository(Event::class, "events") private val events: MongoRepository<Event>,    // MongoDB data source
 * )
 * ```
 * [connection] names the data source; empty means the one the entity is bound to with `@Entity(connection = ...)`, and then the application's only (or `default`) one.
 * The parameter type says which kind of data source is expected: `Repository<T>` (package `io.kest.orm.sql`) for PostgreSQL and MySQL, `MongoRepository<T>`
 * (package `io.kest.orm.mongo`) for MongoDB. Using the wrong one is an error that names the data source. The same entity may be injected from several data sources.
 */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.FIELD) @Retention(AnnotationRetention.RUNTIME)
annotation class InjectRepository(val entity: kotlin.reflect.KClass<*>, val connection: String = "")

/** What every injected repository offers, whatever the data source. It adds property-based finders to [CrudRepository], like TypeORM's `find`, `findOneBy`, `count`, `exists`. */
interface EntityRepository<T : Any> : CrudRepository<T, Any> {
    /** Rows where [property] equals [value]. */
    fun findBy(property: String, value: Any?): List<T>
    /** Rows where every property in [where] equals its value. */
    fun findBy(where: Map<String, Any?>): List<T>
    fun findOneBy(property: String, value: Any?): T?
    fun findOneBy(where: Map<String, Any?>): T?
    fun findByIds(ids: Collection<Any>): List<T>

    // ---- with an optional column list: the rows come back as Projections of [columns] (stored property names) ----
    /** Rows where [property] equals [value], as Projections of [columns]. */
    fun findBy(property: String, value: Any?, columns: List<String>): List<Projection<T>>
    /** Rows where every property in [where] equals its value, as Projections of [columns]. */
    fun findBy(where: Map<String, Any?>, columns: List<String>): List<Projection<T>>
    fun findOneBy(property: String, value: Any?, columns: List<String>): Projection<T>?
    fun findOneBy(where: Map<String, Any?>, columns: List<String>): Projection<T>?
    fun findByIds(ids: Collection<Any>, columns: List<String>): List<Projection<T>>
    /** A page of rows as Projections of [columns] (see [findPage]). */
    fun findPage(where: Map<String, Any?> = emptyMap(), orderBy: String? = null, descending: Boolean = false, limit: Int? = null, offset: Int? = null, columns: List<String>): List<Projection<T>>
    /** The rows of a page as Projections of [columns], and the total count of matching rows (see [findAndCount]). */
    fun findAndCount(where: Map<String, Any?> = emptyMap(), orderBy: String? = null, descending: Boolean = false, limit: Int? = null, offset: Int? = null, columns: List<String>): Pair<List<Projection<T>>, Long>
    fun countBy(where: Map<String, Any?>): Long
    fun existsBy(where: Map<String, Any?>): Boolean
    /** Deletes the rows that match (soft-deletes with a `@DeleteDate`); returns how many. */
    fun deleteBy(where: Map<String, Any?>): Long
    /** A page of rows: ordered by [orderBy] (`"name"`, descending when [descending]), skipping [offset] and returning at most [limit]. */
    fun findPage(where: Map<String, Any?> = emptyMap(), orderBy: String? = null, descending: Boolean = false, limit: Int? = null, offset: Int? = null): List<T>
    /** The rows of a page and the total count of matching rows, like TypeORM `findAndCount`. */
    fun findAndCount(where: Map<String, Any?> = emptyMap(), orderBy: String? = null, descending: Boolean = false, limit: Int? = null, offset: Int? = null): Pair<List<T>, Long>
}

/** The shared implementation of [EntityRepository]; the SQL and MongoDB repositories extend it. */
abstract class GenericRepository<T : Any>(store: Datastore, meta: EntityMeta<T>, orm: Orm?) : BaseRepository<T, Any>(store, meta, orm), EntityRepository<T> {
    private fun condition(where: Map<String, Any?>): Pair<Query, Array<Any?>> {
        val entries = where.entries.toList()
        entries.forEach { meta.column(it.key) }                      // a clear error for an unknown property
        val parts = entries.mapIndexed { i, e -> if (e.value == null) Cmp(e.key, Op.IS_NULL) else Cmp(e.key, Op.EQ, i) }
        val cond: Condition? = when (parts.size) { 0 -> null; 1 -> parts[0]; else -> And(parts) }
        return Query(cond) to entries.map { it.value }.toTypedArray()
    }
    override fun findBy(property: String, value: Any?) = findBy(mapOf(property to value))
    override fun findBy(where: Map<String, Any?>): List<T> = condition(where).let { (q, a) -> findWhere(q, *a) }
    override fun findOneBy(property: String, value: Any?) = findBy(property, value).firstOrNull()
    override fun findOneBy(where: Map<String, Any?>) = findBy(where).firstOrNull()
    override fun findByIds(ids: Collection<Any>): List<T> = if (ids.isEmpty()) emptyList() else findWhere(Query(Cmp(meta.idColumn.property, Op.IN, 0)), ids.toList())
    override fun countBy(where: Map<String, Any?>): Long = condition(where).let { (q, a) -> queryCount(q, a) }
    override fun existsBy(where: Map<String, Any?>): Boolean = condition(where).let { (q, a) -> queryExists(q, a) }
    override fun deleteBy(where: Map<String, Any?>): Long = condition(where).let { (q, a) -> queryDelete(q, a) }
    override fun findPage(where: Map<String, Any?>, orderBy: String?, descending: Boolean, limit: Int?, offset: Int?): List<T> {
        val (q, a) = condition(where)
        orderBy?.let { meta.column(it) }
        return findWhere(Query(q.where, if (orderBy == null) emptyList() else listOf(Order(orderBy, descending)), limit, offset), *a)
    }
    override fun findAndCount(where: Map<String, Any?>, orderBy: String?, descending: Boolean, limit: Int?, offset: Int?): Pair<List<T>, Long> =
        findPage(where, orderBy, descending, limit, offset) to countBy(where)

    // ---- with columns: the same reads as Projections of the named columns ----
    private fun projectedWhere(where: Map<String, Any?>, columns: List<String>, limit: Int? = null, orderBy: String? = null, descending: Boolean = false, offset: Int? = null): List<Projection<T>> {
        val (q, a) = condition(where)
        orderBy?.let { meta.column(it) }
        return findProjected(Query(q.where, if (orderBy == null) emptyList() else listOf(Order(orderBy, descending)), limit, offset, select = columns), *a)
    }
    override fun findBy(property: String, value: Any?, columns: List<String>): List<Projection<T>> = findBy(mapOf(property to value), columns)
    override fun findBy(where: Map<String, Any?>, columns: List<String>): List<Projection<T>> = projectedWhere(where, columns)
    override fun findOneBy(property: String, value: Any?, columns: List<String>): Projection<T>? = findOneBy(mapOf(property to value), columns)
    override fun findOneBy(where: Map<String, Any?>, columns: List<String>): Projection<T>? = projectedWhere(where, columns, limit = 1).firstOrNull()
    override fun findByIds(ids: Collection<Any>, columns: List<String>): List<Projection<T>> =
        if (ids.isEmpty()) emptyList() else findProjected(Query(Cmp(meta.idColumn.property, Op.IN, 0), select = columns), ids.toList())
    override fun findPage(where: Map<String, Any?>, orderBy: String?, descending: Boolean, limit: Int?, offset: Int?, columns: List<String>): List<Projection<T>> =
        projectedWhere(where, columns, limit, orderBy, descending, offset)
    override fun findAndCount(where: Map<String, Any?>, orderBy: String?, descending: Boolean, limit: Int?, offset: Int?, columns: List<String>): Pair<List<Projection<T>>, Long> =
        findPage(where, orderBy, descending, limit, offset, columns = columns) to countBy(where)
}

/** Hands out one repository per (entity, data source), for generated code that has an `@InjectRepository` parameter. */
object RepositoryCache {
    private val cache = java.util.concurrent.ConcurrentHashMap<String, Any>()
    @Suppress("UNCHECKED_CAST")
    fun <R : Any> get(orm: Orm, meta: EntityMeta<*>, connection: String, kind: String, make: (Datastore) -> R): R {
        val name = orm.resolveConnection(connection)
        return cache.getOrPut("${System.identityHashCode(orm)}:$kind:${meta.name}@$name") { make(orm.connection(name)) } as R
    }
}
