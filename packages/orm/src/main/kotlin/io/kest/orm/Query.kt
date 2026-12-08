package io.kest.orm

import java.util.concurrent.ConcurrentHashMap

enum class Op { EQ, NE, LT, LE, GT, GE, LIKE, STARTS_WITH, ENDS_WITH, CONTAINS, IN, NOT_IN, BETWEEN, IS_NULL, IS_NOT_NULL, TRUE, FALSE }

/** A filter tree. Values are not embedded: [Cmp.arg] is a position in the argument array passed at call time. */
sealed interface Condition
class Cmp(val property: String, val op: Op, val arg: Int = -1) : Condition   // BETWEEN uses arg and arg + 1
class And(val parts: List<Condition>) : Condition
class Or(val parts: List<Condition>) : Condition
class Not(val inner: Condition) : Condition
/**
 * The parent matches when one related row (through [relation]) satisfies all of [inner] at once: TypeORM `innerJoin` with a condition. Built by
 * [matching]; [inner] names the related entity's own properties.
 */
class Match(val relation: String, val inner: Condition) : Condition

class Order(val property: String, val desc: Boolean = false)

/** A row lock for a read inside a transaction: [UPDATE] is `FOR UPDATE`, [SHARE] is `FOR SHARE`. MongoDB has none. */
enum class RowLock { UPDATE, SHARE }

/** One `set` of a bulk update: [property] takes [value], which is passed as a parameter, never written into the SQL. */
class Assignment(val property: String, val value: Any?)

/**
 * A reusable query shape. The processor builds one per derived repository method (`findByEmailAndActive`) once, so a
 * datastore can translate it to SQL / BSON once and cache the result on the query itself.
 */
class Query(
    val where: Condition? = null,
    val order: List<Order> = emptyList(),
    val limit: Int? = null,
    val offset: Int? = null,
    /** Set by `@QueryCache` on a derived method: its results are kept in the connection's query cache. */
    val cache: QueryCacheSpec? = null,
    /** Set by [QueryBuilder.lock]: the rows read are locked until the transaction ends. */
    val lock: RowLock? = null,
    /**
     * The stored property names to read, when the read returns a [Projection] of some columns instead of whole entities
     * (`findSelected`, `@Select`). Null for a whole-entity read. Relations are not loaded for a projection.
     */
    val select: List<String>? = null,
) {
    private val compiled = ConcurrentHashMap<Any, Any>()

    /** Datastore-side cache slot, keyed by whatever the datastore likes (usually itself + the entity). */
    @Suppress("UNCHECKED_CAST")
    fun <V : Any> cached(key: Any, build: () -> V): V = compiled.getOrPut(key, build) as V

    companion object {
        val ALL = Query()
    }
}
