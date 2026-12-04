package io.kest.orm

import io.kest.core.*
import kotlin.reflect.KProperty1

/** An aggregate function of a grouped query. */
enum class AggregateFn { COUNT, SUM, AVG, MIN, MAX }

/** An aggregate expression: `COUNT(*)` when [property] is null, otherwise the function over that property's column. */
class Aggregate(val fn: AggregateFn, val property: String? = null)

/** One output column of a grouped query: [expression] under the name [alias]. */
class AggregateSelect(val expression: Aggregate, val alias: String)

/** `HAVING <expression> <op> ?`, with the value at argument position [arg]. */
class Having(val expression: Aggregate, val op: Op, val arg: Int)

/**
 * A grouped query, in SQL order: `WHERE`, `GROUP BY` [groupBy], `HAVING` (all [having] parts, joined with AND), `ORDER BY` [order] (output names), then
 * `LIMIT` and `OFFSET`. The rows come back with one key per output name: each grouped property under its name, each aggregate under its alias.
 */
class AggregateSpec(
    val where: Condition?,
    val groupBy: List<String>,
    val select: List<AggregateSelect>,
    val having: List<Having>,
    val order: List<Order>,
    val limit: Int?,
    val offset: Int?,
)

/** An aggregate expression in a select or a `having`: `QrAccount::balance.sum()`, or [countAll] for `COUNT(*)`. */
class Agg internal constructor(internal val aggregate: Aggregate)

fun countAll(): Agg = Agg(Aggregate(AggregateFn.COUNT))
fun KProperty1<*, *>.count(): Agg = Agg(Aggregate(AggregateFn.COUNT, name))
fun KProperty1<*, *>.sum(): Agg = Agg(Aggregate(AggregateFn.SUM, name))
fun KProperty1<*, *>.avg(): Agg = Agg(Aggregate(AggregateFn.AVG, name))
fun KProperty1<*, *>.min(): Agg = Agg(Aggregate(AggregateFn.MIN, name))
fun KProperty1<*, *>.max(): Agg = Agg(Aggregate(AggregateFn.MAX, name))

/** A condition on an aggregate, for [AggregateBuilder.having]. Values are bound as parameters. */
class HavingWhere internal constructor(internal val build: (MutableList<Any?>) -> Having)

infix fun Agg.gt(value: Any): HavingWhere = HavingWhere { a -> a += value; Having(aggregate, Op.GT, a.size - 1) }
infix fun Agg.ge(value: Any): HavingWhere = HavingWhere { a -> a += value; Having(aggregate, Op.GE, a.size - 1) }
infix fun Agg.lt(value: Any): HavingWhere = HavingWhere { a -> a += value; Having(aggregate, Op.LT, a.size - 1) }
infix fun Agg.le(value: Any): HavingWhere = HavingWhere { a -> a += value; Having(aggregate, Op.LE, a.size - 1) }
infix fun Agg.eq(value: Any): HavingWhere = HavingWhere { a -> a += value; Having(aggregate, Op.EQ, a.size - 1) }
infix fun Agg.ne(value: Any): HavingWhere = HavingWhere { a -> a += value; Having(aggregate, Op.NE, a.size - 1) }

/**
 * The grouped query of [queryRaw]: group by properties, select aggregates under names, filter the groups with `having`, and order by output names.
 * ```
 * val totals = accounts.queryRaw {
 *     groupBy(Account::holder)
 *     select("n", countAll())
 *     select("total", Account::balance.sum())
 *     having(Account::balance.sum() gt 100L)
 *     orderBy("total", desc = true)
 * }
 * ```
 * Values come back as the database's types (a SUM is a BigDecimal on PostgreSQL and MySQL). Only SQL connections run grouped queries.
 */
class AggregateBuilder<T : Any> {
    private var where: Where? = null
    private val groups = ArrayList<String>()
    private val selects = ArrayList<AggregateSelect>()
    private val havings = ArrayList<HavingWhere>()
    private val orders = ArrayList<Order>()
    private var max: Int? = null
    private var skipCount: Int? = null

    fun where(w: Where) { where = w }
    /** Adds [w] to the condition with AND (the first call just sets it). */
    fun andWhere(w: Where) { where = where?.and(w) ?: w }
    /** Adds [w] to the condition with OR (the first call just sets it). */
    fun orWhere(w: Where) { where = where?.or(w) ?: w }
    /** Groups the rows by these properties. Each one comes back under its name. */
    fun groupBy(vararg properties: KProperty1<T, *>) { groups += properties.map { it.name } }
    /** An output column: [expression] under the name [alias]. */
    fun select(alias: String, expression: Agg) { selects += AggregateSelect(expression.aggregate, alias) }
    /** Keeps the groups for which [condition] holds. Several calls are joined with AND. */
    fun having(condition: HavingWhere) { havings += condition }
    /** Orders by an output name: a grouped property or an alias from [select]. */
    fun orderBy(name: String, desc: Boolean = false) { orders += Order(name, desc) }
    fun limit(n: Int) { max = n }
    fun take(n: Int) = limit(n)
    fun offset(n: Int) { skipCount = n }
    fun skip(n: Int) = offset(n)

    internal fun compile(): Pair<AggregateSpec, Array<Any?>> {
        require(groups.isNotEmpty() || selects.isNotEmpty()) { "A grouped query needs a groupBy or a select" }
        val args = ArrayList<Any?>()
        val cond = where?.build?.invoke(args)
        val having = havings.map { it.build(args) }
        return AggregateSpec(cond, groups.toList(), selects.toList(), having, orders.toList(), max, skipCount) to args.toTypedArray()
    }
}

/**
 * Grouped and aggregate rows (TypeORM `getRawMany` on a grouped select). Each row maps output names to values. SQL connections only: a MongoDB
 * connection throws [OrmException]. For plain rows of an entity, use [query].
 */
fun <T : Any> CrudRepository<T, *>.queryRaw(block: AggregateBuilder<T>.() -> Unit): List<Map<String, Any?>> {
    val (spec, args) = AggregateBuilder<T>().apply(block).compile()
    return aggregateRows(spec, *args)
}
