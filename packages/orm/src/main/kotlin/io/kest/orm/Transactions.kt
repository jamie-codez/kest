package io.kest.orm

import kotlin.reflect.KClass

/** What `@Transactional` does when a transaction may already be open on the connection. */
enum class Propagation {
    /** Join the open transaction, or start one. The default. */
    REQUIRED,
    /** Always start a new transaction; the open one waits and is unaffected. */
    REQUIRES_NEW,
    /** Join the open transaction if there is one, otherwise run without. */
    SUPPORTS,
    /** Join the open transaction; fail if there is none. */
    MANDATORY,
    /** Run without a transaction; fail if one is open. */
    NEVER,
    /** Run without a transaction; the open one waits. */
    NOT_SUPPORTED,
    /** Inside an open transaction, run in a savepoint that can roll back alone (SQL; on MongoDB it behaves like REQUIRED). Otherwise start one. */
    NESTED,
}

enum class Isolation { DEFAULT, READ_UNCOMMITTED, READ_COMMITTED, REPEATABLE_READ, SERIALIZABLE }

/**
 * Settings of one transaction, the same for `@Transactional` and [TransactionManager.run].
 *  - [isolation] and [readOnly] apply to SQL connections (MongoDB ignores them).
 *  - [timeoutSeconds] (0 = none) is checked before each statement: a transaction past its time fails with [TransactionTimedOutException] and rolls back.
 *  - By default every exception rolls the transaction back. [rollbackFor] limits that to the listed types; [noRollbackFor] commits for the listed types and still rethrows them.
 */
class TransactionOptions @JvmOverloads constructor(
    val propagation: Propagation = Propagation.REQUIRED,
    val isolation: Isolation = Isolation.DEFAULT,
    val readOnly: Boolean = false,
    val timeoutSeconds: Int = 0,
    val rollbackFor: List<Class<out Throwable>> = emptyList(),
    val noRollbackFor: List<Class<out Throwable>> = emptyList(),
) {
    /** Whether [e] rolls the transaction back. `noRollbackFor` wins over `rollbackFor`. */
    fun rollsBackOn(e: Throwable): Boolean = when {
        noRollbackFor.any { it.isInstance(e) } -> false
        rollbackFor.isNotEmpty() -> rollbackFor.any { it.isInstance(e) }
        else -> true
    }
    companion object { @JvmField val DEFAULT = TransactionOptions() }
}

/**
 * Runs code in a transaction on one connection, like TypeORM's `DataSource.transaction()` or Spring's `TransactionTemplate`.
 * Inject it, or take [TransactionManagers] to choose a connection by name.
 * ```
 * tx.run { orders.save(order); stock.save(stock.copy(qty = stock.qty - 1)) }       // both or neither
 * tx.run(TransactionOptions(isolation = Isolation.SERIALIZABLE)) { ... }
 * ```
 */
@io.kest.core.Provided
class TransactionManager(private val store: Datastore, val connection: String) {
    fun <R> run(options: TransactionOptions, block: () -> R): R = store.transaction(options, block)
    fun <R> run(block: () -> R): R = store.transaction(TransactionOptions.DEFAULT, block)

    /** True while the calling thread is inside a transaction on this connection. */
    val active: Boolean get() = store.inTransaction()

    /** Makes the open transaction roll back when it ends, without throwing. */
    fun setRollbackOnly() = store.setRollbackOnly()

    /** A [QueryRunner] on this connection, for raw SQL and transactions you control step by step. */
    fun queryRunner(): QueryRunner = store.createQueryRunner()
}

/** One [TransactionManager] per connection. `@Transactional("main")` and `get("main")` pick by connection name; no name means the only (or `default`) connection. */
@io.kest.core.Provided
class TransactionManagers(private val orm: Orm) {
    private val managers = java.util.concurrent.ConcurrentHashMap<String, TransactionManager>()

    /** The manager of connection [name]; an empty name means the application's only connection (or the one called `default`). */
    @JvmOverloads fun get(name: String = ""): TransactionManager {
        val n = resolve(name)
        return managers.getOrPut(n) { TransactionManager(orm.connection(n), n) }
    }

    fun <R> run(connection: String, options: TransactionOptions, block: () -> R): R = get(connection).run(options, block)

    private fun resolve(name: String): String = when {
        name.isNotEmpty() -> name
        Orm.DEFAULT in orm.connections -> Orm.DEFAULT
        orm.connections.size == 1 -> orm.connections.first()
        else -> throw OrmException("There is more than one connection (${orm.connections.joinToString()}); say which one: @Transactional(\"main\") or transactionManagers.get(\"main\")")
    }
}

/**
 * Wraps a method in a transaction. The processor generates the wrapper at build time (a subclass named `<Class>_Tx`, built instead of the class itself), so there
 * are no runtime proxies: the class and the annotated methods must be `open` (use the Kotlin `allopen` plugin for `@Injectable` classes to avoid writing it),
 * and a self-call from another method of the same class is not wrapped (the same rule as Spring's proxies).
 * On a class it applies to every public method of the class. Suspend and generic methods are not supported.
 *
 * [value] names the connection (empty: the only one). Other settings are those of [TransactionOptions].
 */
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class Transactional(
    val value: String = "",
    val propagation: Propagation = Propagation.REQUIRED,
    val isolation: Isolation = Isolation.DEFAULT,
    val readOnly: Boolean = false,
    val timeout: Int = 0,
    val rollbackFor: Array<KClass<out Throwable>> = [],
    val noRollbackFor: Array<KClass<out Throwable>> = [],
)
