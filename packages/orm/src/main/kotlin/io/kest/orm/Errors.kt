package io.kest.orm

open class OrmException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** The row changed since it was read (its @Version moved) or no longer exists. */
class OptimisticLockException(message: String) : OrmException(message)

/** A unique or primary key constraint was violated. */
class DuplicateKeyException(message: String, cause: Throwable? = null) : OrmException(message, cause)

class EntityNotFoundException(message: String) : OrmException(message)

/** A transactional method was called with no transaction open, and it needs one (`Propagation.MANDATORY`). */
class TransactionRequiredException(message: String) : OrmException(message)

/** The call is not allowed inside a transaction (`Propagation.NEVER`). */
class IllegalTransactionStateException(message: String) : OrmException(message)

/** The transaction was marked rollback-only (an inner `@Transactional` method failed, or `setRollbackOnly()`), so it cannot commit. */
class UnexpectedRollbackException(message: String) : OrmException(message)

/** A transaction ran longer than its timeout. */
class TransactionTimedOutException(message: String) : OrmException(message)
