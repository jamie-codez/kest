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
    /** Rows matching any of [where], as Projections of [columns] (TypeORM `where: [...]`). */
    fun findBy(where: List<Map<String, Any?>>, columns: List<String>): List<Projection<T>>
    /** The first row matching any of [where], as a Projection of [columns]. */
    fun findOneBy(where: List<Map<String, Any?>>, columns: List<String>): Projection<T>?
    fun findByIds(ids: Collection<Any>, columns: List<String>): List<Projection<T>>
    /** A page of rows as Projections of [columns] (see [findPage]). */
    fun findPage(where: Map<String, Any?> = emptyMap(), orderBy: String? = null, descending: Boolean = false, limit: Int? = null, offset: Int? = null, columns: List<String>): List<Projection<T>>
    /** [findPage] over an OR of where maps, as Projections of [columns]. */
    fun findPage(where: List<Map<String, Any?>>, orderBy: String? = null, descending: Boolean = false, limit: Int? = null, offset: Int? = null, columns: List<String>): List<Projection<T>>
    fun countBy(where: Map<String, Any?>): Long
    fun existsBy(where: Map<String, Any?>): Boolean
    /** Deletes the rows that match (soft-deletes with a `@DeleteDate`); returns how many. A where with no criteria is refused: use [deleteAll] to remove every row. */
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
     * many rows changed. Soft-deleted rows are skipped, as for the other bulk writes. A where with no criteria is refused, before any row changes.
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
    /** [findPage] over an OR of where maps (TypeORM `where: [...]`). */
    fun findPage(where: List<Map<String, Any?>>, orderBy: String? = null, descending: Boolean = false, limit: Int? = null, offset: Int? = null): List<T>
    /**
     * TypeORM `findAndCount({ where, order, take, skip })`: the rows of [find] and the count of every row that matches [where], ignoring
     * [take] and [skip], so the total can size a pager. It returns the same pair as [findAllAndCount].
     * ```
     * val (page, total) = users.findAndCount(where = mapOf("active" to true), order = mapOf("name" to "ASC"), take = 20, skip = 40)
     * ```
     */
    fun findAndCount(where: Map<String, Any?> = emptyMap(), order: Map<String, String> = emptyMap(), take: Int? = null, skip: Int? = null): Pair<List<T>, Long>
    /** [findAndCount] over an OR of where maps (TypeORM `where: [...]`). */
    fun findAndCount(where: List<Map<String, Any?>>, order: Map<String, String> = emptyMap(), take: Int? = null, skip: Int? = null): Pair<List<T>, Long>

    // ---- TypeORM-style find, findAll and findAllAndCount: where, order, paging, column selection and joins ----
    /** Every row matching [where], in TypeORM `find` form (see [find]). Soft-deleted rows are skipped. */
    fun findAll(where: Map<String, Any?>, order: Map<String, String> = emptyMap(), take: Int? = null, skip: Int? = null): List<T>
    /** The rows matching [where] and their total; the total ignores [take] and [skip] (see [findAndCount]). */
    fun findAllAndCount(where: Map<String, Any?>, order: Map<String, String> = emptyMap(), take: Int? = null, skip: Int? = null): Pair<List<T>, Long>
    /** Every row matching any of [where] (TypeORM `where: [...]`, see [find]). */
    fun findAll(where: List<Map<String, Any?>>, order: Map<String, String> = emptyMap(), take: Int? = null, skip: Int? = null): List<T>
    /** [findAllAndCount] over an OR of where maps. */
    fun findAllAndCount(where: List<Map<String, Any?>>, order: Map<String, String> = emptyMap(), take: Int? = null, skip: Int? = null): Pair<List<T>, Long>
    /**
     * The rows matching [where] as Projections of [columns], each joined to the related rows of [joins]. A column is a property of the entity,
     * or `relation.property` for a joined one. At least one column is needed.
     * ```
     * shelves.find(where = mapOf("name" to "Main"), columns = listOf("name", "boxes.label"), joins = listOf(Join("boxes", JoinType.RIGHT)))
     * ```
     */
    fun find(where: Map<String, Any?> = emptyMap(), order: Map<String, String> = emptyMap(), take: Int? = null, skip: Int? = null, columns: List<String>, joins: List<Join> = emptyList()): List<Projection<T>>
    /** Like [find], as `findAll`: every row matching [where]. */
    fun findAll(where: Map<String, Any?>, order: Map<String, String> = emptyMap(), take: Int? = null, skip: Int? = null, columns: List<String>, joins: List<Join> = emptyList()): List<Projection<T>>
    /**
     * [findAndCount] with [columns] and [joins]: the rows as Projections, and the total of matching rows. With joins the total counts the
     * joined rows, as [find] returns them.
     */
    fun findAndCount(where: Map<String, Any?> = emptyMap(), order: Map<String, String> = emptyMap(), take: Int? = null, skip: Int? = null, columns: List<String>, joins: List<Join> = emptyList()): Pair<List<Projection<T>>, Long>
    /** Like [findAndCount] with [columns] and [joins]: the rows as Projections and the total of joined rows. */
    fun findAllAndCount(where: Map<String, Any?>, order: Map<String, String> = emptyMap(), take: Int? = null, skip: Int? = null, columns: List<String>, joins: List<Join> = emptyList()): Pair<List<Projection<T>>, Long>
    /** [find] with [columns] and [joins] over an OR of where maps (TypeORM `where: [...]`). */
    fun find(where: List<Map<String, Any?>>, order: Map<String, String> = emptyMap(), take: Int? = null, skip: Int? = null, columns: List<String>, joins: List<Join> = emptyList()): List<Projection<T>>
    /** Like [find], as `findAll`, over an OR of where maps. */
    fun findAll(where: List<Map<String, Any?>>, order: Map<String, String> = emptyMap(), take: Int? = null, skip: Int? = null, columns: List<String>, joins: List<Join> = emptyList()): List<Projection<T>>
    /** [findAndCount] with [columns] and [joins] over an OR of where maps. */
    fun findAndCount(where: List<Map<String, Any?>>, order: Map<String, String> = emptyMap(), take: Int? = null, skip: Int? = null, columns: List<String>, joins: List<Join> = emptyList()): Pair<List<Projection<T>>, Long>
    /** Like [findAndCount] with [columns] and [joins], over an OR of where maps. */
    fun findAllAndCount(where: List<Map<String, Any?>>, order: Map<String, String> = emptyMap(), take: Int? = null, skip: Int? = null, columns: List<String>, joins: List<Join> = emptyList()): Pair<List<Projection<T>>, Long>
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

    override fun find(where: Map<String, Any?>, order: Map<String, String>, take: Int?, skip: Int?): List<T> = findMatching(condition(where), order, take, skip)
    override fun find(where: List<Map<String, Any?>>, order: Map<String, String>, take: Int?, skip: Int?): List<T> = findMatching(condition(where), order, take, skip)
    override fun count(where: Map<String, Any?>): Long = countBy(where)
    override fun count(where: List<Map<String, Any?>>): Long = countBy(where)

    private fun findMatching(matched: Pair<Query, Array<Any?>>, order: Map<String, String>, take: Int?, skip: Int?): List<T> {
        checkPaging(take, skip)
        val (q, a) = matched
        return findWhere(Query(q.where, ordersOf(order), take, skip), *a)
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
    // Each Map form is the List form over one clause (listOf(where)): the same condition, so the two cannot drift.
    override fun findPage(where: Map<String, Any?>, orderBy: String?, descending: Boolean, limit: Int?, offset: Int?): List<T> =
        findPage(listOf(where), orderBy, descending, limit, offset)
    override fun findPage(where: List<Map<String, Any?>>, orderBy: String?, descending: Boolean, limit: Int?, offset: Int?): List<T> {
        val (q, a) = condition(where)
        orderBy?.let { meta.column(it) }
        return findWhere(Query(q.where, if (orderBy == null) emptyList() else listOf(Order(orderBy, descending)), limit, offset), *a)
    }
    // ---- with columns: the same reads as Projections of the named columns ----
    private fun projectedWhere(wheres: List<Map<String, Any?>>, columns: List<String>, limit: Int? = null, orderBy: String? = null, descending: Boolean = false, offset: Int? = null): List<Projection<T>> {
        val (q, a) = condition(wheres)
        orderBy?.let { meta.column(it) }
        return findProjected(Query(q.where, if (orderBy == null) emptyList() else listOf(Order(orderBy, descending)), limit, offset, select = columns), *a)
    }
    override fun findBy(property: String, value: Any?, columns: List<String>): List<Projection<T>> = findBy(mapOf(property to value), columns)
    override fun findBy(where: Map<String, Any?>, columns: List<String>): List<Projection<T>> = findBy(listOf(where), columns)
    override fun findBy(where: List<Map<String, Any?>>, columns: List<String>): List<Projection<T>> = projectedWhere(where, columns)
    override fun findOneBy(property: String, value: Any?, columns: List<String>): Projection<T>? = findOneBy(mapOf(property to value), columns)
    override fun findOneBy(where: Map<String, Any?>, columns: List<String>): Projection<T>? = findOneBy(listOf(where), columns)
    override fun findOneBy(where: List<Map<String, Any?>>, columns: List<String>): Projection<T>? = projectedWhere(where, columns, limit = 1).firstOrNull()
    override fun findByIds(ids: Collection<Any>, columns: List<String>): List<Projection<T>> =
        if (ids.isEmpty()) emptyList() else findProjected(Query(Cmp(meta.idColumn.property, Op.IN, 0), select = columns), ids.toList())
    override fun findPage(where: Map<String, Any?>, orderBy: String?, descending: Boolean, limit: Int?, offset: Int?, columns: List<String>): List<Projection<T>> =
        findPage(listOf(where), orderBy, descending, limit, offset, columns)
    override fun findPage(where: List<Map<String, Any?>>, orderBy: String?, descending: Boolean, limit: Int?, offset: Int?, columns: List<String>): List<Projection<T>> =
        projectedWhere(where, columns, limit, orderBy, descending, offset)
    // ---- TypeORM-style find, findAll and findAllAndCount: the where objects, with column selection and joins ----
    override fun findAll(where: Map<String, Any?>, order: Map<String, String>, take: Int?, skip: Int?): List<T> = find(where, order, take, skip)
    override fun findAll(where: List<Map<String, Any?>>, order: Map<String, String>, take: Int?, skip: Int?): List<T> = find(where, order, take, skip)
    override fun find(where: Map<String, Any?>, order: Map<String, String>, take: Int?, skip: Int?, columns: List<String>, joins: List<Join>): List<Projection<T>> =
        projectedMatching(listOf(where), order, take, skip, columns, joins)
    override fun find(where: List<Map<String, Any?>>, order: Map<String, String>, take: Int?, skip: Int?, columns: List<String>, joins: List<Join>): List<Projection<T>> =
        projectedMatching(where, order, take, skip, columns, joins)
    override fun findAll(where: Map<String, Any?>, order: Map<String, String>, take: Int?, skip: Int?, columns: List<String>, joins: List<Join>): List<Projection<T>> =
        find(where, order, take, skip, columns, joins)
    override fun findAll(where: List<Map<String, Any?>>, order: Map<String, String>, take: Int?, skip: Int?, columns: List<String>, joins: List<Join>): List<Projection<T>> =
        find(where, order, take, skip, columns, joins)

    // findAndCount is the one definition of "a page and its total"; findAllAndCount delegates here so the two cannot drift
    override fun findAndCount(where: Map<String, Any?>, order: Map<String, String>, take: Int?, skip: Int?): Pair<List<T>, Long> =
        find(where, order, take, skip) to countBy(where)
    override fun findAndCount(where: List<Map<String, Any?>>, order: Map<String, String>, take: Int?, skip: Int?): Pair<List<T>, Long> =
        find(where, order, take, skip) to countBy(where)
    override fun findAndCount(where: Map<String, Any?>, order: Map<String, String>, take: Int?, skip: Int?, columns: List<String>, joins: List<Join>): Pair<List<Projection<T>>, Long> =
        findAndCount(listOf(where), order, take, skip, columns, joins)
    override fun findAndCount(where: List<Map<String, Any?>>, order: Map<String, String>, take: Int?, skip: Int?, columns: List<String>, joins: List<Join>): Pair<List<Projection<T>>, Long> =
        projectedMatching(where, order, take, skip, columns, joins) to joinedCount(where, joins)
    override fun findAllAndCount(where: Map<String, Any?>, order: Map<String, String>, take: Int?, skip: Int?): Pair<List<T>, Long> =
        findAndCount(where, order, take, skip)
    override fun findAllAndCount(where: List<Map<String, Any?>>, order: Map<String, String>, take: Int?, skip: Int?): Pair<List<T>, Long> =
        findAndCount(where, order, take, skip)
    override fun findAllAndCount(where: Map<String, Any?>, order: Map<String, String>, take: Int?, skip: Int?, columns: List<String>, joins: List<Join>): Pair<List<Projection<T>>, Long> =
        findAndCount(where, order, take, skip, columns, joins)
    override fun findAllAndCount(where: List<Map<String, Any?>>, order: Map<String, String>, take: Int?, skip: Int?, columns: List<String>, joins: List<Join>): Pair<List<Projection<T>>, Long> =
        findAndCount(where, order, take, skip, columns, joins)

    /** Validates the paging of a find: take and skip cannot be negative. */
    private fun checkPaging(take: Int?, skip: Int?) {
        if ((take ?: 0) < 0 || (skip ?: 0) < 0) throw OrmException("take and skip cannot be negative")
    }

    /** The order of a find as [Order]s: a property name to "ASC" or "DESC", in the order given. */
    private fun ordersOf(order: Map<String, String>): List<Order> = order.map { (property, direction) ->
        meta.column(property)                                    // a clear error for an unknown property
        when (direction.uppercase()) {
            "ASC" -> Order(property, false)
            "DESC" -> Order(property, true)
            else -> throw OrmException("the order of '$property' must be \"ASC\" or \"DESC\", not \"$direction\"")
        }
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

    /** The rows matching any of [wheres] as Projections of [columns], joined to [joins]. With no joins this is the same read as [findProjected]. */
    private fun projectedMatching(wheres: List<Map<String, Any?>>, order: Map<String, String>, take: Int?, skip: Int?, columns: List<String>, joins: List<Join>): List<Projection<T>> {
        if (columns.isEmpty()) throw OrmException("name the columns to read: a find with columns or joins returns Projections")
        columns.forEach { c ->
            val rel = c.substringBefore('.', "")
            if (rel.isNotEmpty() && joins.none { it.relation == rel }) throw OrmException("'$c' is a column of '$rel', which is not joined: add Join(\"$rel\") to the query")
        }
        checkPaging(take, skip)
        val args = ArrayList<Any?>()
        val (cond, resolved) = joinedWhere(wheres, joins, args)
        val query = Query(cond, ordersOf(order), take, skip, select = columns)
        if (resolved.isEmpty()) return findProjected(query, *args.toTypedArray())
        val (q, a) = prepared(query, args.toTypedArray())
        return store.projectJoined(meta, q, a, resolved).map { Projection<T>(it) }
    }

    /** The joined rows that [wheres] and [joins] match, ignoring paging: the total a paged joined read is counted against. */
    private fun joinedCount(wheres: List<Map<String, Any?>>, joins: List<Join>): Long {
        val args = ArrayList<Any?>()
        val (cond, resolved) = joinedWhere(wheres, joins, args)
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
