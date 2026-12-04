package io.kest.orm

/**
 * A connection held for a sequence of calls, like TypeORM's `QueryRunner`. It gives you:
 *  - [query] and [execute]: raw SQL with positional `?` parameters, on the held connection;
 *  - [startTransaction], [commitTransaction], [rollbackTransaction]: a transaction you control step by step;
 *  - [onConnection]: repositories used inside the block run on the same connection, and join its transaction when one is open.
 *
 * ```
 * val runner = orm.queryRunner("main")
 * try {
 *     runner.startTransaction(Isolation.SERIALIZABLE)
 *     runner.onConnection { accounts.save(a.copy(balance = a.balance - 10)) }
 *     runner.execute("insert into audit (note) values (?)", listOf("debit"))
 *     runner.commitTransaction()
 * } finally { runner.release() }
 * ```
 *
 * [release] (or `use`-style closing) returns the connection to the pool and rolls back a transaction still open.
 * A runner is not thread-safe: use it from one thread at a time. Datastores without SQL (MongoDB) do not offer one.
 */
interface QueryRunner : AutoCloseable {
    /** The name of the connection this runner holds. */
    val connection: String

    /** True while the runner holds a pooled connection. */
    val isConnected: Boolean

    /** True between [startTransaction] and [commitTransaction] / [rollbackTransaction]. */
    val isTransactionActive: Boolean

    /** Takes the connection from the pool now. [query], [execute] and [startTransaction] do it on first use. */
    fun connect()

    /** Runs a query and returns its rows, each as a map from column label to value. */
    fun query(sql: String, params: List<Any?> = emptyList()): List<Map<String, Any?>>

    /** Runs a statement that changes rows and returns how many rows it changed. */
    fun execute(sql: String, params: List<Any?> = emptyList()): Long

    /** Opens a transaction on the held connection. Repositories used in [onConnection] join it. */
    fun startTransaction(isolation: Isolation = Isolation.DEFAULT)

    /** Commits the transaction. If something inside it asked for a rollback, rolls back and throws [UnexpectedRollbackException]. */
    fun commitTransaction()

    /** Rolls the transaction back. */
    fun rollbackTransaction()

    /**
     * Runs [block] with the held connection as the current one: repositories inside it use this connection, and join the open transaction
     * if there is one. Without a transaction, each repository call still runs in its own transaction on this connection.
     */
    fun <R> onConnection(block: () -> R): R

    /** Returns the connection to the pool. Rolls back a transaction that is still open. Calling it again does nothing. */
    fun release()

    override fun close() = release()
}
