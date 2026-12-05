package io.kest.orm

/**
 * Collect changes, then apply them together: the core of a unit of work: queued writes applied together on `flush()`.
 * Nothing is written until [flush], which runs everything in order in ONE transaction, so either all of it happens or none of it does.
 * ```
 * val uow = UnitOfWork(transactionManagers.get("main"))
 * val order = uow.persist(orders, Order(customerId = id, total = 40))
 * uow.persist(stock, stock.findById("A1")!!.copy(qty = 9))
 * uow.remove(carts, cart)
 * uow.flush()                         // one transaction
 * order.get()                         // the saved order, with the id the database gave it
 * ```
 * [find] keeps an identity map: asking for the same id twice gives the same instance, and the unit sees its own pending writes after a flush. Entities are immutable
 * (data classes), so there is no automatic change detection: you [persist] the changed copy.
 * A unit is for one piece of work (a request); it is not thread-safe.
 */
class UnitOfWork(private val tx: TransactionManager) {
    class Staged<T> internal constructor() { internal var value: T? = null; internal var done = false
        /** The entity as stored (generated id, timestamps), available after [UnitOfWork.flush]. */
        fun get(): T = if (done) value!! else throw IllegalStateException("Call flush() before reading a staged entity") }

    private val ops = ArrayList<() -> Unit>()
    private val identity = HashMap<Pair<Any, Any>, Any>()
    val pending: Int get() = ops.size

    fun <T : Any, ID : Any> persist(repo: CrudRepository<T, ID>, entity: T): Staged<T> {
        val staged = Staged<T>()
        ops += { val saved = repo.save(entity); staged.value = saved; staged.done = true; @Suppress("UNCHECKED_CAST") (repo.idOf(saved) as? Any)?.let { identity[repo to it] = saved } }
        return this.let { staged }
    }
    fun <T : Any, ID : Any> remove(repo: CrudRepository<T, ID>, entity: T) { ops += { repo.delete(entity); repo.idOf(entity)?.let { identity.remove(repo to it) } } }
    fun <T : Any, ID : Any> removeById(repo: CrudRepository<T, ID>, id: ID) { ops += { repo.deleteById(id); identity.remove(repo to id) } }

    /** Reads through the identity map: the same id gives the same instance for the life of the unit. */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any, ID : Any> find(repo: CrudRepository<T, ID>, id: ID): T? = (identity[repo to id] as T?) ?: repo.findById(id)?.also { identity[repo to id] = it }

    /** Applies the queued changes in one transaction and returns how many there were. If one fails, none is applied and the queue is kept so you can inspect or [clear] it. */
    fun flush(): Int {
        val batch = ops.toList(); if (batch.isEmpty()) return 0
        tx.run { batch.forEach { it() } }
        ops.clear(); return batch.size
    }
    fun clear() { ops.clear(); identity.clear() }
}
