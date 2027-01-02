package io.kest.orm

/**
 * What a database plugin implements (orm-postgres, orm-mysql, orm-mongo...). Repositories only talk to this, so the same
 * generated code runs on SQL and document stores.
 *
 * Atomicity contract, which every implementation must keep:
 *  - each method either fully happens or does not happen (single statement, or its own transaction);
 *  - inside [transaction] they all join the one transaction;
 *  - [save] is one statement (an upsert), never a read followed by a write.
 */
interface Datastore : AutoCloseable {
    val name: String

    /** Runs [block] atomically on this datastore. Nested calls join the outer transaction. Throwing rolls everything back. */
    fun <R> transaction(block: () -> R): R

    /** Like [transaction] with a propagation, isolation, read-only flag, timeout and rollback rules. The default honours none of them but joins or starts a transaction. */
    fun <R> transaction(options: TransactionOptions, block: () -> R): R = transaction(block)

    /** True while the calling thread has a transaction open on this datastore. */
    fun inTransaction(): Boolean = false

    /** Marks the open transaction so it rolls back when it ends. */
    fun setRollbackOnly() {}

    /**
     * The repository this datastore offers for an entity, which `OrmModule.forFeature` registers: a `Repository<T>` on SQL, a
     * `MongoRepository<T>` on MongoDB. Each plugin implements it; the default refuses.
     */
    fun <T : Any> repositoryFor(orm: Orm, meta: EntityMeta<T>): Any =
        throw OrmException("Datastore '$name' does not offer repositories, so ${meta.type.simpleName} cannot be registered here")

    /** A connection held across calls, see [QueryRunner]. Only SQL datastores offer one. */
    fun createQueryRunner(): QueryRunner = throw OrmException("Datastore '$name' does not offer a QueryRunner: use transaction(...) instead")

    /** When true, [register] also creates the entity's table / collection. Set by [Orm.Builder.synchronize]. */
    var synchronize: Boolean

    /** Makes the datastore aware of an entity. Called by repositories on construction. */
    fun register(meta: EntityMeta<*>)

    /** Creates missing tables / collections for every registered entity. Safe to call repeatedly. */
    fun createSchema()

    fun <T : Any> insert(meta: EntityMeta<T>, entity: T): T
    fun <T : Any> insertAll(meta: EntityMeta<T>, entities: List<T>): List<T>

    /** Insert-or-replace by key in ONE statement. */
    fun <T : Any> upsert(meta: EntityMeta<T>, entity: T): T

    /** Replaces an existing row. With a @Version it must still match, else [OptimisticLockException]. Missing row: [EntityNotFoundException]. */
    fun <T : Any> update(meta: EntityMeta<T>, entity: T): T

    fun <T : Any> findById(meta: EntityMeta<T>, id: Any): T?
    fun <T : Any> find(meta: EntityMeta<T>, query: Query, args: Array<Any?>): List<T>
    fun count(meta: EntityMeta<*>, query: Query, args: Array<Any?>): Long
    fun delete(meta: EntityMeta<*>, query: Query, args: Array<Any?>): Long

    /**
     * Bulk `UPDATE ... SET ... WHERE`: [set] applied to every row matching [query]; returns the rows changed. A `@Version` is neither checked nor
     * bumped. Only SQL and MongoDB datastores implement it.
     */
    fun updateWhere(meta: EntityMeta<*>, query: Query, args: Array<Any?>, set: List<Assignment>): Long =
        throw OrmException("Datastore '$name' does not support bulk updates: use update(entity) instead")

    /**
     * Loads parents WITH one relation in a single joined query (`LEFT JOIN`), or returns null when this datastore (or this relation / query shape) cannot,
     * in which case the repository falls back to batched loading. Only SQL datastores implement it.
     */
    fun <T : Any> findJoined(meta: EntityMeta<T>, query: Query, args: Array<Any?>, relation: Relation<T>): List<T>? = null

    /**
     * True when a query on this datastore can filter on one property of [relation] by itself (SQL does it with `EXISTS`). When false the repository
     * looks the related ids up first and filters on those, which also works across databases, for several hops, and on MongoDB.
     */
    fun supportsRelationFilter(meta: EntityMeta<*>, relation: Relation<*>): Boolean = false

    /**
     * Reads the columns named by [query]'s `select` from the rows matching [query], each joined to the related rows of [joins]. A column is a property of
     * the entity, or `relation.property` for a joined one. Each row is a map from those names to values. Only SQL datastores implement it.
     */
    fun projectJoined(meta: EntityMeta<*>, query: Query, args: Array<Any?>, joins: List<ResolvedJoin>): List<Map<String, Any?>> =
        throw OrmException("Datastore '$name' does not support joins: use a SQL connection")

    /** The number of joined rows [query] returns, ignoring its paging. Only SQL datastores implement it. */
    fun countJoined(meta: EntityMeta<*>, query: Query, args: Array<Any?>, joins: List<ResolvedJoin>): Long =
        throw OrmException("Datastore '$name' does not support joins: use a SQL connection")

    /**
     * Runs a grouped query (see [AggregateSpec]) and returns its rows as maps from output name to value. Only SQL datastores implement it.
     */
    fun aggregate(meta: EntityMeta<*>, spec: AggregateSpec, args: Array<Any?>): List<Map<String, Any?>> =
        throw OrmException("Datastore '$name' does not support grouped queries (groupBy, aggregates): use a SQL connection")

    /**
     * Reads only the columns named by [query]'s `select` (stored property names) from the rows that match, each as a map from property name to
     * value, read the way the entity reads that property (transformers included). Relations are not loaded. A column with `select = false` is
     * read when it is named. Only SQL and MongoDB datastores implement it.
     */
    fun <T : Any> project(meta: EntityMeta<T>, query: Query, args: Array<Any?>): List<Map<String, Any?>> =
        throw OrmException("Datastore '$name' does not support column selection")

    /** Round-trips to the database; throws if it cannot be reached. Used by health checks. */
    fun ping() {}

    /** Hand-written SQL (`@SqlQuery`, `@NativeQuery`): the rows as [meta], ordered and paged by [window]. Document stores throw. */
    fun <T : Any> nativeQuery(meta: EntityMeta<T>, sql: String, args: Array<Any?>, window: NativeWindow = NativeWindow.NONE): List<T> =
        throw OrmException("Datastore '$name' does not support raw SQL (@SqlQuery, @NativeQuery)")

    /** Hand-written SQL returning each row as a map from column label to value. */
    fun nativeRows(sql: String, args: Array<Any?>, window: NativeWindow = NativeWindow.NONE): List<Map<String, Any?>> =
        throw OrmException("Datastore '$name' does not support raw SQL (@SqlQuery, @NativeQuery)")

    /** Hand-written SQL returning the first column of the first row, or null when there is none. */
    fun nativeValue(sql: String, args: Array<Any?>): Any? =
        throw OrmException("Datastore '$name' does not support raw SQL (@SqlQuery, @NativeQuery)")

    /** Hand-written update or delete (`@Modifying`): the number of changed rows. */
    fun nativeUpdate(sql: String, args: Array<Any?>): Long =
        throw OrmException("Datastore '$name' does not support raw SQL (@SqlQuery, @NativeQuery)")
}
