package io.kest.orm.sql

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import io.kest.orm.*
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.SQLException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.sql.DataSource

/**
 * A pooled JDBC datastore. Every write is one statement (autocommit) or runs inside [transaction]; batches and
 * `saveAll` use their own transaction. The current transaction is bound to the calling thread, so it works the same
 * on platform and virtual threads.
 */
class SqlDatastore(
    override val name: String,
    private val dataSource: DataSource,
    private val dialect: SqlDialect,
) : Datastore {
    override fun <T : Any> repositoryFor(orm: io.kest.orm.Orm, meta: io.kest.orm.EntityMeta<T>): Any = SqlRepositories.of(orm, meta, name)

    /** "postgresql", "mysql"... */
    val dialectName: String get() = dialect.name

    /** The transaction open on the calling thread. */
    /**
     * The state bound to the calling thread. A transaction sets it with [inTx] true. A [QueryRunner] binds its own connection here
     * while it is in use, with [inTx] false until it starts a transaction, so repositories inside it run on that connection.
     */
    private class TxState(val conn: Connection, val deadlineNanos: Long, var inTx: Boolean = true) { var rollbackOnly = false }
    private val current = ThreadLocal<TxState?>()
    private val metas = LinkedHashMap<String, EntityMeta<*>>()
    private val statements = ConcurrentHashMap<EntityMeta<*>, Statements>()

    // ---- transactions ----

    override fun <R> transaction(block: () -> R): R = transaction(TransactionOptions.DEFAULT, block)

    override fun inTransaction(): Boolean = current.get()?.inTx == true
    override fun setRollbackOnly() { (current.get()?.takeIf { it.inTx } ?: throw IllegalTransactionStateException("[$name] there is no open transaction")).rollbackOnly = true }

    override fun <R> transaction(options: TransactionOptions, block: () -> R): R {
        val outer = current.get()
        val open = outer?.takeIf { it.inTx }                  // a QueryRunner's idle connection is not a transaction yet
        return when (options.propagation) {
            Propagation.REQUIRED -> if (open != null) joined(open, options, block) else begin(options, block, outer)
            Propagation.REQUIRES_NEW -> suspended { begin(options, block, null) }
            Propagation.SUPPORTS -> block()
            Propagation.MANDATORY -> if (open == null) throw TransactionRequiredException("[$name] this call needs a transaction and none is open") else joined(open, options, block)
            Propagation.NEVER -> if (open != null) throw IllegalTransactionStateException("[$name] this call must not run inside a transaction") else block()
            Propagation.NOT_SUPPORTED -> suspended(block)
            Propagation.NESTED -> if (open == null) begin(options, block, outer) else savepointed(open, options, block)
        }
    }

    /** Runs [block] with the open transaction set aside, then puts it back. */
    private fun <R> suspended(block: () -> R): R {
        val outer = current.get()
        current.set(null)
        try { return block() } finally { current.set(outer) }
    }

    /** Inside someone else's transaction: a failure that should roll back marks the whole thing, so the outer cannot commit it by mistake. */
    private fun <R> joined(outer: TxState, options: TransactionOptions, block: () -> R): R =
        try { block() } catch (e: Throwable) { if (options.rollsBackOn(e)) outer.rollbackOnly = true; throw e }

    private fun <R> savepointed(outer: TxState, options: TransactionOptions, block: () -> R): R {
        val sp = guard { outer.conn.setSavepoint() }
        try { return block() }
        catch (e: Throwable) {
            if (options.rollsBackOn(e)) runCatching { outer.conn.rollback(sp) }
            throw e
        } finally { runCatching { outer.conn.releaseSavepoint(sp) } }
    }

    /** [pinned] is a QueryRunner's idle state: the transaction runs on its connection, which stays open afterwards. */
    private fun <R> begin(options: TransactionOptions, block: () -> R, pinned: TxState?): R {
        val conn = pinned?.conn ?: dataSource.connection
        val previousIsolation = runCatching { conn.transactionIsolation }.getOrDefault(Connection.TRANSACTION_NONE)
        try {
            conn.autoCommit = false
            if (options.isolation != Isolation.DEFAULT) conn.transactionIsolation = levelOf(options.isolation)
            if (options.readOnly) conn.isReadOnly = true
            val state = TxState(conn, if (options.timeoutSeconds > 0) System.nanoTime() + options.timeoutSeconds * 1_000_000_000L else 0L)
            current.set(state)
            val result: R
            try { result = block() } catch (e: Throwable) {
                // an exception that is not a rollback rule commits what was done, and still reaches the caller
                if (options.rollsBackOn(e) || state.rollbackOnly) runCatching { conn.rollback() } else runCatching { conn.commit() }
                throw e
            }
            if (state.rollbackOnly) { conn.rollback(); throw UnexpectedRollbackException("[$name] the transaction was marked rollback-only, so it was rolled back instead of committed") }
            conn.commit()
            return result
        } catch (e: SQLException) {
            throw translate(e)
        } finally {
            current.set(pinned)
            runCatching { conn.autoCommit = true }
            if (options.readOnly) runCatching { conn.isReadOnly = false }
            if (options.isolation != Isolation.DEFAULT && previousIsolation != Connection.TRANSACTION_NONE) runCatching { conn.transactionIsolation = previousIsolation }
            if (pinned == null) runCatching { conn.close() }
        }
    }

    private fun levelOf(isolation: Isolation): Int = when (isolation) {
        Isolation.READ_UNCOMMITTED -> Connection.TRANSACTION_READ_UNCOMMITTED
        Isolation.READ_COMMITTED -> Connection.TRANSACTION_READ_COMMITTED
        Isolation.REPEATABLE_READ -> Connection.TRANSACTION_REPEATABLE_READ
        else -> Connection.TRANSACTION_SERIALIZABLE
    }

    private inline fun <R> withConnection(block: (Connection) -> R): R {
        val joined = current.get()
        if (joined != null) {
            if (joined.deadlineNanos != 0L && System.nanoTime() > joined.deadlineNanos) { joined.rollbackOnly = true; throw TransactionTimedOutException("[$name] the transaction ran past its timeout") }
            return guard { block(joined.conn) }
        }
        return guard { dataSource.connection.use { block(it) } }
    }

    private inline fun <R> guard(block: () -> R): R = try { block() } catch (e: SQLException) { throw translate(e) }

    override fun createQueryRunner(): QueryRunner = Runner()

    /** A connection held across calls: raw SQL, explicit transactions, and repositories on the same connection inside [onConnection]. */
    private inner class Runner : QueryRunner {
        private var state: TxState? = null
        private var released = false
        private var previousIsolation = Connection.TRANSACTION_NONE

        override val connection: String get() = name
        override val isConnected: Boolean get() = state != null
        override val isTransactionActive: Boolean get() = state?.inTx == true

        override fun connect() {
            check(!released) { "[$name] this QueryRunner was released; take a new one from Orm.queryRunner()" }
            if (state == null) state = TxState(guard { dataSource.connection }, 0L, inTx = false)
        }

        private fun ensure(): TxState { connect(); return state!! }

        private fun requireTx(): TxState {
            val s = state
            if (s == null || !s.inTx) throw IllegalTransactionStateException("[$name] no transaction is open on this QueryRunner")
            return s
        }

        override fun query(sql: String, params: List<Any?>): List<Map<String, Any?>> {
            val s = ensure()
            return guard { s.conn.prepareStatement(sql).use { ps -> bind(ps, params); ps.executeQuery().use { rows(it) } } }
        }

        override fun execute(sql: String, params: List<Any?>): Long {
            val s = ensure()
            return guard { s.conn.prepareStatement(sql).use { ps -> bind(ps, params); ps.executeUpdate().toLong() } }
        }

        private fun bind(ps: PreparedStatement, params: List<Any?>) {
            params.forEachIndexed { i, v -> if (v == null) ps.setNull(i + 1, java.sql.Types.NULL) else ps.setObject(i + 1, v) }
        }

        private fun rows(rs: java.sql.ResultSet): List<Map<String, Any?>> {
            val md = rs.metaData
            val labels = (1..md.columnCount).map { md.getColumnLabel(it) }
            val out = ArrayList<Map<String, Any?>>()
            while (rs.next()) {
                val row = LinkedHashMap<String, Any?>()
                labels.forEachIndexed { i, label -> row[label] = rs.getObject(i + 1) }
                out += row
            }
            return out
        }

        override fun startTransaction(isolation: Isolation) {
            val s = ensure()
            if (s.inTx) throw IllegalTransactionStateException("[$name] a transaction is already open on this QueryRunner")
            guard {
                previousIsolation = runCatching { s.conn.transactionIsolation }.getOrDefault(Connection.TRANSACTION_NONE)
                s.conn.autoCommit = false
                if (isolation != Isolation.DEFAULT) s.conn.transactionIsolation = levelOf(isolation)
            }
            s.rollbackOnly = false
            s.inTx = true
        }

        override fun commitTransaction() {
            val s = requireTx()
            try {
                if (s.rollbackOnly) {
                    guard { s.conn.rollback() }
                    throw UnexpectedRollbackException("[$name] the transaction was marked rollback-only, so it was rolled back instead of committed")
                }
                guard { s.conn.commit() }
            } finally { endTransaction(s) }
        }

        override fun rollbackTransaction() {
            val s = requireTx()
            try { guard { s.conn.rollback() } } finally { endTransaction(s) }
        }

        private fun endTransaction(s: TxState) {
            s.inTx = false
            s.rollbackOnly = false
            runCatching { s.conn.autoCommit = true }
            if (previousIsolation != Connection.TRANSACTION_NONE) runCatching { s.conn.transactionIsolation = previousIsolation }
        }

        override fun <R> onConnection(block: () -> R): R {
            val s = ensure()
            val outer = current.get()
            current.set(s)
            try { return block() } finally { current.set(outer) }
        }

        override fun release() {
            released = true
            val s = state ?: return
            state = null
            if (s.inTx) runCatching { s.conn.rollback() }
            s.inTx = false
            runCatching { s.conn.autoCommit = true }
            if (previousIsolation != Connection.TRANSACTION_NONE) runCatching { s.conn.transactionIsolation = previousIsolation }
            runCatching { s.conn.close() }
        }
    }

    private fun translate(e: SQLException): OrmException =
        if (dialect.isDuplicateKey(e)) DuplicateKeyException("[$name] ${e.message}", e) else OrmException("[$name] ${e.message}", e)

    // ---- schema ----

    override var synchronize = false

    /** Idempotent: the table is created the first time only. (On MySQL, DDL commits the open transaction, so it must never run again mid-transaction.) */
    override fun register(meta: EntityMeta<*>) {
        // The children of a table inheritance share the base's table: the first meta registered for a table makes it (all share its columns).
        val first = synchronized(metas) { metas.putIfAbsent(meta.name, meta) == null }
        if (first && synchronize) withConnection { createTable(it, meta) }
    }

    override fun createSchema() {
        val all = synchronized(metas) { metas.values.toList() }
        withConnection { c -> for (m in all) createTable(c, m) }
    }

    /** Creates the table when it is missing, and any index it lacks. Never alters an existing table: that is what migrations are for. */
    private fun createTable(c: Connection, m: EntityMeta<*>) {
        val existing = Introspector.table(c, m.name)
        if (existing == null) { c.createStatement().use { st -> SchemaDdl.createTable(dialect, m).forEach { st.execute(it) } }; return }
        val have = existing.indexes.map { it.name.lowercase() }.toSet()
        c.createStatement().use { st ->
            for (i in m.indexes) if (i.name.lowercase() !in have)
                st.execute("CREATE ${if (i.unique) "UNIQUE " else ""}INDEX ${dialect.quote(i.name)} ON ${dialect.quote(m.name)} (${i.properties.joinToString { p -> dialect.quote(m.column(p).name) }})")
        }
    }

    /** Every entity this datastore has been told about (repositories register theirs when they start). */
    fun registeredEntities(): List<EntityMeta<*>> = synchronized(metas) { metas.values.toList() }

    /** What would have to change in the database for it to match the registered entities. Reads only. */
    fun schemaChanges(entities: List<EntityMeta<*>> = registeredEntities()): List<SchemaChange> = withConnection { c -> SchemaDiff.diff(c, dialect, entities) }

    /** Runs DDL statements one by one. */
    fun executeDdl(statements: List<String>) { withConnection { c -> c.createStatement().use { st -> statements.forEach { st.execute(it) } } } }

    val sqlDialect: SqlDialect get() = dialect

    // ---- statement text, built once per entity ----

    private class Statements(
        val select: String,
        val insert: String,                 // all columns
        val insertGenerated: String,        // without the id column (database-assigned key)
        val upsert: String,
        val update: String,
        val byId: String,
        val deleteAll: String,
        val insertPos: IntArray,
        val generatedPos: IntArray,
        val updatePos: IntArray,
    )

    private fun statements(m: EntityMeta<*>): Statements = statements.getOrPut(m) {
        val q = dialect::quote
        val t = q(m.name)
        val cols = m.columns
        val names = cols.map { q(it.name) }
        val idIdx = cols.indexOf(m.idColumn)
        // what a SELECT reads: a column with select = false comes back as NULL; spatial columns come back as WKT text
        fun selExpr(c: ColumnMeta) = when { !c.select -> "NULL AS ${q(c.name)}"; c.sqlKind == "wkt" -> "ST_AsText(${q(c.name)}) AS ${q(c.name)}"; else -> q(c.name) }
        // what a write binds: JSON text needs a cast on PostgreSQL, WKT text is turned into a geometry
        fun ph(c: ColumnMeta) = placeholder(c)
        val sel = cols.joinToString(", ") { selExpr(it) }
        fun pos(skip: (Int) -> Boolean): IntArray { var n = 0; return IntArray(cols.size) { if (skip(it)) 0 else ++n } }
        val insertPos = pos { !cols[it].insert }
        val generatedPos = pos { it == idIdx || !cols[it].insert }
        val updatePos = pos { it == idIdx || !cols[it].update }
        val idCol = q(m.idColumn.name)
        val versionSql = m.versionColumn?.let { " AND ${q(it.name)} = ?" } ?: ""
        // a child of a table inheritance updates only rows of its own kind (an update of another kind's row finds nothing)
        val kindSql = m.discriminator?.let { " AND ${q(it.column.name)} = ?" } ?: ""
        val ins = cols.indices.filter { cols[it].insert }
        val insG = ins.filter { it != idIdx }
        val upd = cols.indices.filter { it != idIdx && cols[it].update }
        Statements(
            select = "SELECT $sel FROM $t",
            insert = "INSERT INTO $t (${ins.joinToString(", ") { names[it] }}) VALUES (${ins.joinToString(", ") { ph(cols[it]) }})",
            insertGenerated = "INSERT INTO $t (${insG.joinToString(", ") { names[it] }}) VALUES (${insG.joinToString(", ") { ph(cols[it]) }})",
            upsert = dialect.upsert(t, ins.map { names[it] }, idCol, ins.map { ph(cols[it]) }, ins.filter { !cols[it].update }.map { names[it] }.toSet(), ins.filter { !cols[it].select }.map { names[it] }.toSet()),
            // a column with select = false is never loaded, so a null value means "not set": keep what is stored
            update = "UPDATE $t SET ${upd.joinToString(", ") { i -> if (cols[i].select) "${names[i]} = ${ph(cols[i])}" else "${names[i]} = COALESCE(${ph(cols[i])}, ${names[i]})" }} WHERE $idCol = ?$versionSql$kindSql",
            byId = " WHERE $idCol = ?",
            deleteAll = "DELETE FROM $t",
            insertPos = insertPos, generatedPos = generatedPos, updatePos = updatePos,
        )
    }

    /** What a write binds for [c]: JSON text needs a cast on PostgreSQL, WKT text is turned into a geometry. */
    private fun placeholder(c: ColumnMeta): String = when {
        c.sqlKind == "json" && dialect.name == "postgresql" -> "?::" + c.sqlType.ifBlank { "jsonb" }
        c.sqlKind == "wkt" -> "ST_GeomFromText(?)"
        else -> "?"
    }

    private fun <T : Any> writer(ps: PreparedStatement, m: EntityMeta<T>, pos: IntArray) =
        JdbcWriter(ps, dialect, pos).withTypes(m.columns.map { it.type })

    // ---- writes ----

    /** Gives a new entity its key: client-side for UUID / ObjectId-style keys; IDENTITY keys come back from the insert. */
    private fun <T : Any> withClientKey(m: EntityMeta<T>, e: T): T = when {
        !m.isNew(e) -> e
        m.idStrategy == IdStrategy.UUID -> m.withId(e, if (m.idColumn.type == ColumnType.UUID) UUID.randomUUID() else UUID.randomUUID().toString())
        m.idStrategy == IdStrategy.OBJECT_ID -> m.withId(e, UUID.randomUUID().toString())
        else -> e
    }

    override fun <T : Any> insert(meta: EntityMeta<T>, entity: T): T = withConnection { c ->
        val s = statements(meta)
        val e = withClientKey(meta, entity)
        val identity = meta.idStrategy == IdStrategy.IDENTITY && meta.isNew(e)
        if (!identity) {
            c.prepareStatement(s.insert).use { ps -> meta.write(e, writer(ps, meta, s.insertPos)); ps.executeUpdate() }
            e
        } else {
            c.prepareStatement(s.insertGenerated, arrayOf(meta.idColumn.name)).use { ps ->
                meta.write(e, writer(ps, meta, s.generatedPos)); ps.executeUpdate()
                ps.generatedKeys.use { k -> k.next(); meta.withId(e, readKey(meta, k)) }
            }
        }
    }

    private fun readKey(m: EntityMeta<*>, k: java.sql.ResultSet): Any = if (m.idColumn.type == ColumnType.INT) k.getInt(1) else k.getLong(1)

    override fun <T : Any> insertAll(meta: EntityMeta<T>, entities: List<T>): List<T> = transaction {
        withConnection { c ->
            val s = statements(meta)
            val items = entities.map { withClientKey(meta, it) }
            val identity = meta.idStrategy == IdStrategy.IDENTITY && items.all { meta.isNew(it) }
            if (!identity) {
                c.prepareStatement(s.insert).use { ps ->
                    for (e in items) { meta.write(e, writer(ps, meta, s.insertPos)); ps.addBatch() }
                    ps.executeBatch()
                }
                items
            } else {
                c.prepareStatement(s.insertGenerated, arrayOf(meta.idColumn.name)).use { ps ->
                    for (e in items) { meta.write(e, writer(ps, meta, s.generatedPos)); ps.addBatch() }
                    ps.executeBatch()
                    ps.generatedKeys.use { k -> items.map { e -> k.next(); meta.withId(e, readKey(meta, k)) } }
                }
            }
        }
    }

    override fun <T : Any> upsert(meta: EntityMeta<T>, entity: T): T = withConnection { c ->
        val s = statements(meta)
        c.prepareStatement(s.upsert).use { ps -> meta.write(entity, writer(ps, meta, s.insertPos)); ps.executeUpdate() }
        entity
    }

    override fun <T : Any> update(meta: EntityMeta<T>, entity: T): T = withConnection { c ->
        val s = statements(meta)
        val v = meta.versionColumn
        val next = if (v != null) meta.withVersion(entity, meta.versionOf(entity) + 1) else entity
        val n = c.prepareStatement(s.update).use { ps ->
            meta.write(next, writer(ps, meta, s.updatePos))
            var p = s.updatePos.max() + 1
            bindValue(ps, p++, meta.idColumn.type, meta.idOf(entity), dialect)
            if (v != null) ps.setLong(p++, meta.versionOf(entity))
            meta.discriminator?.let { ps.setString(p, it.value) }
            ps.executeUpdate()
        }
        if (n == 0) {
            if (v != null) throw OptimisticLockException("${meta.type.simpleName} ${meta.idOf(entity)} was changed or deleted by someone else (version ${meta.versionOf(entity)})")
            throw EntityNotFoundException("${meta.type.simpleName} ${meta.idOf(entity)} does not exist")
        }
        next
    }

    // ---- reads ----

    override fun <T : Any> findById(meta: EntityMeta<T>, id: Any): T? = withConnection { c ->
        val s = statements(meta)
        c.prepareStatement(s.select + s.byId).use { ps ->
            bindValue(ps, 1, meta.idColumn.type, id, dialect)
            ps.executeQuery().use { rs -> if (rs.next()) meta.read(JdbcReader(rs, dialect)) else null }
        }
    }

    override fun <T : Any> find(meta: EntityMeta<T>, query: Query, args: Array<Any?>): List<T> = withConnection { c ->
        if (query.lock != null && !inTransaction()) throw OrmException("A row lock needs a transaction: run the read inside transaction { }")
        val built = build(meta, query, args, selectFrom = statements(meta).select)
        c.prepareStatement(built.sql).use { ps ->
            bindAll(ps, meta, built, args)
            ps.executeQuery().use { rs ->
                val out = ArrayList<T>()
                val reader = JdbcReader(rs, dialect)
                while (rs.next()) out += meta.read(reader)
                out
            }
        }
    }

    /** Only the selected columns: a column named here is read even when it is `select = false`; spatial columns come back as WKT text. A name with [STORED_PREFIX] is that column's stored value, unconverted. */
    override fun <T : Any> project(meta: EntityMeta<T>, query: Query, args: Array<Any?>): List<Map<String, Any?>> = withConnection { c ->
        val q = dialect::quote
        if (query.lock != null && !inTransaction()) throw OrmException("A row lock needs a transaction: run the read inside transaction { }")
        val picks = query.select.orEmpty().map { SelectPick.of(meta, it) }
        if (picks.isEmpty()) throw OrmException("No column is selected for ${meta.type.simpleName}")
        // A @TableInheritance base: the kind of each row names the child whose metadata reads its properties, so the kind column is read too
        val kind = meta.kindColumn
        val cols = picks.map { it.column } + listOfNotNull(kind)
        val list = cols.joinToString(", ") { if (it.sqlKind == "wkt") "ST_AsText(${q(it.name)}) AS ${q(it.name)}" else q(it.name) }
        val built = build(meta, query, args, selectFrom = "SELECT $list FROM ${q(meta.name)}")
        c.prepareStatement(built.sql).use { ps ->
            bindAll(ps, meta, built, args)
            ps.executeQuery().use { rs ->
                val out = ArrayList<Map<String, Any?>>()
                val reader = JdbcReader(rs, dialect)
                while (rs.next()) {
                    val child = if (kind == null) null else {
                        val k = reader.string(picks.size)
                        meta.subtypeOf(k) ?: throw OrmException("${meta.type.simpleName} has no subtype for the kind '$k'")
                    }
                    val row = LinkedHashMap<String, Any?>()
                    picks.forEachIndexed { i, p ->
                        row[p.key] = when {
                            kind != null && p.column.name == kind.name -> reader.string(i)   // the kind of the row, selected by the base
                            child == null -> p.read(meta, reader, i)
                            child.storesOwn(p.column.property) -> p.read(child, reader, i)
                            else -> null                                   // a property that only another subtype stores
                        }
                    }
                    out += row
                }
                out
            }
        }
    }

    /** The joined rows, with the named columns of the entity and of its joined relations (see [ResolvedJoin]). Paging counts joined rows. */
    override fun projectJoined(meta: EntityMeta<*>, query: Query, args: Array<Any?>, joins: List<ResolvedJoin>): List<Map<String, Any?>> = withConnection { c ->
        checkJoins(meta, joins)
        if (query.lock != null) throw OrmException("A row lock cannot be taken on a joined read")
        val picks = joinedPicks(meta, joins, query.select.orEmpty())
        if (picks.isEmpty()) throw OrmException("No column is selected for ${meta.type.simpleName}")
        val q = dialect::quote
        val list = picks.joinToString(", ") { p ->
            val col = "${q(p.owner.name)}.${q(p.pick.column.name)}"
            if (p.pick.column.sqlKind == "wkt") "ST_AsText($col)" else col
        }
        val built = build(meta, query, args, selectFrom = "SELECT $list FROM ${q(meta.name)}", qualify = true, joins = joins)
        c.prepareStatement(built.sql).use { ps ->
            bindAll(ps, meta, built, args)
            ps.executeQuery().use { rs ->
                val reader = JdbcReader(rs, dialect)
                val out = ArrayList<Map<String, Any?>>()
                while (rs.next()) {
                    val row = LinkedHashMap<String, Any?>()
                    // an unmatched side of an outer join is NULL: that is null, not read through a non-null property
                    picks.forEachIndexed { i, p -> row[p.key] = if (reader.isNull(i)) null else p.pick.read(p.owner, reader, i) }
                    out += row
                }
                out
            }
        }
    }

    /** The number of joined rows the query matches, ignoring its paging. */
    override fun countJoined(meta: EntityMeta<*>, query: Query, args: Array<Any?>, joins: List<ResolvedJoin>): Long = withConnection { c ->
        checkJoins(meta, joins)
        val built = build(meta, Query(query.where), args, selectFrom = "SELECT COUNT(*) FROM ${dialect.quote(meta.name)}", qualify = true, joins = joins)
        c.prepareStatement(built.sql).use { ps ->
            bindAll(ps, meta, built, args)
            ps.executeQuery().use { rs -> rs.next(); rs.getLong(1) }
        }
    }

    override fun count(meta: EntityMeta<*>, query: Query, args: Array<Any?>): Long = withConnection { c ->
        val built = build(meta, Query(query.where, emptyList(), query.limit, query.offset), args, selectFrom = "SELECT COUNT(*) FROM ${dialect.quote(meta.name)}")
        c.prepareStatement(built.sql).use { ps ->
            bindAll(ps, meta, built, args)
            ps.executeQuery().use { rs -> rs.next(); rs.getLong(1) }
        }
    }

    override fun aggregate(meta: EntityMeta<*>, spec: AggregateSpec, args: Array<Any?>): List<Map<String, Any?>> = withConnection { c ->
        val q = dialect::quote
        val columns = spec.groupBy.map { "${q(meta.column(it).name)} AS ${q(it)}" } + spec.select.map { "${aggregateSql(it.expression, meta)} AS ${q(it.alias)}" }
        val slots = ArrayList<Slot>()
        val sb = StringBuilder("SELECT ${columns.joinToString(", ")} FROM ${q(meta.name)}")
        spec.where?.let { sb.append(" WHERE "); where(it, meta, args, sb, slots) }
        if (spec.groupBy.isNotEmpty()) sb.append(" GROUP BY ").append(spec.groupBy.joinToString(", ") { q(meta.column(it).name) })
        spec.having.forEachIndexed { i, h ->
            sb.append(if (i == 0) " HAVING " else " AND ").append(aggregateSql(h.expression, meta)).append(' ').append(comparisonSql(h.op)).append(" ?")
            slots += Slot(h.arg, ColumnType.DECIMAL, Mode.PLAIN)       // every HAVING value is a number: BigDecimal binds any of them
        }
        if (spec.order.isNotEmpty()) sb.append(" ORDER BY ").append(spec.order.joinToString(", ") { "${q(it.property)} ${if (it.desc) "DESC" else "ASC"}" })
        spec.limit?.let { sb.append(" LIMIT ").append(it) }
        spec.offset?.let { sb.append(" OFFSET ").append(it) }
        val built = Built(sb.toString(), slots)
        c.prepareStatement(built.sql).use { ps ->
            bindAll(ps, meta, built, args)
            ps.executeQuery().use { rs ->
                val labels = (1..rs.metaData.columnCount).map { rs.metaData.getColumnLabel(it) }
                val out = ArrayList<Map<String, Any?>>()
                while (rs.next()) out += labels.withIndex().associate { (i, label) -> label to rs.getObject(i + 1) }
                out
            }
        }
    }

    private fun aggregateSql(a: Aggregate, meta: EntityMeta<*>): String {
        val property = a.property ?: if (a.fn == AggregateFn.COUNT) return "COUNT(*)" else throw OrmException("${a.fn} needs a property to aggregate")
        return "${a.fn.name}(${dialect.quote(meta.column(property).name)})"
    }

    private fun comparisonSql(op: Op): String = when (op) {
        Op.GT -> ">"; Op.GE -> ">="; Op.LT -> "<"; Op.LE -> "<="; Op.EQ -> "="; Op.NE -> "<>"
        else -> throw OrmException("A HAVING condition compares a total with >, >=, <, <=, = or <>, not $op")
    }

    override fun delete(meta: EntityMeta<*>, query: Query, args: Array<Any?>): Long = withConnection { c ->
        val built = build(meta, Query(query.where), args, selectFrom = statements(meta).deleteAll)
        c.prepareStatement(built.sql).use { ps -> bindAll(ps, meta, built, args); ps.executeUpdate().toLong() }
    }

    override fun updateWhere(meta: EntityMeta<*>, query: Query, args: Array<Any?>, set: List<Assignment>): Long = withConnection { c ->
        if (set.isEmpty()) throw OrmException("A bulk update needs at least one set(...)")
        val cols = set.map { meta.column(it.property) }
        val assignments = cols.joinToString(", ") { "${dialect.quote(it.name)} = ${placeholder(it)}" }
        val built = build(meta, Query(query.where), args, selectFrom = "UPDATE ${dialect.quote(meta.name)} SET $assignments")
        c.prepareStatement(built.sql).use { ps ->
            set.forEachIndexed { i, a -> bindValue(ps, i + 1, cols[i].type, a.value, dialect) }
            bindAll(ps, meta, built, args, offset = set.size)     // the WHERE values follow the SET values
            ps.executeUpdate().toLong()
        }
    }

    override fun <T : Any> nativeQuery(meta: EntityMeta<T>, sql: String, args: Array<Any?>, window: NativeWindow): List<T> = withConnection { c ->
        val (text, bound) = expandCollections(sql, args)
        val windowed = windowed(text, window) { name -> dialect.quote(meta.column(name).name) }
        c.prepareStatement(windowed).use { ps ->
            bound.forEachIndexed { i, a -> bindAny(ps, i + 1, a, dialect) }
            ps.executeQuery().use { rs ->
                val map = IntArray(meta.columns.size) { i -> rs.findColumn(meta.columns[i].name) }
                val reader = JdbcReader(rs, dialect, map)
                val out = ArrayList<T>()
                while (rs.next()) out += meta.read(reader)
                out
            }
        }
    }

    override fun nativeRows(sql: String, args: Array<Any?>, window: NativeWindow): List<Map<String, Any?>> = withConnection { c ->
        val (text, bound) = expandCollections(sql, args)
        val windowed = windowed(text, window) { name ->
            if (!Regex("[A-Za-z_][A-Za-z0-9_]*").matches(name)) throw OrmException("Cannot sort by '$name': a column name is letters, digits and underscores")
            dialect.quote(name)
        }
        c.prepareStatement(windowed).use { ps ->
            bound.forEachIndexed { i, a -> bindAny(ps, i + 1, a, dialect) }
            ps.executeQuery().use { rs ->
                val labels = (1..rs.metaData.columnCount).map { rs.metaData.getColumnLabel(it) }
                val out = ArrayList<Map<String, Any?>>()
                while (rs.next()) out += labels.withIndex().associate { (i, label) -> label to rs.getObject(i + 1) }
                out
            }
        }
    }

    override fun nativeValue(sql: String, args: Array<Any?>): Any? = withConnection { c ->
        val (text, bound) = expandCollections(sql, args)
        c.prepareStatement(text).use { ps ->
            bound.forEachIndexed { i, a -> bindAny(ps, i + 1, a, dialect) }
            ps.executeQuery().use { rs -> if (rs.next()) rs.getObject(1) else null }
        }
    }

    override fun nativeUpdate(sql: String, args: Array<Any?>): Long = withConnection { c ->
        val (text, bound) = expandCollections(sql, args)
        c.prepareStatement(text).use { ps ->
            bound.forEachIndexed { i, a -> bindAny(ps, i + 1, a, dialect) }
            if (ps.execute()) 0L else ps.updateCount.toLong()      // a SELECT (e.g. an advisory lock call) has no update count
        }
    }

    /** The statement as a sub-select with the window's order, limit and offset outside it. [column] quotes an order name. */
    private fun windowed(sql: String, window: NativeWindow, column: (String) -> String): String {
        if (window == NativeWindow.NONE) return sql
        val sb = StringBuilder("SELECT * FROM (").append(sql).append(") kest_page")
        if (window.order.isNotEmpty()) sb.append(" ORDER BY ").append(window.order.joinToString(", ") { "${column(it.property)} ${if (it.desc) "DESC" else "ASC"}" })
        window.limit?.let { sb.append(" LIMIT ").append(it) }
        window.offset?.let { sb.append(" OFFSET ").append(it) }
        return sb.toString()
    }

    /**
     * Each `?` takes one argument; a collection argument takes one `?` per element, so `in (?)` with a list works. An empty collection
     * becomes `NULL`, which matches nothing. Quoted text is left alone.
     */
    private fun expandCollections(sql: String, args: Array<Any?>): Pair<String, Array<Any?>> {
        if (args.none { it is Collection<*> }) return sql to args
        val out = StringBuilder(); val values = ArrayList<Any?>()
        var next = 0; var quote: Char? = null
        for (ch in sql) {
            if (quote != null) { out.append(ch); if (ch == quote) quote = null; continue }
            when (ch) {
                '\'', '"' -> { quote = ch; out.append(ch) }
                '?' -> {
                    if (next >= args.size) throw OrmException("The statement has more ? placeholders than the ${args.size} argument(s) given")
                    val v = args[next++]
                    if (v is Collection<*>) {
                        if (v.isEmpty()) out.append("NULL") else { out.append(v.joinToString(", ") { "?" }); values.addAll(v) }
                    } else { out.append('?'); values.add(v) }
                }
                else -> out.append(ch)
            }
        }
        if (next != args.size) throw OrmException("The statement has ${next} ? placeholders but ${args.size} argument(s) were given")
        return out.toString() to values.toTypedArray()
    }

    /** Runs any SELECT and returns each row as a map keyed by lower-case column label. Joins the open transaction. For libraries built on the datastore (outbox, workflows). */
    fun rows(sql: String, args: Array<Any?> = emptyArray()): List<Map<String, Any?>> = withConnection { c ->
        c.prepareStatement(sql).use { ps ->
            args.forEachIndexed { i, a -> bindAny(ps, i + 1, a, dialect) }
            ps.executeQuery().use { rs ->
                val md = rs.metaData; val out = ArrayList<Map<String, Any?>>()
                while (rs.next()) out += (1..md.columnCount).associate { md.getColumnLabel(it).lowercase() to rs.getObject(it) }
                out
            }
        }
    }

    /** Runs a query that returns one number (`select get_lock(...)`) and returns it. */
    fun nativeScalar(sql: String): Long? = withConnection { c -> c.createStatement().use { st -> st.executeQuery(sql).use { rs -> if (rs.next()) rs.getObject(1)?.let { (it as Number).toLong() } else null } } }

    /** Runs a query that returns one text value (or null). For tests and diagnostics. */
    fun nativeScalarText(sql: String): String? = withConnection { c -> c.createStatement().use { st -> st.executeQuery(sql).use { rs -> if (rs.next()) rs.getString(1) else null } } }

    override fun supportsRelationFilter(meta: EntityMeta<*>, relation: Relation<*>): Boolean =
        (relation.connection.isEmpty() || relation.connection == name) &&
            (relation.junction?.connection ?: relation.throughConnection).let { it.isEmpty() || it == name }

    override fun ping() { withConnection { c -> c.createStatement().use { it.execute("SELECT 1") } } }

    override fun close() { (dataSource as? AutoCloseable)?.close() }

    // ---- Query -> SQL ----

    /** One `?` in the final statement: which argument feeds it, how it is typed and shaped. */
    private class Slot(val arg: Int, val type: ColumnType, val mode: Mode, val element: Int = -1)
    private enum class Mode { PLAIN, STARTS, ENDS, CONTAINS }
    private class Built(val sql: String, val slots: List<Slot>)

    private fun build(meta: EntityMeta<*>, query: Query, args: Array<Any?>, selectFrom: String, qualify: Boolean = false, joins: List<ResolvedJoin> = emptyList()): Built {
        fun make(a: Array<Any?>?): Built {
            val slots = ArrayList<Slot>()
            val sb = StringBuilder(selectFrom)
            if (joins.isEmpty()) {
                query.where?.let { sb.append(" WHERE "); where(it, meta, a, sb, slots, qualify) }
            } else {
                joins.forEach { appendJoin(it, meta, a, sb, slots) }
                // the WHERE of a joined read: the entity's clauses, then the conditions of RIGHT joins (each on its own table)
                val filters = ArrayList<Pair<Condition, EntityMeta<*>>>()
                query.where?.let { filters += it to meta }
                joins.forEach { j -> if (j.type == JoinType.RIGHT) joinCondition(j)?.let { filters += it to j.relation.target } }
                if (filters.isNotEmpty()) {
                    sb.append(" WHERE ")
                    filters.forEachIndexed { i, (c, m) -> if (i > 0) sb.append(" AND "); sb.append('('); where(c, m, a, sb, slots, qualify = true); sb.append(')') }
                }
            }
            if (query.order.isNotEmpty()) {
                sb.append(" ORDER BY ").append(query.order.joinToString(", ") { "${if (qualify) dialect.quote(meta.name) + "." else ""}${dialect.quote(meta.column(it.property).name)} ${if (it.desc) "DESC" else "ASC"}" })
            }
            query.limit?.let { sb.append(" LIMIT ").append(it) }
            query.offset?.let { sb.append(" OFFSET ").append(it) }
            query.lock?.let { sb.append(' ').append(dialect.lockClause(it)) }
            return Built(sb.toString(), slots)
        }
        // Shapes without IN lists never change, so translate them once and keep the result on the query. A join's condition can hold an IN list
        // too, so a joined read is translated for each call.
        return if (joins.isEmpty() && !hasIn(query.where)) query.cached(Pair(this, selectFrom)) { make(null) } else make(args)
    }

    /**
     * What a join adds on the related rows: its own condition and the soft-delete scope of its table (a deleted child never matches), or null.
     * INNER and LEFT joins put it in the ON clause; a RIGHT join keeps unmatched related rows, so it goes in WHERE instead (see [build]).
     */
    private fun joinCondition(j: ResolvedJoin): Condition? {
        val alive = j.relation.target.deleteColumn?.let { Cmp(it.property, Op.IS_NULL) }
        return listOfNotNull(j.on, alive).let { parts -> when (parts.size) { 0 -> null; 1 -> parts[0]; else -> And(parts) } }
    }

    /** Appends one join of a joined read: the related table matched on its foreign key, then (for INNER and LEFT) its condition in the ON clause. */
    private fun appendJoin(j: ResolvedJoin, parent: EntityMeta<*>, args: Array<Any?>?, sb: StringBuilder, slots: MutableList<Slot>) {
        val q = dialect::quote
        val target = j.relation.target
        val pt = q(parent.name); val ct = q(target.name)
        val key = if (j.relation.inverse) "$ct.${q(target.column(j.relation.key).name)} = $pt.${q(parent.idColumn.name)}"
                  else "$ct.${q(target.idColumn.name)} = $pt.${q(parent.column(j.relation.key).name)}"
        val keyword = when (j.type) { JoinType.INNER -> "INNER JOIN"; JoinType.LEFT -> "LEFT JOIN"; JoinType.RIGHT -> "RIGHT JOIN"; JoinType.FULL -> "FULL OUTER JOIN" }
        sb.append(' ').append(keyword).append(' ').append(ct).append(" ON ").append(key)
        val cond = joinCondition(j)
        if (j.type != JoinType.RIGHT && cond != null) { sb.append(" AND ("); where(cond, target, args, sb, slots, qualify = true); sb.append(')') }
    }

    /** Refuses, before any SQL is built, the joins this datastore cannot run, and says why. */
    private fun checkJoins(meta: EntityMeta<*>, joins: List<ResolvedJoin>) {
        if (meta.kindColumn != null) throw OrmException("${meta.type.simpleName} is a table-inheritance base: joins are not supported on it")
        joins.forEach { j ->
            val rel = j.relation
            if (rel.connection.isNotEmpty() && rel.connection != name) throw OrmException("'${rel.name}' lives on connection '${rel.connection}': it cannot be joined on '$name'")
            if (rel.junction != null || rel.kind == RelationKind.MANY_TO_MANY) throw OrmException("'${rel.name}' is kept in a link table: joins follow foreign keys only")
            if (rel.target.name == meta.name) throw OrmException("'${rel.name}' joins ${meta.type.simpleName} to itself: a self join is not supported")
            if (rel.target.kindColumn != null) throw OrmException("'${rel.name}' targets a table-inheritance base: joins are not supported on it")
            if (j.type == JoinType.FULL && !dialect.supportsFullJoin()) throw OrmException("${dialect.name} has no FULL OUTER JOIN: use a LEFT join and a RIGHT join instead")
            if (j.type == JoinType.FULL && joinCondition(j) != null) throw OrmException("a FULL join of '${rel.name}' cannot take a where or read a soft-deleted table: filter the result, or use LEFT and RIGHT joins")
        }
    }

    /** A column of a joined read: a property of the entity, or `relation.property` of a joined relation, read from the table it belongs to. */
    private class JoinedPick(val key: String, val owner: EntityMeta<*>, val pick: SelectPick)

    private fun joinedPicks(meta: EntityMeta<*>, joins: List<ResolvedJoin>, names: List<String>): List<JoinedPick> = names.map { name ->
        val dot = name.indexOf('.')
        if (dot < 0) return@map JoinedPick(name, meta, SelectPick.of(meta, name))
        val relName = name.substring(0, dot)
        val j = joins.firstOrNull { it.relation.name == relName }
            ?: throw OrmException("'$name' is a column of '$relName', which is not joined: add Join(\"$relName\") to the query")
        JoinedPick(name, j.relation.target, SelectPick.of(j.relation.target, name.substring(dot + 1)))
    }

    private fun hasIn(c: Condition?): Boolean = when (c) {
        null -> false
        is Cmp -> c.op == Op.IN || c.op == Op.NOT_IN
        is And -> c.parts.any(::hasIn)
        is Or -> c.parts.any(::hasIn)
        is Not -> hasIn(c.inner)
        is Match -> hasIn(c.inner)
    }

    private fun where(c: Condition, m: EntityMeta<*>, args: Array<Any?>?, sb: StringBuilder, slots: MutableList<Slot>, qualify: Boolean = false) {
        when (c) {
            is And -> join(c.parts, " AND ", m, args, sb, slots, qualify)
            is Or -> join(c.parts, " OR ", m, args, sb, slots, qualify)
            is Not -> { sb.append("NOT ("); where(c.inner, m, args, sb, slots, qualify); sb.append(")") }
            is Match -> match(c, m, args, sb, slots)
            is Cmp -> {
                if ('.' in c.property) { relationFilter(c, m, args, sb, slots); return }
                val col = m.column(c.property)
                comparison(c, col, (if (qualify) dialect.quote(m.name) + "." else "") + dialect.quote(col.name), args, sb, slots)
            }
        }
    }

    /**
     * A condition on a related entity, `findByPlayersName`: a semi-join (`EXISTS`), so a parent is returned once however many related rows match.
     * One hop only, and the related table must live in this database.
     */
    private fun relationFilter(c: Cmp, m: EntityMeta<*>, args: Array<Any?>?, sb: StringBuilder, slots: MutableList<Slot>) {
        val (relName, rest) = c.property.split('.', limit = 2)
        if ('.' in rest) throw OrmException("Only one relation hop is supported in a query: '${c.property}'")
        val rel = relationOf(m, relName)
        val col = rel.target.column(rest)
        relatedExists(relName, m, rel, sb) { comparison(c, col, "r.${dialect.quote(col.name)}", args, sb, slots) }
    }

    /** A condition that one related row satisfies as a whole (TypeORM `innerJoin` with a condition): one `EXISTS`, so the same row must match all of it. */
    private fun match(c: Match, m: EntityMeta<*>, args: Array<Any?>?, sb: StringBuilder, slots: MutableList<Slot>) {
        val rel = relationOf(m, c.relation)
        if (hasPath(c.inner)) throw OrmException("A condition on the related rows of '${c.relation}' cannot filter through another relation; use a separate join for that")
        relatedExists(c.relation, m, rel, sb) { where(c.inner, rel.target, args, sb, slots) }
    }

    @Suppress("UNCHECKED_CAST")
    private fun relationOf(m: EntityMeta<*>, relName: String): Relation<Any> {
        val rel = (m as EntityMeta<Any>).relations[relName] ?: throw OrmException("${m.type.simpleName} has no relation '$relName'")
        if (rel.connection.isNotEmpty() && rel.connection != name) throw OrmException("The relation '$relName' lives on connection '${rel.connection}'; a query can only filter on a relation in the same database")
        return rel
    }

    private fun hasPath(c: Condition): Boolean = when (c) {
        is Cmp -> '.' in c.property
        is And -> c.parts.any(::hasPath)
        is Or -> c.parts.any(::hasPath)
        is Not -> hasPath(c.inner)
        is Match -> true
    }

    /**
     * `EXISTS` over the related rows of [rel], which are aliased `r`; [condition] writes what they must satisfy. A to-many link through a junction table
     * is an `IN` over the junction, so the subquery has only the related table in scope and its unqualified columns mean the related table's.
     */
    private fun relatedExists(relName: String, m: EntityMeta<*>, rel: Relation<Any>, sb: StringBuilder, condition: () -> Unit) {
        val q = dialect::quote
        val target = rel.target
        val outer = "${q(m.name)}.${q(m.idColumn.name)}"
        val link = when {
            rel.junction != null -> {
                val lm = rel.junction!!.meta(m, target)
                register(lm)
                "r.${q(target.idColumn.name)} IN (SELECT j.${q(lm.column("child").name)} FROM ${q(lm.name)} j WHERE j.${q(lm.column("parent").name)} = $outer)"
            }
            rel.inverse -> "r.${q(target.column(rel.key).name)} = $outer"           // the target holds the key: one to many, or one to one with mappedBy
            rel.kind == RelationKind.MANY_TO_MANY -> {
                val through = rel.through!!
                if (rel.throughConnection.isNotEmpty() && rel.throughConnection != name) throw OrmException("The join table of '$relName' is on another connection")
                register(through)
                "r.${q(target.idColumn.name)} IN (SELECT j.${q(through.column(rel.joinChild!!).name)} FROM ${q(through.name)} j WHERE j.${q(through.column(rel.joinParent!!).name)} = $outer)"
            }
            else -> "r.${q(target.idColumn.name)} = ${q(m.name)}.${q(m.column(rel.key).name)}" // this entity holds the key: many to one, or one to one with a joinColumn
        }
        sb.append("EXISTS (SELECT 1 FROM ${q(target.name)} r WHERE $link AND ")
        condition()
        sb.append(")")
    }

    private fun comparison(c: Cmp, col: ColumnMeta, n: String, args: Array<Any?>?, sb: StringBuilder, slots: MutableList<Slot>) {
        run {
            run {
                fun one(op: String, mode: Mode = Mode.PLAIN) { sb.append(n).append(' ').append(op).append(" ?"); slots += Slot(c.arg, col.type, mode) }
                when (c.op) {
                    Op.EQ -> one("="); Op.NE -> one("<>"); Op.LT -> one("<"); Op.LE -> one("<="); Op.GT -> one(">"); Op.GE -> one(">=")
                    Op.LIKE -> one("LIKE")
                    Op.STARTS_WITH -> { one("LIKE", Mode.STARTS); sb.append(" ESCAPE '!'") }
                    Op.ENDS_WITH -> { one("LIKE", Mode.ENDS); sb.append(" ESCAPE '!'") }
                    Op.CONTAINS -> { one("LIKE", Mode.CONTAINS); sb.append(" ESCAPE '!'") }
                    Op.BETWEEN -> { sb.append(n).append(" BETWEEN ? AND ?"); slots += Slot(c.arg, col.type, Mode.PLAIN); slots += Slot(c.arg + 1, col.type, Mode.PLAIN) }
                    Op.IS_NULL -> sb.append(n).append(" IS NULL")
                    Op.IS_NOT_NULL -> sb.append(n).append(" IS NOT NULL")
                    Op.TRUE -> sb.append(n).append(" = TRUE")
                    Op.FALSE -> sb.append(n).append(" = FALSE")
                    Op.IN, Op.NOT_IN -> {
                        val items = (args!![c.arg] as Collection<*>)
                        if (items.isEmpty()) { sb.append(if (c.op == Op.IN) "1 = 0" else "1 = 1"); return }
                        sb.append(n).append(if (c.op == Op.IN) " IN (" else " NOT IN (").append(items.joinToString(", ") { "?" }).append(")")
                        for (i in items.indices) slots += Slot(c.arg, col.type, Mode.PLAIN, element = i)
                    }
                }
            }
        }
    }

    private fun join(parts: List<Condition>, sep: String, m: EntityMeta<*>, args: Array<Any?>?, sb: StringBuilder, slots: MutableList<Slot>, qualify: Boolean = false) {
        sb.append("(")
        parts.forEachIndexed { i, p -> if (i > 0) sb.append(sep); where(p, m, args, sb, slots, qualify) }
        sb.append(")")
    }

    @Suppress("UNCHECKED_CAST")
    override fun <T : Any> findJoined(meta: EntityMeta<T>, query: Query, args: Array<Any?>, relation: Relation<T>): List<T>? {
        // a locked read goes through find, which adds the lock; the joined statement below does not take one
        if (query.limit != null || query.offset != null || query.lock != null) return null
        if (relation.connection.isNotEmpty() && relation.connection != name) return null
        val target = relation.target as EntityMeta<Any>
        register(target)
        // links kept in a table of their own (a junction table, or a join entity): the child is reached through it
        var link: Triple<String, String, String>? = null
        val junction = relation.junction
        if (junction != null) {
            if (junction.connection.isNotEmpty() && junction.connection != name) return null
            val lm = junction.meta(meta, target); register(lm)
            link = Triple(lm.name, lm.column("parent").name, lm.column("child").name)
        } else if (relation.kind == RelationKind.MANY_TO_MANY) {
            if (relation.throughConnection.isNotEmpty() && relation.throughConnection != name) return null
            val through = relation.through!!; register(through)
            link = Triple(through.name, through.column(relation.joinParent!!).name, through.column(relation.joinChild!!).name)
        }
        val q = dialect::quote
        val pt = q(meta.name); val ct = q(target.name)
        val select = meta.columns.joinToString(", ") { "$pt.${q(it.name)}" } + ", " + target.columns.joinToString(", ") { "$ct.${q(it.name)}" }
        val joinSql = if (link != null) {
            val lt = q(link.first)
            "LEFT JOIN $lt ON $lt.${q(link.second)} = $pt.${q(meta.idColumn.name)} LEFT JOIN $ct ON $ct.${q(target.idColumn.name)} = $lt.${q(link.third)}"
        } else {
            val on = if (relation.inverse) "$ct.${q(target.column(relation.key).name)} = $pt.${q(meta.idColumn.name)}"
                     else "$ct.${q(target.idColumn.name)} = $pt.${q(meta.column(relation.key).name)}"
            "LEFT JOIN $ct ON $on"
        }
        val built = build(meta, query, args, "SELECT $select FROM $pt $joinSql", qualify = true)
        return withConnection { c ->
            c.prepareStatement(built.sql).use { ps ->
                bindAll(ps, meta, built, args)
                ps.executeQuery().use { rs ->
                    val pr = JdbcReader(rs, dialect, IntArray(meta.columns.size) { it + 1 })
                    val cr = JdbcReader(rs, dialect, IntArray(target.columns.size) { meta.columns.size + it + 1 })
                    val childId = meta.columns.size + target.columns.indexOf(target.idColumn) + 1
                    val rows = LinkedHashMap<String, Pair<T, ArrayList<Any>>>()
                    while (rs.next()) {
                        val parent = meta.read(pr)
                        val entry = rows.getOrPut(meta.idOf(parent).toString()) { parent to ArrayList() }
                        if (rs.getObject(childId) != null) entry.second += target.read(cr)       // a LEFT JOIN row without a child has NULLs here
                    }
                    rows.values.map { (p, kids) -> relation.set(p, if (relation.single) kids.firstOrNull() else kids) }
                }
            }
        }
    }

    private fun bindAll(ps: PreparedStatement, meta: EntityMeta<*>, built: Built, args: Array<Any?>, offset: Int = 0) {
        built.slots.forEachIndexed { i, s ->
            var v: Any? = args[s.arg]
            if (s.element >= 0) v = (v as Collection<*>).elementAt(s.element)
            if (s.mode != Mode.PLAIN) {
                val escaped = v.toString().replace("!", "!!").replace("%", "!%").replace("_", "!_")
                v = when (s.mode) { Mode.STARTS -> "$escaped%"; Mode.ENDS -> "%$escaped"; else -> "%$escaped%" }
            }
            bindValue(ps, i + 1 + offset, s.type, v, dialect)
        }
    }

    companion object {
        /** Builds a pooled datastore. Plugins call this with their dialect. */
        fun create(name: String, dialect: SqlDialect, url: String, user: String?, password: String?, poolSize: Int = 10, tune: HikariConfig.() -> Unit = {}): SqlDatastore {
            val config = HikariConfig().apply {
                jdbcUrl = url
                this.username = user
                this.password = password
                maximumPoolSize = poolSize
                poolName = "kest-$name"
                tune()
            }
            return SqlDatastore(name, HikariDataSource(config), dialect)
        }
    }
}
