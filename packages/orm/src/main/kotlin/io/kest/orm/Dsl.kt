package io.kest.orm

import io.kest.core.*
import kotlin.reflect.KProperty1

/**
 * A typed query builder over property references (the part of Drizzle that matters on the JVM): a renamed or mistyped property is a compile error.
 * ```
 * val open = orders.query { where((Order::status eq "open") and (Order::total gt 100L)); orderBy(Order::createdAt.desc()); limit(10) }
 * val page = orders.queryPage(PageRequest.of(1, 20)) { where(Order::customerId eq id) }
 * val n = orders.queryCount { where(Order::status within listOf("open", "late")) }
 * ```
 * Values are bound as parameters, never written into the query text.
 */
class Where internal constructor(internal val build: (MutableList<Any?>) -> Condition)

infix fun <E, V> KProperty1<E, V>.eq(value: V?): Where = if (value == null) isNull() else cmp(this, Op.EQ, value)
infix fun <E, V> KProperty1<E, V>.ne(value: V?): Where = if (value == null) isNotNull() else cmp(this, Op.NE, value)
infix fun <E, V : Comparable<V>> KProperty1<E, V?>.gt(value: V): Where = cmp(this, Op.GT, value)
infix fun <E, V : Comparable<V>> KProperty1<E, V?>.ge(value: V): Where = cmp(this, Op.GE, value)
infix fun <E, V : Comparable<V>> KProperty1<E, V?>.lt(value: V): Where = cmp(this, Op.LT, value)
infix fun <E, V : Comparable<V>> KProperty1<E, V?>.le(value: V): Where = cmp(this, Op.LE, value)
/** Case-sensitive `LIKE` with your own `%` and `_`. */
infix fun <E> KProperty1<E, String?>.like(pattern: String): Where = cmp(this, Op.LIKE, pattern)
infix fun <E> KProperty1<E, String?>.contains(text: String): Where = cmp(this, Op.CONTAINS, text)
infix fun <E> KProperty1<E, String?>.startsWith(text: String): Where = cmp(this, Op.STARTS_WITH, text)
infix fun <E> KProperty1<E, String?>.endsWith(text: String): Where = cmp(this, Op.ENDS_WITH, text)
infix fun <E, V> KProperty1<E, V>.within(values: Collection<V>): Where = cmp(this, Op.IN, values.toList())
infix fun <E, V> KProperty1<E, V>.notWithin(values: Collection<V>): Where = cmp(this, Op.NOT_IN, values.toList())
fun <E, V : Comparable<V>> KProperty1<E, V?>.between(low: V, high: V): Where = Where { args -> args += low; args += high; Cmp(name, Op.BETWEEN, args.size - 2) }
fun <E, V> KProperty1<E, V>.isNull(): Where = Where { Cmp(name, Op.IS_NULL) }
fun <E, V> KProperty1<E, V>.isNotNull(): Where = Where { Cmp(name, Op.IS_NOT_NULL) }
infix fun Where.and(other: Where): Where = Where { a -> And(listOf(build(a), other.build(a))) }
infix fun Where.or(other: Where): Where = Where { a -> Or(listOf(build(a), other.build(a))) }
operator fun Where.not(): Where = Where { a -> Not(build(a)) }
private fun <E, V> cmp(p: KProperty1<E, V>, op: Op, value: Any?): Where = Where { args -> args += value; Cmp(p.name, op, args.size - 1) }

/**
 * A related row satisfies [child] (TypeORM `innerJoin` with a condition). The parent matches when one related row does, and that same row must satisfy
 * all of [child]: `(Order::total gt 100L) and (Order::status eq "late")` is one row, not one row each. Name the related entity's properties in [child].
 * ```
 * customers.query { innerJoin(Customer::orders, (Order::total gt 100L) and (Order::status eq "late")) }
 * ```
 */
fun <E, V> KProperty1<E, V>.matching(child: Where): Where = Where { a -> Match(name, child.build(a)) }

fun KProperty1<*, *>.asc() = SortOrder(name, false)
fun KProperty1<*, *>.desc() = SortOrder(name, true)
/** The same ordering with the [direction] named: `Order::createdAt.sort(SortDirection.DESC)`. */
fun KProperty1<*, *>.sort(direction: SortDirection) = SortOrder(name, direction)

/**
 * The filters, ordering and paging of one query. Named as in TypeORM's select query builder: `where` replaces the condition, `andWhere` and
 * `orWhere` add to it; `orderBy` replaces the ordering and `addOrderBy` adds to it; `take` and `skip` page (`limit` and `offset` are the same).
 * ```
 * repo.query { where(Order::status eq "open"); andWhere(Order::total gt 100L); addOrderBy(Order::createdAt.desc()); take(20) }
 * ```
 */
class QueryBuilder<T : Any> {
    private var where: Where? = null; private var orders: List<SortOrder> = emptyList(); private var max: Int? = null; private var skipCount: Int? = null
    private var loads: List<String> = emptyList()
    private var rowLock: RowLock? = null
    fun where(w: Where) { where = w }
    /** Adds [w] to the condition with AND (the first call just sets it). */
    fun andWhere(w: Where) { where = where?.and(w) ?: w }
    /** Adds [w] to the condition with OR (the first call just sets it). */
    fun orWhere(w: Where) { where = where?.or(w) ?: w }
    fun orderBy(vararg o: SortOrder) { orders = o.toList() }
    /** Adds ordering after the existing one. */
    fun addOrderBy(vararg o: SortOrder) { orders = orders + o }
    fun limit(n: Int) { max = n }
    fun take(n: Int) = limit(n)
    fun offset(n: Int) { skipCount = n }
    fun skip(n: Int) = offset(n)
    /** Keeps only the rows with a related row that satisfies [child]. The related rows are not loaded: add [leftJoinAndSelect] for that. */
    fun innerJoin(relation: KProperty1<T, *>, child: Where) = andWhere(relation.matching(child))
    /** Loads [relations] with the rows, in one SQL `LEFT JOIN` when the store can join (one relation), otherwise in one batch per relation. */
    fun leftJoinAndSelect(vararg relations: KProperty1<T, *>) { loads = loads + relations.map { it.name } }

    /** Locks the rows this read returns until the transaction ends (`FOR UPDATE`, or `FOR SHARE` with [RowLock.SHARE]). Needs a transaction; MongoDB refuses it. */
    fun lock(mode: RowLock = RowLock.UPDATE) { rowLock = mode }
    internal fun compile(): Compiled {
        val args = ArrayList<Any?>(); val cond = where?.build?.invoke(args)
        return Compiled(Query(cond, orders.map { Order(it.property, it.descending) }, max, skipCount, lock = rowLock), args.toTypedArray(), loads)
    }
}

/** Builds the `set` and `where` of a bulk update: `repo.updateWhere { set(Book::price, 9.0); where(Book::author eq "Martin") }`. */
class UpdateBuilder<T : Any> {
    internal val sets = ArrayList<Assignment>()
    internal var where: Where? = null
    /** Sets [property] to [value] on every matched row. The value is a parameter. */
    fun <V> set(property: KProperty1<T, V>, value: V) { sets += Assignment(property.name, value) }
    fun where(w: Where) { where = w }
    fun andWhere(w: Where) { where = where?.and(w) ?: w }
}

/** Updates every row matching the `where` with the `set` values, in one statement. Returns the rows changed. */
fun <T : Any> CrudRepository<T, *>.updateWhere(block: UpdateBuilder<T>.() -> Unit): Long {
    val b = UpdateBuilder<T>().apply(block)
    val args = ArrayList<Any?>()
    val cond = b.where?.build?.invoke(args)
    return updateRows(Query(cond), b.sets, *args.toTypedArray())
}

/** Deletes every row matching the query, in one statement (soft-deleted when the entity has a `@DeleteDate`). Returns how many were removed. */
fun <T : Any> CrudRepository<T, *>.deleteWhere(block: QueryBuilder<T>.() -> Unit): Long =
    QueryBuilder<T>().apply(block).compile().let { deleteRows(it.query, *it.args) }

/** A built query: its shape, its arguments, and the relations to load with its rows. */
internal class Compiled(val query: Query, val args: Array<Any?>, val loads: List<String>)

/** The rows of a compiled query with its relations loaded. */
private fun <T : Any> CrudRepository<T, *>.rows(c: Compiled): List<T> = when (c.loads.size) {
    0 -> findWhere(c.query, *c.args)
    1 -> findWhereJoined(c.loads[0], c.query, *c.args)
    else -> fetch(findWhere(c.query, *c.args), *c.loads.toTypedArray())
}

fun <T : Any> CrudRepository<T, *>.query(block: QueryBuilder<T>.() -> Unit): List<T> = QueryBuilder<T>().apply(block).compile().let { rows(it) }
fun <T : Any> CrudRepository<T, *>.queryOne(block: QueryBuilder<T>.() -> Unit): T? = QueryBuilder<T>().apply { block(); limit(1) }.compile().let { rows(it).firstOrNull() }
fun <T : Any> CrudRepository<T, *>.queryCount(block: QueryBuilder<T>.() -> Unit = {}): Long = QueryBuilder<T>().apply(block).compile().let { countWhere(it.query, *it.args) }
/** Whether any row matches the block's filters (TypeORM `exists`). Reads one row at most. */
fun <T : Any> CrudRepository<T, *>.queryExists(block: QueryBuilder<T>.() -> Unit = {}): Boolean = queryOne(block) != null
fun <T : Any> CrudRepository<T, *>.queryPage(page: Pageable, block: QueryBuilder<T>.() -> Unit = {}): Page<T> = QueryBuilder<T>().apply(block).compile().let { c ->
    findPage(c.query, page, *c.args).let { p -> if (c.loads.isEmpty()) p else Page(fetch(p.items, *c.loads.toTypedArray()), p.page, p.size, p.total, p.sort) }
}
fun <T : Any> CrudRepository<T, *>.querySlice(page: Pageable, block: QueryBuilder<T>.() -> Unit = {}): Slice<T> = QueryBuilder<T>().apply(block).compile().let { c ->
    findSlice(c.query, page, *c.args).let { s -> if (c.loads.isEmpty()) s else Slice(fetch(s.items, *c.loads.toTypedArray()), s.page, s.size, s.hasNext, s.sort) }
}

/** Like `queryOne`, but throws [EntityNotFoundException] when no row matches (TypeORM `getOneOrFail`). */
fun <T : Any> CrudRepository<T, *>.queryOneOrFail(block: QueryBuilder<T>.() -> Unit): T =
    queryOne(block) ?: throw EntityNotFoundException("no row matched the query")

/**
 * The rows for the query and the count of all matching rows, ignoring `take` and `skip`: the count is for paging controls (TypeORM `getManyAndCount`).
 */
fun <T : Any> CrudRepository<T, *>.queryManyAndCount(block: QueryBuilder<T>.() -> Unit = {}): Pair<List<T>, Long> {
    val c = QueryBuilder<T>().apply(block).compile()
    return rows(c) to countWhere(Query(c.query.where), *c.args)
}

// ---- column selection ----

/** The query of a selection: the block's filters and ordering, reading only [columns]. A selection does not load relations. */
private fun <T : Any> selectedQuery(columns: Array<out KProperty1<T, *>>, block: QueryBuilder<T>.() -> Unit): Pair<Query, Array<Any?>> {
    if (columns.isEmpty()) throw OrmException("A column selection names at least one column")
    val c = QueryBuilder<T>().apply(block).compile()
    if (c.loads.isNotEmpty()) throw OrmException("A column selection does not load relations: leftJoinAndSelect and a selection cannot be combined")
    val q = c.query
    return Query(q.where, q.order, q.limit, q.offset, lock = q.lock, select = columns.map { it.name }) to c.args
}

/**
 * The rows matching the block, each as a [Projection] of [columns]: only those columns are read (a `select = false` column too, when named).
 * ```
 * products.findSelected(Product::name, Product::price) { where(Product::active eq true); orderBy(Product::name.asc()) }
 * ```
 */
fun <T : Any> CrudRepository<T, *>.findSelected(vararg columns: KProperty1<T, *>, block: QueryBuilder<T>.() -> Unit = {}): List<Projection<T>> =
    selectedQuery(columns, block).let { (q, a) -> findProjected(q, *a) }

/** One page of [findSelected], with the total (`take` and `skip` in the block are replaced by the page). */
fun <T : Any> CrudRepository<T, *>.findSelectedPage(pageable: Pageable, vararg columns: KProperty1<T, *>, block: QueryBuilder<T>.() -> Unit = {}): Page<Projection<T>> =
    selectedQuery(columns, block).let { (q, a) -> findProjectedPage(q, pageable, *a) }

/** One slice of [findSelected]: knows only whether another page exists. */
fun <T : Any> CrudRepository<T, *>.findSelectedSlice(pageable: Pageable, vararg columns: KProperty1<T, *>, block: QueryBuilder<T>.() -> Unit = {}): Slice<Projection<T>> =
    selectedQuery(columns, block).let { (q, a) -> findProjectedSlice(q, pageable, *a) }

/** The first row matching the block as a [Projection] of [columns], or null. */
fun <T : Any> CrudRepository<T, *>.findSelectedOne(vararg columns: KProperty1<T, *>, block: QueryBuilder<T>.() -> Unit = {}): Projection<T>? =
    selectedQuery(columns, block).let { (q, a) -> findProjected(Query(q.where, q.order, 1, q.offset, lock = q.lock, select = q.select), *a).firstOrNull() }

/**
 * One cursor page of [findSelected], ordered by [sort] (then the id), after the cursor [after] (see `findCursor`). The block's where is kept; its
 * ordering and paging are replaced by the cursor's. The [sort] column is read too, to build the next cursor.
 */
fun <T : Any> CrudRepository<T, *>.findSelectedCursor(sort: KProperty1<T, *>, size: Int, after: String? = null, descending: Boolean = false, vararg columns: KProperty1<T, *>, block: QueryBuilder<T>.() -> Unit = {}): CursorPage<Projection<T>> =
    selectedQuery(columns, block).let { (q, a) -> findProjectedCursor(q, sort.name, descending, after, size, *a) }

/** The row with [id] as a [Projection] of [columns], or null. */
fun <T : Any> CrudRepository<T, *>.findSelectedById(id: Any, vararg columns: KProperty1<T, *>): Projection<T>? {
    if (columns.isEmpty()) throw OrmException("A column selection names at least one column")
    @Suppress("UNCHECKED_CAST")
    return (this as CrudRepository<T, Any>).findProjectedById(id, columns.map { it.name })
}

/** `query`, then loads the named relations of the rows in one batch per level (TypeORM `leftJoinAndSelect`, without the join). */
fun <T : Any> CrudRepository<T, *>.queryWith(vararg relations: String, block: QueryBuilder<T>.() -> Unit = {}): List<T> =
    fetch(query(block), *relations)
