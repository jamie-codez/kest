package io.kest.orm

import io.kest.core.SortDirection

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
    fun countBy(where: Map<String, Any?>): Long
    fun existsBy(where: Map<String, Any?>): Boolean
    /** Deletes the rows that match (soft-deletes with a `@DeleteDate`); returns how many. A where with no criteria is refused: use [deleteAll] to remove every row. */
    fun deleteBy(where: Map<String, Any?>): Long

    // ---- TypeORM-style where objects: a value may be an operator (MoreThan, Like, In, Not, ...), and a list of maps is an OR ----
    /** Rows matching any of [where] (TypeORM `where: [{...}, {...}]`). An empty list is refused, so a delete cannot match every row by mistake. */
    fun findBy(where: List<Map<String, Any?>>): List<T>
    fun findOneBy(where: List<Map<String, Any?>>): T?
    /** Rows matching any of [where], as Projections of [columns]. */
    fun findBy(where: List<Map<String, Any?>>, columns: List<String>): List<Projection<T>>
    /** The first row matching any of [where], as a Projection of [columns]. */
    fun findOneBy(where: List<Map<String, Any?>>, columns: List<String>): Projection<T>?
    fun countBy(where: List<Map<String, Any?>>): Long
    fun existsBy(where: List<Map<String, Any?>>): Boolean
    fun deleteBy(where: List<Map<String, Any?>>): Long
    /**
     * Sets [values] (property name to value) on the rows matching [where], in one statement (TypeORM `update(criteria, partial)`). Returns how
     * many rows changed. Soft-deleted rows are skipped, as for the other bulk writes. A where with no criteria is refused, before any row changes.
     */
    fun updateBy(where: Map<String, Any?>, values: Map<String, Any?>): Long
    fun updateBy(where: List<Map<String, Any?>>, values: Map<String, Any?>): Long
    /** TypeORM `count({ where })`: how many rows match [where]. */
    fun count(where: Map<String, Any?>): Long
    /** [count] over an OR of where maps. */
    fun count(where: List<Map<String, Any?>>): Long

    // ---- TypeORM-style reads: the [FindOptions] carry the where, the order, the paging and the relations ----
    /**
     * TypeORM `find(options)`: the rows matching [FindOptions.where], ordered by [FindOptions.order], skipping [FindOptions.skip] rows and returning
     * at most [FindOptions.take]. Soft-deleted rows are skipped. Entities do not join relations: to join them, read Projections with `columns`.
     * ```
     * users.find(FindOptions(where = mapOf("status" to In(listOf("active", "trial"))), order = mapOf("age" to SortDirection.DESC), take = 20, skip = 40))
     * ```
     */
    fun find(options: FindOptions = FindOptions()): List<T>
    /** Every row that [find] returns for [options]. */
    fun findAll(options: FindOptions): List<T>
    /** A page of rows: the same as [find] (take is the page size, skip the offset). */
    fun findPage(options: FindOptions): List<T>
    /**
     * TypeORM `findAndCount(options)`: the rows of [find] and the count of every row that matches the where, ignoring take and skip, so the total
     * can size a pager.
     * ```
     * val (page, total) = users.findAndCount(FindOptions(where = mapOf("active" to true), order = mapOf("name" to SortDirection.ASC), take = 20, skip = 40))
     * ```
     */
    fun findAndCount(options: FindOptions = FindOptions()): Pair<List<T>, Long>
    /** The rows and their total, as [findAndCount]. */
    fun findAllAndCount(options: FindOptions): Pair<List<T>, Long>

    /**
     * The rows matching [FindOptions.where] as Projections of [columns], each joined to the relations of [FindOptions.relations]. A column is a property
     * of the entity, or `relation.property` for a joined one. At least one column is needed.
     * ```
     * shelves.find(FindOptions(where = mapOf("name" to "Main"), relations = listOf(Join("boxes", JoinType.RIGHT))), columns = listOf("name", "boxes.label"))
     * ```
     */
    fun find(options: FindOptions, columns: List<String>): List<Projection<T>>
    /** Every Projection that [find] returns for [options] and [columns]. */
    fun findAll(options: FindOptions, columns: List<String>): List<Projection<T>>
    /** A page of Projections: the same as [find] with [columns]. */
    fun findPage(options: FindOptions, columns: List<String>): List<Projection<T>>
    /**
     * [findAndCount] with [columns]: the rows as Projections, and the total of matching rows. With relations the total counts the joined rows, as
     * [find] returns them.
     */
    fun findAndCount(options: FindOptions, columns: List<String>): Pair<List<Projection<T>>, Long>
    /** The Projections and total of [findAndCount] with [columns]. */
    fun findAllAndCount(options: FindOptions, columns: List<String>): Pair<List<Projection<T>>, Long>
}

/** The shared implementation of [EntityRepository]; the SQL and MongoDB repositories extend it. */
abstract class GenericRepository<T : Any>(store: Datastore, meta: EntityMeta<T>, orm: Orm?) : BaseRepository<T, Any>(store, meta, orm), EntityRepository<T> {
    /**
     * The condition of one where map: each entry is a property with a plain value (equality, `IS NULL` for `null`) or a [FindOperator].
     * The entries are ANDed. Every map-based finder, counter, delete and update goes through here, so they all read the same operators.
     */
    private fun conditionOf(where: Map<String, Any?>, args: MutableList<Any?>, m: EntityMeta<*> = meta): Condition? {
        where.keys.forEach { m.column(it) }                          // a clear error for an unknown property
        val parts = where.map { (property, value) ->
            when (value) {
                is FindOperator -> value.build(property, args)
                // TypeORM's default: a plain null is an error, so a missing value is never matched by accident; IsNull() says it on purpose
                null -> throw OrmException("Null value encountered in property '$property' of a where condition. Use IsNull() to match null values")
                else -> { args += value; Cmp(property, Op.EQ, args.size - 1) }
            }
        }
        return when (parts.size) { 0 -> null; 1 -> parts[0]; else -> And(parts) }
    }
    /** The condition of a read or a bulk write. A bulk write ([bulkWrite] names it) is refused when the where has no criteria. */
    private fun condition(where: Map<String, Any?>, bulkWrite: String? = null): Pair<Query, Array<Any?>> {
        val args = ArrayList<Any?>()
        val cond = conditionOf(where, args)
        if (bulkWrite != null && cond == null) throw OrmException(noCriteria(bulkWrite))
        return Query(cond) to args.toTypedArray()
    }
    /**
     * The condition of an OR of where maps, compiled into [args]: one clause per map, ORed. An empty list is refused: it would otherwise read as
     * "every row", and a delete would remove them all. An empty map is a clause that matches every row, as in TypeORM. A bulk write ([bulkWrite]
     * names it) is also refused when one clause has no criteria, since that clause, or an OR that holds it, matches every row.
     */
    private fun conditionOf(wheres: List<Map<String, Any?>>, args: MutableList<Any?>, bulkWrite: String? = null): Condition? {
        if (wheres.isEmpty()) throw OrmException("a list of where clauses needs at least one clause: an empty list would match every row")
        val parts = wheres.map { conditionOf(it, args) }
        if (bulkWrite != null && parts.any { it == null }) throw OrmException(noCriteria(bulkWrite))
        // a clause with no conditions matches every row, and so does an OR that contains one
        return if (parts.any { it == null }) null else if (parts.size == 1) parts[0] else Or(parts.map { it!! })
    }
    /** The rows matching any of [wheres] (see [conditionOf]). */
    private fun condition(wheres: List<Map<String, Any?>>, bulkWrite: String? = null): Pair<Query, Array<Any?>> {
        val args = ArrayList<Any?>()
        return Query(conditionOf(wheres, args, bulkWrite)) to args.toTypedArray()
    }

    /** Why a bulk write with no criteria is refused, and what to use instead. */
    private fun noCriteria(op: String): String = when (op) {
        "deleteBy" -> "deleteBy needs a where clause: an empty one would match every row. Use deleteAll() to remove every row"
        else -> "$op needs a where clause: an empty one would match every row, so it would change every row. Name the rows with a property, " +
            "or match all of them on purpose with a criterion every row meets, such as mapOf(\"id\" to Not(null))"
    }
    override fun findBy(property: String, value: Any?) = findBy(mapOf(property to value))
    override fun findBy(where: Map<String, Any?>): List<T> = condition(where).let { (q, a) -> findWhere(q, *a) }
    override fun findOneBy(property: String, value: Any?) = findBy(property, value).firstOrNull()
    override fun findOneBy(where: Map<String, Any?>) = findBy(where).firstOrNull()
    override fun findByIds(ids: Collection<Any>): List<T> = if (ids.isEmpty()) emptyList() else findWhere(Query(Cmp(meta.idColumn.property, Op.IN, 0)), ids.toList())
    override fun countBy(where: Map<String, Any?>): Long = condition(where).let { (q, a) -> queryCount(q, a) }
    override fun existsBy(where: Map<String, Any?>): Boolean = condition(where).let { (q, a) -> queryExists(q, a) }
    override fun deleteBy(where: Map<String, Any?>): Long = condition(where, "deleteBy").let { (q, a) -> queryDelete(q, a) }
    override fun findBy(where: List<Map<String, Any?>>): List<T> = condition(where).let { (q, a) -> findWhere(q, *a) }
    override fun findOneBy(where: List<Map<String, Any?>>): T? = findBy(where).firstOrNull()
    override fun countBy(where: List<Map<String, Any?>>): Long = condition(where).let { (q, a) -> queryCount(q, a) }
    override fun existsBy(where: List<Map<String, Any?>>): Boolean = condition(where).let { (q, a) -> queryExists(q, a) }
    override fun deleteBy(where: List<Map<String, Any?>>): Long = condition(where, "deleteBy").let { (q, a) -> queryDelete(q, a) }
    override fun updateBy(where: Map<String, Any?>, values: Map<String, Any?>): Long = updateWith(condition(where, "updateBy"), values)
    override fun updateBy(where: List<Map<String, Any?>>, values: Map<String, Any?>): Long = updateWith(condition(where, "updateBy"), values)
    override fun count(where: Map<String, Any?>): Long = countBy(where)
    override fun count(where: List<Map<String, Any?>>): Long = countBy(where)

    private fun updateWith(matched: Pair<Query, Array<Any?>>, values: Map<String, Any?>): Long {
        if (values.isEmpty()) throw OrmException("updateBy needs at least one value to set")
        values.forEach { (property, value) ->
            meta.column(property)
            if (value is FindOperator) throw OrmException("updateBy sets values: '$property' cannot be an operator such as MoreThan or Like")
        }
        val (q, a) = matched
        return updateRows(q, values.map { (property, value) -> Assignment(property, value) }, *a)
    }

    // ---- the TypeORM-style reads: one path for the entities and one for the Projections, so the options mean the same in both ----
    override fun find(options: FindOptions): List<T> {
        if (options.relations.isNotEmpty()) throw OrmException("find returns entities, which do not join relations: read Projections with find(options, columns) to join them")
        checkPaging(options)
        val (q, a) = condition(options.where)
        return findWhere(Query(q.where, ordersOf(options.order), options.take, options.skip), *a)
    }
    override fun findAll(options: FindOptions): List<T> = find(options)
    override fun findPage(options: FindOptions): List<T> = find(options)
    // findAndCount is the one definition of "a page and its total"; findAllAndCount delegates here so the two cannot drift
    override fun findAndCount(options: FindOptions): Pair<List<T>, Long> = find(options) to countBy(options.where)
    override fun findAllAndCount(options: FindOptions): Pair<List<T>, Long> = findAndCount(options)
    override fun find(options: FindOptions, columns: List<String>): List<Projection<T>> = projectedMatching(options, columns)
    override fun findAll(options: FindOptions, columns: List<String>): List<Projection<T>> = find(options, columns)
    override fun findPage(options: FindOptions, columns: List<String>): List<Projection<T>> = find(options, columns)
    override fun findAndCount(options: FindOptions, columns: List<String>): Pair<List<Projection<T>>, Long> =
        projectedMatching(options, columns) to joinedCount(options)
    override fun findAllAndCount(options: FindOptions, columns: List<String>): Pair<List<Projection<T>>, Long> = findAndCount(options, columns)

    // ---- with columns: the shorthand finders as Projections of the named columns ----
    private fun projectedWhere(wheres: List<Map<String, Any?>>, columns: List<String>, limit: Int? = null): List<Projection<T>> {
        val (q, a) = condition(wheres)
        return findProjected(Query(q.where, limit = limit, select = columns), *a)
    }
    override fun findBy(property: String, value: Any?, columns: List<String>): List<Projection<T>> = findBy(mapOf(property to value), columns)
    override fun findBy(where: Map<String, Any?>, columns: List<String>): List<Projection<T>> = findBy(listOf(where), columns)
    override fun findBy(where: List<Map<String, Any?>>, columns: List<String>): List<Projection<T>> = projectedWhere(where, columns)
    override fun findOneBy(property: String, value: Any?, columns: List<String>): Projection<T>? = findOneBy(mapOf(property to value), columns)
    override fun findOneBy(where: Map<String, Any?>, columns: List<String>): Projection<T>? = findOneBy(listOf(where), columns)
    override fun findOneBy(where: List<Map<String, Any?>>, columns: List<String>): Projection<T>? = projectedWhere(where, columns, limit = 1).firstOrNull()
    override fun findByIds(ids: Collection<Any>, columns: List<String>): List<Projection<T>> =
        if (ids.isEmpty()) emptyList() else findProjected(Query(Cmp(meta.idColumn.property, Op.IN, 0), select = columns), ids.toList())

    /** Validates the paging of a find: take and skip cannot be negative. */
    private fun checkPaging(options: FindOptions) {
        if ((options.take ?: 0) < 0 || (options.skip ?: 0) < 0) throw OrmException("take and skip cannot be negative")
    }

    /** The order of a find as [Order]s: a property name to its [SortDirection], in the order given. */
    private fun ordersOf(order: Map<String, SortDirection>): List<Order> = order.map { (property, direction) ->
        meta.column(property)                                    // a clear error for an unknown property
        Order(property, direction == SortDirection.DESC)
    }

    /**
     * The where of a joined read: the entity's own clauses, then each join's clauses, all compiled into [args] in that order, so one argument
     * array binds every placeholder. The soft-delete scope of a related table is added by the datastore, not here.
     */
    private fun joinedWhere(wheres: List<Map<String, Any?>>, joins: List<Join>, args: MutableList<Any?>): Pair<Condition?, List<ResolvedJoin>> {
        val cond = conditionOf(wheres, args)
        val resolved = joins.map { j ->
            val relation = meta.relations[j.relation] ?: throw OrmException("${meta.type.simpleName} has no relation '${j.relation}' to join")
            ResolvedJoin(relation, j.type, conditionOf(j.where, args, relation.target))
        }
        return cond to resolved
    }

    /** The rows matching [options] as Projections of [columns], joined to its relations. With no relations this is the same read as [findProjected]. */
    private fun projectedMatching(options: FindOptions, columns: List<String>): List<Projection<T>> {
        if (columns.isEmpty()) throw OrmException("name the columns to read: a find with columns returns Projections")
        columns.forEach { c ->
            val rel = c.substringBefore('.', "")
            if (rel.isNotEmpty() && options.relations.none { it.relation == rel }) throw OrmException("'$c' is a column of '$rel', which is not joined: add Join(\"$rel\") to the relations")
        }
        checkPaging(options)
        val args = ArrayList<Any?>()
        val (cond, resolved) = joinedWhere(options.where, options.relations, args)
        val query = Query(cond, ordersOf(options.order), options.take, options.skip, select = columns)
        if (resolved.isEmpty()) return findProjected(query, *args.toTypedArray())
        val (q, a) = prepared(query, args.toTypedArray())
        return store.projectJoined(meta, q, a, resolved).map { Projection<T>(it) }
    }

    /** The joined rows that [options] match, ignoring paging: the total a paged joined read is counted against. */
    private fun joinedCount(options: FindOptions): Long {
        val args = ArrayList<Any?>()
        val (cond, resolved) = joinedWhere(options.where, options.relations, args)
        if (resolved.isEmpty()) return queryCount(Query(cond), args.toTypedArray())
        val (q, a) = prepared(Query(cond), args.toTypedArray())
        return store.countJoined(meta, q, a, resolved)
    }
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
