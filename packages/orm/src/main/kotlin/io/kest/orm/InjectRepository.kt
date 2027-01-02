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

    // ---- TypeORM-style where objects: a value may be an operator (MoreThan, Like, In, Not, ...), and a list of maps is an OR ----
    /** Rows matching any of [where] (TypeORM `where: [{...}, {...}]`). An empty list is refused, so a delete cannot match every row by mistake. */
    fun findBy(where: List<Map<String, Any?>>): List<T>
    fun findOneBy(where: List<Map<String, Any?>>): T?
    fun countBy(where: List<Map<String, Any?>>): Long
    fun existsBy(where: List<Map<String, Any?>>): Boolean
    fun deleteBy(where: List<Map<String, Any?>>): Long
    /**
     * Sets [values] (property name to value) on the rows matching [where], in one statement (TypeORM `update(criteria, partial)`). Returns how
     * many rows changed. Soft-deleted rows are skipped, as for the other bulk writes.
     */
    fun updateBy(where: Map<String, Any?>, values: Map<String, Any?>): Long
    fun updateBy(where: List<Map<String, Any?>>, values: Map<String, Any?>): Long

    /**
     * TypeORM `find({ where, order, take, skip })`: the rows matching [where], ordered by [order] (property name to `"ASC"` or `"DESC"`, in
     * the order given), skipping [skip] rows and returning at most [take]. Soft-deleted rows are skipped.
     * ```
     * users.find(where = mapOf("status" to In(listOf("active", "trial"))), order = mapOf("age" to "DESC", "name" to "ASC"), take = 20, skip = 40)
     * ```
     */
    fun find(where: Map<String, Any?> = emptyMap(), order: Map<String, String> = emptyMap(), take: Int? = null, skip: Int? = null): List<T>
    /** [find] over an OR of where maps (TypeORM `where: [...]`). */
    fun find(where: List<Map<String, Any?>>, order: Map<String, String> = emptyMap(), take: Int? = null, skip: Int? = null): List<T>
    /** TypeORM `count({ where })`: how many rows match [where]. */
    fun count(where: Map<String, Any?>): Long
    /** [count] over an OR of where maps. */
    fun count(where: List<Map<String, Any?>>): Long
    /** A page of rows: ordered by [orderBy] (`"name"`, descending when [descending]), skipping [offset] and returning at most [limit]. */
    fun findPage(where: Map<String, Any?> = emptyMap(), orderBy: String? = null, descending: Boolean = false, limit: Int? = null, offset: Int? = null): List<T>
    /** The rows of a page and the total count of matching rows, like TypeORM `findAndCount`. */
    fun findAndCount(where: Map<String, Any?> = emptyMap(), orderBy: String? = null, descending: Boolean = false, limit: Int? = null, offset: Int? = null): Pair<List<T>, Long>
}

/** The shared implementation of [EntityRepository]; the SQL and MongoDB repositories extend it. */
abstract class GenericRepository<T : Any>(store: Datastore, meta: EntityMeta<T>, orm: Orm?) : BaseRepository<T, Any>(store, meta, orm), EntityRepository<T> {
    /**
     * The condition of one where map: each entry is a property with a plain value (equality, `IS NULL` for `null`) or a [FindOperator].
     * The entries are ANDed. Every map-based finder, counter, delete and update goes through here, so they all read the same operators.
     */
    private fun conditionOf(where: Map<String, Any?>, args: MutableList<Any?>): Condition? {
        where.keys.forEach { meta.column(it) }                       // a clear error for an unknown property
        val parts = where.map { (property, value) ->
            when (value) {
                is FindOperator -> value.build(property, args)
                null -> Cmp(property, Op.IS_NULL)
                else -> { args += value; Cmp(property, Op.EQ, args.size - 1) }
            }
        }
        return when (parts.size) { 0 -> null; 1 -> parts[0]; else -> And(parts) }
    }
    private fun condition(where: Map<String, Any?>): Pair<Query, Array<Any?>> {
        val args = ArrayList<Any?>()
        return Query(conditionOf(where, args)) to args.toTypedArray()
    }
    /** The rows matching any of [wheres]. An empty list is refused: it would otherwise read as "every row", and a delete would remove them all. */
    private fun condition(wheres: List<Map<String, Any?>>): Pair<Query, Array<Any?>> {
        if (wheres.isEmpty()) throw OrmException("a list of where clauses needs at least one clause: an empty list would match every row")
        val args = ArrayList<Any?>()
        val parts = wheres.map { conditionOf(it, args) }
        // a clause with no conditions matches every row, and so does an OR that contains one
        val cond: Condition? = if (parts.any { it == null }) null else if (parts.size == 1) parts[0] else Or(parts.map { it!! })
        return Query(cond) to args.toTypedArray()
    }
    override fun findBy(property: String, value: Any?) = findBy(mapOf(property to value))
    override fun findBy(where: Map<String, Any?>): List<T> = condition(where).let { (q, a) -> findWhere(q, *a) }
    override fun findOneBy(property: String, value: Any?) = findBy(property, value).firstOrNull()
    override fun findOneBy(where: Map<String, Any?>) = findBy(where).firstOrNull()
    override fun findByIds(ids: Collection<Any>): List<T> = if (ids.isEmpty()) emptyList() else findWhere(Query(Cmp(meta.idColumn.property, Op.IN, 0)), ids.toList())
    override fun countBy(where: Map<String, Any?>): Long = condition(where).let { (q, a) -> queryCount(q, a) }
    override fun existsBy(where: Map<String, Any?>): Boolean = condition(where).let { (q, a) -> queryExists(q, a) }
    override fun deleteBy(where: Map<String, Any?>): Long = condition(where).let { (q, a) -> queryDelete(q, a) }
    override fun findBy(where: List<Map<String, Any?>>): List<T> = condition(where).let { (q, a) -> findWhere(q, *a) }
    override fun findOneBy(where: List<Map<String, Any?>>): T? = findBy(where).firstOrNull()
    override fun countBy(where: List<Map<String, Any?>>): Long = condition(where).let { (q, a) -> queryCount(q, a) }
    override fun existsBy(where: List<Map<String, Any?>>): Boolean = condition(where).let { (q, a) -> queryExists(q, a) }
    override fun deleteBy(where: List<Map<String, Any?>>): Long = condition(where).let { (q, a) -> queryDelete(q, a) }
    override fun updateBy(where: Map<String, Any?>, values: Map<String, Any?>): Long = updateWith(condition(where), values)
    override fun updateBy(where: List<Map<String, Any?>>, values: Map<String, Any?>): Long = updateWith(condition(where), values)

    override fun find(where: Map<String, Any?>, order: Map<String, String>, take: Int?, skip: Int?): List<T> = findMatching(condition(where), order, take, skip)
    override fun find(where: List<Map<String, Any?>>, order: Map<String, String>, take: Int?, skip: Int?): List<T> = findMatching(condition(where), order, take, skip)
    override fun count(where: Map<String, Any?>): Long = countBy(where)
    override fun count(where: List<Map<String, Any?>>): Long = countBy(where)

    private fun findMatching(matched: Pair<Query, Array<Any?>>, order: Map<String, String>, take: Int?, skip: Int?): List<T> {
        if ((take ?: 0) < 0 || (skip ?: 0) < 0) throw OrmException("take and skip cannot be negative")
        val (q, a) = matched
        val orders = order.map { (property, direction) ->
            meta.column(property)                                    // a clear error for an unknown property
            when (direction.uppercase()) {
                "ASC" -> Order(property, false)
                "DESC" -> Order(property, true)
                else -> throw OrmException("the order of '$property' must be \"ASC\" or \"DESC\", not \"$direction\"")
            }
        }
        return findWhere(Query(q.where, orders, take, skip), *a)
    }

    private fun updateWith(matched: Pair<Query, Array<Any?>>, values: Map<String, Any?>): Long {
        if (values.isEmpty()) throw OrmException("updateBy needs at least one value to set")
        values.forEach { (property, value) ->
            meta.column(property)
            if (value is FindOperator) throw OrmException("updateBy sets values: '$property' cannot be an operator such as MoreThan or Like")
        }
        val (q, a) = matched
        return updateRows(q, values.map { (property, value) -> Assignment(property, value) }, *a)
    }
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
