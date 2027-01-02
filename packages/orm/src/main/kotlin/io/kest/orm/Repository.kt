package io.kest.orm

/** What every `@Repository` interface inherits. All methods are atomic; see [Datastore]. */
interface CrudRepository<T : Any, ID : Any> {
    /** Insert when new, otherwise one-statement upsert (or a version-checked update when the entity has a @Version). */
    fun save(entity: T): T
    fun insert(entity: T): T
    fun update(entity: T): T

    /** All or nothing: if one entity fails, none are stored. */
    fun saveAll(entities: List<T>): List<T>

    /**
     * Inserts every entity as a new row, in one batch. All or nothing: a duplicate key stores none of them. Unlike [saveAll], an entity
     * whose row already exists is an error, not an update.
     */
    fun insertMany(entities: List<T>): List<T>

    fun findById(id: ID): T?

    /** Java-friendly [findById]. */
    fun findOptional(id: ID): java.util.Optional<T> = java.util.Optional.ofNullable(findById(id))
    fun findAll(): List<T>
    /** All rows in [sort] order. */
    fun findAll(sort: io.kest.core.Sort): List<T>
    /**
     * One page of all rows, with the total: `repo.findAll(PageRequest.of(1, 20, Sort.by("name")))`. Pages count from 1. The order is always stable (the id is the last sort key), so no row
     * is repeated or skipped between pages. A sort naming something that is not a stored property throws `InvalidPagingException`.
     */
    fun findAll(pageable: io.kest.core.Pageable): io.kest.core.Page<T>
    /** One page of the rows matching [query] (see [findWhere]), with the total. */
    fun findPage(query: Query, pageable: io.kest.core.Pageable, vararg args: Any?): io.kest.core.Page<T>
    /** How many rows match [query]. */
    fun countWhere(query: Query, vararg args: Any?): Long
    /** The rows of a grouped query (see [AggregateSpec]), each as a map from output name to value. */
    fun aggregateRows(spec: AggregateSpec, vararg args: Any?): List<Map<String, Any?>>
    /** The id of an entity as this repository sees it (null for a new, unsaved entity). */
    fun idOf(entity: T): Any?
    /**
     * Cursor (keyset) paging: the [size] rows after [after] when ordered by [sort] (then the id), for lists that people scroll or that sync to other systems. Pass the `nextCursor` of one page as `after` of the next.
     * Unlike offset paging it stays fast on a huge table and never repeats or skips a row when rows are added or removed between requests. [sort] must be a stored property that is never null.
     */
    fun findCursor(query: Query, sort: String, descending: Boolean, after: String?, size: Int, vararg args: Any?): io.kest.core.CursorPage<T>
    /** Like [findPage] without the COUNT: knows only whether another page exists. */
    fun findSlice(query: Query, pageable: io.kest.core.Pageable, vararg args: Any?): io.kest.core.Slice<T>
    fun existsById(id: ID): Boolean
    fun count(): Long
    fun deleteById(id: ID): Boolean
    fun delete(entity: T): Boolean
    fun deleteAll(): Long

    /** Loads declared relations for [entities] ("pets", or "pets.toys" for nested), one batched query per level. Returns copies with the relations filled in. */
    fun fetch(entities: List<T>, vararg relations: String): List<T>
    fun fetch(entity: T, vararg relations: String): T
    /** [findById] plus the named relations. */
    fun findWith(id: ID, vararg relations: String): T?
    fun findAllWith(vararg relations: String): List<T>

    /** Like [findAllWith] for ONE relation, but fetched with a single SQL `LEFT JOIN` instead of a second query. Falls back to batched loading where a join is not possible (MongoDB, many-to-many, a relation on another database, a limit). */
    fun findAllJoined(relation: String): List<T>
    fun findJoined(id: ID, relation: String): T?
    fun findWhereJoined(relation: String, query: Query, vararg args: Any?): List<T>

    /** Adds links from [id] to [targetIds] in the junction table of a `@JoinTable` relation. Links that exist are left as they are; for a to-one relation the new link replaces the old. */
    fun link(id: ID, relation: String, vararg targetIds: Any)
    /** Removes the links from [id] to [targetIds] (all its links when none are given); returns how many were removed. */
    fun unlink(id: ID, relation: String, vararg targetIds: Any): Long

    /** Soft delete (needs a `@DeleteDate` property): clears the stamp. Returns false when the row does not exist. */
    fun restore(id: ID): Boolean
    /** Really removes the row, soft-deleted or not (with the cascades of `deleteById`). */
    fun hardDelete(id: ID): Boolean
    /** Reads that include soft-deleted rows. */
    fun findByIdIncludingDeleted(id: ID): T?
    fun findAllIncludingDeleted(): List<T>

    /** Escape hatch for dynamic queries: [Query] built by hand, values passed by position. */
    fun findWhere(query: Query, vararg args: Any?): List<T>

    /** The rows of [query] as [Projection]s of the columns its `select` names. Whole entities are not loaded. */
    fun findProjected(query: Query, vararg args: Any?): List<Projection<T>> = throw OrmException("This repository does not support column selection")
    /** One page of [findProjected], with the total (see [findPage]). */
    fun findProjectedPage(query: Query, pageable: io.kest.core.Pageable, vararg args: Any?): io.kest.core.Page<Projection<T>> = throw OrmException("This repository does not support column selection")
    /** One slice of [findProjected] (see [findSlice]). */
    fun findProjectedSlice(query: Query, pageable: io.kest.core.Pageable, vararg args: Any?): io.kest.core.Slice<Projection<T>> = throw OrmException("This repository does not support column selection")
    /** One cursor page of [findProjected] (see [findCursor]). The [sort] column is read too, to build the next cursor. */
    fun findProjectedCursor(query: Query, sort: String, descending: Boolean, after: String?, size: Int, vararg args: Any?): io.kest.core.CursorPage<Projection<T>> = throw OrmException("This repository does not support column selection")
    /** The row with [id] as a [Projection] of [select] (stored property names), or null. */
    fun findProjectedById(id: ID, select: List<String>): Projection<T>? = throw OrmException("This repository does not support column selection")

    // ---- the same reads with an optional column list: pass `columns` and the rows come back as Projections of those columns ----
    // Kotlin cannot give one method two return types, so a read with columns is an overload, not a default argument.

    /** [findById] as a [Projection] of [columns] (stored property names), or null. */
    fun findById(id: ID, columns: List<String>): Projection<T>? = findProjectedById(id, columns)
    /** Every row as a [Projection] of [columns]. */
    fun findAll(columns: List<String>): List<Projection<T>> = findProjected(Query(select = columns))
    /** Every row in [sort] order, as a [Projection] of [columns]. */
    fun findAll(sort: io.kest.core.Sort, columns: List<String>): List<Projection<T>>
    /** One page of every row, as a [Projection] of [columns], with the total. */
    fun findAll(pageable: io.kest.core.Pageable, columns: List<String>): io.kest.core.Page<Projection<T>> = findProjectedPage(Query(select = columns), pageable)

    // Typed column selection: the same as the string forms, but a misspelt or renamed property does not compile.
    // `repo.findAll(Account::name, Account::email)` reads the columns of those two properties.
    /** Every row as a [Projection] of the given properties. */
    fun findAll(vararg columns: kotlin.reflect.KProperty1<T, *>): List<Projection<T>> = findAll(columns.map { it.name })
    /** The row with [id] as a [Projection] of the given properties, or null. */
    fun findById(id: ID, vararg columns: kotlin.reflect.KProperty1<T, *>): Projection<T>? = findById(id, columns.map { it.name })
    /** One page of every row, as a [Projection] of the given properties, with the total. */
    fun findAll(pageable: io.kest.core.Pageable, vararg columns: kotlin.reflect.KProperty1<T, *>): io.kest.core.Page<Projection<T>> = findAll(pageable, columns.map { it.name })

    /**
     * Bulk `UPDATE ... SET ... WHERE` on the rows matching [query], with [set] assignments (see `updateWhere { }`). Soft-deleted rows are left alone.
     * A `@Version` is neither checked nor bumped, and entities are not loaded, so use it for set-based changes, not to save an entity.
     */
    fun updateRows(query: Query, set: List<Assignment>, vararg args: Any?): Long = throw OrmException("This repository does not support bulk updates")
    /** Bulk delete of the rows matching [query] (a soft delete when the entity has a `@DeleteDate`). Returns how many were removed. */
    fun deleteRows(query: Query, vararg args: Any?): Long = throw OrmException("This repository does not support bulk deletes")
}

/** Base of every generated `<Repository>_Impl`. Derived-query methods call the protected helpers. */
abstract class BaseRepository<T : Any, ID : Any>(
    connection: Datastore,
    protected val meta: EntityMeta<T>,
    private val orm: Orm? = null,
) : CrudRepository<T, ID> {

    /** Writes go through the connection's query cache when it has one, so they drop its cached results. [Orm.connection] stays the plain store. */
    protected val store: Datastore = orm?.writerFor(connection.name) ?: connection
    private val resultCache: QueryResultCache? = orm?.cacheOrNull(connection.name)

    private fun storeFor(connection: String): Datastore =
        if (connection.isEmpty()) store else (orm ?: throw OrmException("Relation to connection '$connection' needs the Orm this repository was created with")).writerFor(connection)

    override fun fetch(entities: List<T>, vararg relations: String): List<T> = RelationLoader.load(meta, entities, relations.toList(), ::storeFor)
    override fun fetch(entity: T, vararg relations: String): T = fetch(listOf(entity), *relations).first()
    override fun findWith(id: ID, vararg relations: String): T? = findById(id)?.let { fetch(it, *relations) }
    override fun findAllWith(vararg relations: String): List<T> = fetch(findAll(), *relations)

    private fun relation(name: String) = meta.relations[name] ?: throw OrmException("${meta.type.simpleName} has no relation '$name'. Declared: ${meta.relations.keys.ifEmpty { setOf("none") }.joinToString()}")
    override fun link(id: ID, relation: String, vararg targetIds: Any) = Cascades.link(::storeFor, meta, relation(relation), id, targetIds.toList())
    override fun unlink(id: ID, relation: String, vararg targetIds: Any): Long = Cascades.unlink(::storeFor, meta, relation(relation), id, targetIds.toList())


    init {
        store.register(meta)
        registerTargets(meta, HashSet())
    }

    /** Makes the datastores aware of every entity reachable through relations NOW, so tables are never created in the middle of a cascading save. */
    private fun registerTargets(m: EntityMeta<*>, seen: MutableSet<String>) {
        if (!seen.add(m.name)) return
        @Suppress("UNCHECKED_CAST")
        for (rel in (m as EntityMeta<Any>).relations.values) {
            runCatching { storeFor(rel.connection).register(rel.target) }          // a relation to a connection that is not configured fails when used, not here
            rel.through?.let { runCatching { storeFor(rel.throughConnection).register(it) } }
            rel.junction?.let { j -> runCatching { storeFor(j.connection).register(j.meta(m, rel.target)) } }
            registerTargets(rel.target, seen)
        }
    }

    private val persists = meta.relations.values.any { Cascade.PERSIST in it.cascade }
    private val removes = meta.relations.values.any { Cascade.REMOVE in it.cascade || it.junction != null }
    private val lazyRelations = meta.relations.values.filter { it.lazy }

    /** Gives every lazy relation of a freshly read entity a loader that runs its query on first access. */
    private fun attach(e: T, skip: String? = null): T {
        var out = e
        for (rel in lazyRelations) if (rel.name != skip) out = rel.setLazy!!(out) { RelationLoader.load(meta, listOf(e), listOf(rel.name), ::storeFor).first().let(rel.get) }
        return out
    }
    private fun attach(list: List<T>, skip: String? = null): List<T> = if (lazyRelations.isEmpty()) list else list.map { attach(it, skip) }

    override fun save(entity: T): T =
        if (persists) store.transaction { Cascades.save(store, meta, entity, ::storeFor) } else Cascades.saveOne(store, meta, entity)

    override fun insert(entity: T): T = store.insert(meta, Soft.stamp(meta, entity, true))
    override fun update(entity: T): T = store.update(meta, Soft.stamp(meta, entity, false))

    override fun saveAll(entities: List<T>): List<T> = when {
        entities.isEmpty() -> emptyList()
        !persists && entities.all { meta.isNew(it) } -> store.insertAll(meta, entities.map { Soft.stamp(meta, it, true) })
        else -> store.transaction { entities.map { save(it) } }
    }

    override fun insertMany(entities: List<T>): List<T> =
        if (entities.isEmpty()) emptyList() else store.insertAll(meta, entities.map { Soft.stamp(meta, it, true) })

    private val soft = meta.deleteColumn != null

    /** The row with [id] that this repository owns: soft-deleted rows only when [live] is false. A plain store lookup when no filter applies. */
    private fun loadById(id: ID, live: Boolean): T? {
        if (meta.discriminator == null && (!live || !soft)) return store.findById(meta, id)
        val (q, a) = Soft.scoped(meta, byId, arrayOf(id), live)
        return store.find(meta, q, a).firstOrNull()
    }

    /** Deletes the row with [id] that this repository owns (soft-deleted rows too when [live] is false). */
    private fun deleteRow(id: ID, live: Boolean): Long = Soft.scoped(meta, byId, arrayOf(id), live).let { (q, a) -> store.delete(meta, q, a) }

    // Reads of the whole table or by id are cached only when the connection's query cache is alwaysEnabled (spec null otherwise).
    // Cache keys use the class name, not the table: the children of a table inheritance share one table.
    override fun findById(id: ID): T? = cachedRows(null, { builtInShape(meta, "byId") }, arrayOf(id)) {
        listOfNotNull(loadById(id, live = true))
    }.firstOrNull()?.let { attach(it) }
    override fun findAll(): List<T> = attach(cachedRows(null, { builtInShape(meta, "all") }, NO_ARGS) { scopedFind(Query.ALL, NO_ARGS) })
    override fun existsById(id: ID): Boolean = findById(id) != null
    override fun count(): Long = cachedCount(null, { builtInShape(meta, "count") }, NO_ARGS) { Soft.scoped(meta, Query.ALL, NO_ARGS).let { (q, a) -> store.count(meta, q, a) } }

    // ---- pagination ----
    /** The sort asked for, checked against the stored properties, with the id as the final key so that pages never overlap. */
    private fun orderFor(base: List<Order>, sort: io.kest.core.Sort): List<Order> {
        val wanted = if (sort.isSorted) sort.orders.map { o ->
            if (meta.columns.none { it.property == o.property }) throw io.kest.core.InvalidPagingException("Cannot sort by '${o.property}'. Sortable: ${meta.columns.joinToString { it.property }}")
            Order(o.property, o.descending)
        } else base
        return if (wanted.any { it.property == meta.idColumn.property }) wanted else wanted + Order(meta.idColumn.property)
    }
    private fun windowed(q: Query, p: io.kest.core.Pageable, extra: Int = 0): Query {
        val off = p.offset
        if (off > Int.MAX_VALUE) throw io.kest.core.InvalidPagingException("page ${p.page} is too far into the result")
        return Query(q.where, orderFor(q.order, p.sort), p.size + extra, off.toInt(), q.cache, q.lock, q.select)
    }
    override fun findAll(sort: io.kest.core.Sort): List<T> = findWhere(Query(null, orderFor(emptyList(), sort)))
    override fun findAll(pageable: io.kest.core.Pageable): io.kest.core.Page<T> = findPage(Query.ALL, pageable)
    override fun findAll(sort: io.kest.core.Sort, columns: List<String>): List<Projection<T>> = findProjected(Query(null, orderFor(emptyList(), sort), select = columns))
    override fun findPage(query: Query, pageable: io.kest.core.Pageable, vararg args: Any?): io.kest.core.Page<T> = pageOf(query, arrayOf(*args), pageable)
    override fun findSlice(query: Query, pageable: io.kest.core.Pageable, vararg args: Any?): io.kest.core.Slice<T> = sliceOf(query, arrayOf(*args), pageable)
    override fun countWhere(query: Query, vararg args: Any?): Long = queryCount(query, arrayOf(*args))
    override fun idOf(entity: T): Any? = if (meta.isNew(entity)) null else meta.idOf(entity)

    override fun findCursor(query: Query, sort: String, descending: Boolean, after: String?, size: Int, vararg args: Any?): io.kest.core.CursorPage<T> {
        if (size < 1) throw io.kest.core.InvalidPagingException("size must be 1 or more, was $size")
        val col = meta.columns.firstOrNull { it.property == sort } ?: throw io.kest.core.InvalidPagingException("Cannot page by '$sort'. Sortable: ${meta.columns.joinToString { it.property }}")
        val idCol = meta.idColumn
        val a = ArrayList<Any?>(args.toList()); var where = query.where
        if (after != null) {
            val (v, id) = Cursors.decode(after, col.type, idCol.type)
            val cmp = if (descending) Op.LT else Op.GT
            a += v; a += id
            val keyset = Or(listOf(Cmp(sort, cmp, a.size - 2), And(listOf(Cmp(sort, Op.EQ, a.size - 2), Cmp(idCol.property, cmp, a.size - 1)))))
            where = if (where == null) keyset else And(listOf(where, keyset))
        }
        val order = listOf(Order(sort, descending)) + if (sort == idCol.property) emptyList() else listOf(Order(idCol.property, descending))
        val pageQuery = Query(where, order, size + 1, lock = query.lock)
        val args = a.toTypedArray()
        // The page and its next cursor are read as one result. A cached page keeps the cursor it was read with, so the cursor never outlives the
        // boundary row it was computed from, and an uncached page reads that boundary in the same call. A locked read is never cached.
        val read = {
            val rows = prepared(pageQuery, args).let { (q, pa) -> store.find(meta, q, pa) }
            val items = rows.take(size)
            // The next cursor keys on the row's stored sort value and id, read as the database holds them. The entity above was read through the
            // column's read converter, which need not invert its write converter (a pass-through reader with a prefixing writer does not), so the
            // value is read again here rather than converted back.
            val next = if (rows.size > size) items.last().let { last ->
                val stored = projectedRows(Query(byId.where, limit = 1, select = listOf(STORED_PREFIX + sort, STORED_PREFIX + idCol.property)), arrayOf(meta.idOf(last)))
                    .firstOrNull() ?: throw io.kest.core.InvalidPagingException("the last row of the page was deleted before its cursor was read: read the page again")
                val sortValue = stored[STORED_PREFIX + sort] ?: throw io.kest.core.InvalidPagingException("'$sort' is null on a row: cursor paging needs a column that is never null")
                Cursors.encode(sortValue, stored[STORED_PREFIX + idCol.property]!!)
            } else null
            io.kest.core.CursorPage(items, size, next)
        }
        // attached after the cache, as every other read is: a cached page holds the rows as the database returned them
        val page = if (query.lock != null) read() else cachedRead<io.kest.core.CursorPage<T>>(query.cache, { shapeOf(meta, pageQuery) + "|cursor" }, args,
            { encodeCursorPage(meta, it) }, { decodeCursorPage(meta, it, size) }, read)
        return io.kest.core.CursorPage(attach(page.items), size, page.nextCursor)
    }

    protected fun pageOf(q: Query, args: Array<Any?>, p: io.kest.core.Pageable): io.kest.core.Page<T> {
        val items = queryList(windowed(q, p), args)
        // a short, non-empty page is the last one, so the total is known without counting
        val total = if (items.isNotEmpty() && items.size < p.size) p.offset + items.size else if (items.isEmpty() && p.page == 1) 0L else queryCount(Query(q.where, cache = q.cache), args)
        return io.kest.core.Page(items, p.page, p.size, total, p.sort)
    }
    protected fun sliceOf(q: Query, args: Array<Any?>, p: io.kest.core.Pageable): io.kest.core.Slice<T> {
        val rows = queryList(windowed(q, p, extra = 1), args)
        return io.kest.core.Slice(rows.take(p.size), p.page, p.size, rows.size > p.size, p.sort)
    }
    protected fun pagedList(q: Query, args: Array<Any?>, p: io.kest.core.Pageable): List<T> = queryList(windowed(q, p), args)
    protected fun sortedList(q: Query, args: Array<Any?>, sort: io.kest.core.Sort): List<T> = queryList(Query(q.where, orderFor(q.order, sort), q.limit, q.offset, lock = q.lock), args)
    override fun findByIdIncludingDeleted(id: ID): T? = loadById(id, live = false)?.let { attach(it) }
    override fun findAllIncludingDeleted(): List<T> = attach(Soft.scoped(meta, Query.ALL, NO_ARGS, live = false).let { (q, a) -> store.find(meta, q, a) })
    override fun restore(id: ID): Boolean { val e = loadById(id, live = false) ?: return false; store.update(meta, Soft.stamp(meta, Soft.deleted(meta, e, restore = true), false)); return true }
    override fun hardDelete(id: ID): Boolean =
        if (removes) store.transaction { Cascades.delete(store, meta, id, ::storeFor) } else deleteRow(id, live = false) > 0
    @Suppress("UNCHECKED_CAST")
    override fun deleteById(id: ID): Boolean =
        if (soft) { val e = findById(id); if (e == null) false else { store.update(meta, Soft.stamp(meta, Soft.deleted(meta, e, restore = false), false)); true } }
        else if (removes) store.transaction { Cascades.delete(store, meta, id, ::storeFor) } else deleteRow(id, live = true) > 0
    @Suppress("UNCHECKED_CAST")
    override fun delete(entity: T): Boolean = deleteById(meta.idOf(entity) as ID)
    override fun deleteAll(): Long =
        if (soft) findAll().onEach { store.update(meta, Soft.stamp(meta, Soft.deleted(meta, it, restore = false), false)) }.size.toLong()
        else Soft.scoped(meta, Query.ALL, NO_ARGS).let { (q, a) -> store.delete(meta, q, a) }
    /** Resolves conditions on related entities the datastore cannot join itself, see [RelationFilters]. */
    protected fun prepared(q: Query, args: Array<Any?>): Pair<Query, Array<Any?>> =
        Soft.scoped(meta, q, args).let { (sq, sa) -> RelationFilters.resolve(meta, store, sq, sa, ::storeFor) }
    private fun scopedFind(q: Query, args: Array<Any?>): List<T> = Soft.scoped(meta, q, args).let { (sq, sa) -> store.find(meta, sq, sa) }

    override fun findWhere(query: Query, vararg args: Any?): List<T> = attach(findRows(query, arrayOf(*args)))

    // ---- column selection: the rows as Projections of the columns the query names ----
    override fun findProjected(query: Query, vararg args: Any?): List<Projection<T>> = projectedList(query, arrayOf(*args))
    override fun findProjectedPage(query: Query, pageable: io.kest.core.Pageable, vararg args: Any?): io.kest.core.Page<Projection<T>> = projectedPage(query, arrayOf(*args), pageable)
    override fun findProjectedSlice(query: Query, pageable: io.kest.core.Pageable, vararg args: Any?): io.kest.core.Slice<Projection<T>> = projectedSlice(query, arrayOf(*args), pageable)
    override fun findProjectedCursor(query: Query, sort: String, descending: Boolean, after: String?, size: Int, vararg args: Any?): io.kest.core.CursorPage<Projection<T>> =
        projectedCursor(query, sort, descending, after, size, arrayOf(*args))
    override fun findProjectedById(id: ID, select: List<String>): Projection<T>? = projectedList(Query(byId.where, limit = 1, select = select), arrayOf(id)).firstOrNull()

    /** The rows of [q] as projections of its `select`, with the same soft-delete scope, discriminator and relation filters as entities. */
    protected fun projectedList(q: Query, args: Array<Any?>): List<Projection<T>> =
        projectedRows(q, args).map { row -> Projection(row.filterKeys { !it.startsWith(STORED_PREFIX) }) }

    /** The rows of [q] as raw maps: a name with [STORED_PREFIX] comes back as that column's stored value. */
    private fun projectedRows(q: Query, args: Array<Any?>): List<Map<String, Any?>> {
        val cols = q.select ?: throw OrmException("No columns are selected: use findSelected, or @Select on a derived method")
        if (q.cache != null) throw OrmException("@QueryCache does not apply to a column selection: it caches whole entities")
        val (pq, pa) = prepared(Query(q.where, q.order, q.limit, q.offset, lock = q.lock), args)
        return store.project(meta, Query(pq.where, pq.order, pq.limit, pq.offset, lock = pq.lock, select = cols), pa)
    }
    protected fun projectedPage(q: Query, args: Array<Any?>, p: io.kest.core.Pageable): io.kest.core.Page<Projection<T>> {
        val items = projectedList(windowed(q, p), args)
        // read fresh: a result cache would keep a total that a write on a related connection has made stale
        val total = if (items.isNotEmpty() && items.size < p.size) p.offset + items.size else if (items.isEmpty() && p.page == 1) 0L else prepared(Query(q.where), args).let { (pq, pa) -> store.count(meta, pq, pa) }
        return io.kest.core.Page(items, p.page, p.size, total, p.sort)
    }
    protected fun projectedSlice(q: Query, args: Array<Any?>, p: io.kest.core.Pageable): io.kest.core.Slice<Projection<T>> {
        val rows = projectedList(windowed(q, p, extra = 1), args)
        return io.kest.core.Slice(rows.take(p.size), p.page, p.size, rows.size > p.size, p.sort)
    }
    protected fun projectedPagedList(q: Query, args: Array<Any?>, p: io.kest.core.Pageable): List<Projection<T>> = projectedList(windowed(q, p), args)
    protected fun projectedSortedList(q: Query, args: Array<Any?>, sort: io.kest.core.Sort): List<Projection<T>> =
        projectedList(Query(q.where, orderFor(q.order, sort), q.limit, q.offset, lock = q.lock, select = q.select), args)
    protected fun projectedOne(q: Query, args: Array<Any?>): Projection<T>? = projectedList(Query(q.where, q.order, 1, q.offset, lock = q.lock, select = q.select), args).firstOrNull()
    protected fun projectedCursor(q: Query, sort: String, descending: Boolean, after: String?, size: Int, args: Array<Any?>): io.kest.core.CursorPage<Projection<T>> {
        if (size < 1) throw io.kest.core.InvalidPagingException("size must be 1 or more, was $size")
        val col = meta.columns.firstOrNull { it.property == sort } ?: throw io.kest.core.InvalidPagingException("Cannot page by '$sort'. Sortable: ${meta.columns.joinToString { it.property }}")
        val idCol = meta.idColumn
        val a = ArrayList<Any?>(args.toList()); var where = q.where
        if (after != null) {
            val (v, id) = Cursors.decode(after, col.type, idCol.type)
            val cmp = if (descending) Op.LT else Op.GT
            a += v; a += id
            val keyset = Or(listOf(Cmp(sort, cmp, a.size - 2), And(listOf(Cmp(sort, Op.EQ, a.size - 2), Cmp(idCol.property, cmp, a.size - 1)))))
            where = if (where == null) keyset else And(listOf(where, keyset))
        }
        val order = listOf(Order(sort, descending)) + if (sort == idCol.property) emptyList() else listOf(Order(idCol.property, descending))
        // the sort and id columns are read too, whatever was selected, and as stored: the next cursor keeps the value the database compares
        val cols = (q.select ?: throw OrmException("No columns are selected: use findSelected, or @Select on a derived method")) + listOfNotNull(sort, idCol.property)
        val stored = listOf(STORED_PREFIX + sort, STORED_PREFIX + idCol.property)
        val rows = projectedRows(Query(where, order, size + 1, lock = q.lock, select = (cols.distinct() + stored).distinct()), a.toTypedArray())
        val items = rows.take(size).map { row -> Projection<T>(row.filterKeys { !it.startsWith(STORED_PREFIX) }) }
        val next = if (rows.size > size) rows[size - 1].let { last ->
            val sortValue = last[STORED_PREFIX + sort] ?: throw io.kest.core.InvalidPagingException("'$sort' is null on a row: cursor paging needs a column that is never null")
            Cursors.encode(sortValue, last[STORED_PREFIX + idCol.property]!!)
        } else null
        return io.kest.core.CursorPage(items, size, next)
    }

    override fun aggregateRows(spec: AggregateSpec, vararg args: Any?): List<Map<String, Any?>> {
        val (q, a) = prepared(Query(spec.where), arrayOf(*args))
        return store.aggregate(meta, AggregateSpec(q.where, spec.groupBy, spec.select, spec.having, spec.order, spec.limit, spec.offset), a)
    }

    /** The rows of [query]: from the query cache when the query is marked for it, otherwise from the store. */
    // A locked read is never served from the result cache: the lock is the point of reading it.
    private fun findRows(query: Query, args: Array<Any?>): List<T> =
        if (query.select != null) throw OrmException("A column selection returns Projection rows: use findProjected, findSelected or @Select")
        else if (query.lock != null) prepared(query, args).let { (q, a) -> store.find(meta, q, a) }
        else cachedRows(query.cache, { shapeOf(meta, query) }, args) { prepared(query, args).let { (q, a) -> store.find(meta, q, a) } }

    // The shape is built only when a cache takes part (the lambda): an uncached query pays nothing for it.
    private fun <R : Any> cachedRead(spec: QueryCacheSpec?, shape: () -> String, args: Array<Any?>, encode: (R) -> ByteArray, decode: (ByteArray) -> R, load: () -> R): R =
        resultCache?.read(spec, shape, args, store.inTransaction(), encode, decode, load) ?: load()
    private fun cachedRows(spec: QueryCacheSpec?, shape: () -> String, args: Array<Any?>, load: () -> List<T>): List<T> =
        cachedRead(spec, shape, args, { encodeRows(meta, it) }, { decodeRows(meta, it) }, load)
    private fun cachedCount(spec: QueryCacheSpec?, shape: () -> String, args: Array<Any?>, load: () -> Long): Long =
        cachedRead(spec, shape, args, ::encodeLong, ::decodeLong, load)

    override fun findAllJoined(relation: String): List<T> = findWhereJoined(relation, Query.ALL)
    override fun findJoined(id: ID, relation: String): T? = findWhereJoined(relation, byId, id).firstOrNull()
    override fun findWhereJoined(relation: String, query: Query, vararg args: Any?): List<T> {
        val rel = meta.relations[relation] ?: throw OrmException("${meta.type.simpleName} has no relation '$relation'. Declared: ${meta.relations.keys.ifEmpty { setOf("none") }.joinToString()}")
        val (q, a) = prepared(query, arrayOf(*args))
        val joined = store.findJoined(meta, q, a, rel)
        return if (joined != null) attach(joined, skip = relation) else fetch(attach(store.find(meta, q, a)), relation)
    }

    private val byId = Query(Cmp(meta.idColumn.property, Op.EQ, 0))

    // ---- helpers called by generated derived-query methods ----
    protected fun queryList(q: Query, args: Array<Any?>): List<T> = attach(findRows(q, args))
    protected fun queryOne(q: Query, args: Array<Any?>): T? {
        if (q.select != null) throw OrmException("A column selection returns Projection rows: use findProjected, findSelected or @Select")
        val load = { prepared(q, args).let { (pq, pa) -> listOfNotNull(store.find(meta, if (pq.limit == null) Query(pq.where, pq.order, 1, pq.offset, lock = pq.lock) else pq, pa).firstOrNull()) } }
        val rows = if (q.lock != null) load() else cachedRows(q.cache, { shapeOf(meta, q) + "|one" }, args, load)
        return rows.firstOrNull()?.let { attach(it) }
    }
    protected fun queryCount(q: Query, args: Array<Any?>): Long = cachedCount(q.cache, { shapeOf(meta, q) + "|count" }, args) { prepared(q, args).let { (pq, pa) -> store.count(meta, pq, pa) } }
    protected fun queryExists(q: Query, args: Array<Any?>): Boolean =
        cachedCount(q.cache, { shapeOf(meta, q) + "|exists" }, args) { prepared(q, args).let { (pq, pa) -> store.count(meta, Query(pq.where, emptyList(), 1), pa) } } > 0
    override fun updateRows(query: Query, set: List<Assignment>, vararg args: Any?): Long =
        prepared(query, arrayOf(*args)).let { (q, a) -> store.updateWhere(meta, q, a, set) }
    override fun deleteRows(query: Query, vararg args: Any?): Long = queryDelete(query, arrayOf(*args))

    protected fun queryDelete(q: Query, args: Array<Any?>): Long = prepared(q, args).let { (pq, pa) ->
        if (soft) store.find(meta, pq, pa).onEach { store.update(meta, Soft.stamp(meta, Soft.deleted(meta, it, restore = false), false)) }.size.toLong() else store.delete(meta, pq, pa) }
    protected fun nativeList(sql: String, args: Array<Any?>): List<T> = attach(store.nativeQuery(meta, sql, args))
    protected fun nativeOne(sql: String, args: Array<Any?>): T? = store.nativeQuery(meta, sql, args).firstOrNull()?.let { attach(it) }
    protected fun nativeUpdate(sql: String, args: Array<Any?>): Long = store.nativeUpdate(sql, args)

    // ---- @SqlQuery methods (io.kest.orm.jdbc.SqlQuery): the generated code calls these ----

    /** The window of a request: a [io.kest.core.Pageable]'s sort and page, or else a [io.kest.core.Sort]; [extra] rows past the page (for a slice). */
    private fun windowOf(paging: io.kest.core.Pageable?, sort: io.kest.core.Sort?, entity: Boolean, extra: Int = 0): NativeWindow {
        val s = sort ?: paging?.sort
        val order = s?.orders.orEmpty().map { o ->
            if (entity && meta.columns.none { it.property == o.property }) throw io.kest.core.InvalidPagingException("Cannot sort by '${o.property}'. Sortable: ${meta.columns.joinToString { it.property }}")
            Order(o.property, o.descending)
        }
        return NativeWindow(order, paging?.let { it.size + extra }, paging?.offset)
    }
    protected fun rawList(sql: String, args: Array<Any?>, paging: io.kest.core.Pageable?, sort: io.kest.core.Sort?): List<T> =
        attach(store.nativeQuery(meta, sql, args, windowOf(paging, sort, entity = true)))
    protected fun rawOne(sql: String, args: Array<Any?>): T? = store.nativeQuery(meta, sql, args, NativeWindow(limit = 1)).firstOrNull()?.let { attach(it) }
    protected fun rawRows(sql: String, args: Array<Any?>, paging: io.kest.core.Pageable?, sort: io.kest.core.Sort?): List<Map<String, Any?>> =
        store.nativeRows(sql, args, windowOf(paging, sort, entity = false))
    protected fun rawPage(sql: String, args: Array<Any?>, countSql: String, countArgs: Array<Any?>, p: io.kest.core.Pageable): io.kest.core.Page<T> {
        val total = (store.nativeValue(countSql, countArgs) as? Number)?.toLong() ?: 0L
        return io.kest.core.Page(rawList(sql, args, p, null), p.page, p.size, total, p.sort)
    }
    protected fun rawSlice(sql: String, args: Array<Any?>, p: io.kest.core.Pageable): io.kest.core.Slice<T> {
        val found = attach(store.nativeQuery(meta, sql, args, windowOf(p, null, entity = true, extra = 1)))
        return io.kest.core.Slice(found.take(p.size), p.page, p.size, found.size > p.size, p.sort)
    }
    protected fun rawScalar(sql: String, args: Array<Any?>): Any? = store.nativeValue(sql, args)
    protected fun rawNull(): Nothing = throw OrmException("the query returned no value, but the method's result is not nullable")
    protected fun rawUpdate(sql: String, args: Array<Any?>): Long = store.nativeUpdate(sql, args)

    private companion object { val NO_ARGS = emptyArray<Any?>() }
}
