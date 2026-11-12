package io.kest.orm

import io.kest.core.*
import kotlin.reflect.KProperty1

/**
 * A typed query builder over property references (the part of Drizzle and Prisma that matters on the JVM): a renamed or mistyped property is a compile error.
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

fun KProperty1<*, *>.asc() = SortOrder(name, false)
fun KProperty1<*, *>.desc() = SortOrder(name, true)

class QueryBuilder<T : Any> {
    private var where: Where? = null; private var orders: List<SortOrder> = emptyList(); private var max: Int? = null; private var skip: Int? = null
    fun where(w: Where) { where = w }
    fun orderBy(vararg o: SortOrder) { orders = o.toList() }
    fun limit(n: Int) { max = n }
    fun offset(n: Int) { skip = n }
    internal fun compile(): Pair<Query, Array<Any?>> {
        val args = ArrayList<Any?>(); val cond = where?.build?.invoke(args)
        return Query(cond, orders.map { Order(it.property, it.descending) }, max, skip) to args.toTypedArray()
    }
}

fun <T : Any> CrudRepository<T, *>.query(block: QueryBuilder<T>.() -> Unit): List<T> = QueryBuilder<T>().apply(block).compile().let { (q, a) -> findWhere(q, *a) }
fun <T : Any> CrudRepository<T, *>.queryOne(block: QueryBuilder<T>.() -> Unit): T? = QueryBuilder<T>().apply { block(); limit(1) }.compile().let { (q, a) -> findWhere(q, *a).firstOrNull() }
fun <T : Any> CrudRepository<T, *>.queryCount(block: QueryBuilder<T>.() -> Unit = {}): Long = QueryBuilder<T>().apply(block).compile().let { (q, a) -> countWhere(q, *a) }
fun <T : Any> CrudRepository<T, *>.queryPage(page: Pageable, block: QueryBuilder<T>.() -> Unit = {}): Page<T> = QueryBuilder<T>().apply(block).compile().let { (q, a) -> findPage(q, page, *a) }
fun <T : Any> CrudRepository<T, *>.querySlice(page: Pageable, block: QueryBuilder<T>.() -> Unit = {}): Slice<T> = QueryBuilder<T>().apply(block).compile().let { (q, a) -> findSlice(q, page, *a) }
