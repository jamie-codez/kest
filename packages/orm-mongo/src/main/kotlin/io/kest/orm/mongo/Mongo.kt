@file:JvmName("Mongo")
package io.kest.orm.mongo

import com.mongodb.ConnectionString
import com.mongodb.ErrorCategory
import com.mongodb.MongoBulkWriteException
import com.mongodb.MongoClientSettings
import com.mongodb.MongoWriteException
import org.bson.UuidRepresentation
import com.mongodb.client.ClientSession
import com.mongodb.client.MongoClient
import com.mongodb.client.MongoClients
import com.mongodb.client.MongoCollection
import com.mongodb.client.MongoDatabase
import com.mongodb.client.model.CountOptions
import com.mongodb.client.model.Filters
import com.mongodb.client.model.Projections
import com.mongodb.client.model.ReplaceOptions
import com.mongodb.client.model.Sorts
import com.mongodb.client.model.Updates
import io.kest.orm.*
import org.bson.Document
import org.bson.conversions.Bson
import org.bson.types.Binary
import org.bson.types.Decimal128
import org.bson.types.ObjectId
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Date
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern

/**
 * MongoDB datastore. Single-document writes are atomic natively; [transaction], `saveAll` and the bulk `updateWhere` and `delete` use
 * multi-document transactions, which MongoDB only offers on a replica set or sharded cluster (a single-node replica set is enough).
 * Pass `transactions = false` for a standalone server: batches then stop being all-or-nothing.
 */
/** A change to a MongoDB schema, as the data a migration file stores. */
sealed class MongoChange {
    abstract val description: String
    abstract val up: Map<String, Any?>
    abstract val down: Map<String, Any?>
    class CreateCollection(val collection: String) : MongoChange() {
        override val description get() = "create collection $collection"
        override val up get() = mapOf("op" to "createCollection", "collection" to collection)
        override val down get() = mapOf("op" to "dropCollection", "collection" to collection)
    }
    class CreateIndex(val collection: String, val name: String, val fields: List<String>, val unique: Boolean) : MongoChange() {
        override val description get() = "create ${if (unique) "unique " else ""}index $name on $collection"
        override val up get() = mapOf("op" to "createIndex", "collection" to collection, "name" to name, "fields" to fields, "unique" to unique)
        override val down get() = mapOf("op" to "dropIndex", "collection" to collection, "name" to name)
    }
    class DropIndex(val collection: String, val name: String, val fields: List<String>, val unique: Boolean) : MongoChange() {
        override val description get() = "drop ${if (unique) "unique " else ""}index $name on $collection"
        override val up get() = mapOf("op" to "dropIndex", "collection" to collection, "name" to name)
        override val down get() = mapOf("op" to "createIndex", "collection" to collection, "name" to name, "fields" to fields, "unique" to unique)
    }
}

/** An index the entities ask for. */
internal class WantedIndex(val name: String, val fields: List<String>, val unique: Boolean)

class MongoDatastore(
    override val name: String,
    private val client: MongoClient,
    private val database: MongoDatabase,
    private val transactions: Boolean = true,
) : Datastore {
    override fun <T : Any> repositoryFor(orm: io.kest.orm.Orm, meta: io.kest.orm.EntityMeta<T>): Any = MongoRepositories.of(orm, meta, name)


    private val current = ThreadLocal<ClientSession?>()
    private val metas = LinkedHashMap<String, EntityMeta<*>>()
    private val collections = ConcurrentHashMap<String, MongoCollection<Document>>()

    private fun col(m: EntityMeta<*>): MongoCollection<Document> = collections.getOrPut(m.name) { database.getCollection(m.name) }

    // ---- transactions ----

    private class MongoTx(val session: ClientSession) { var rollbackOnly = false }
    private val state = ThreadLocal<MongoTx?>()

    override fun <R> transaction(block: () -> R): R = transaction(TransactionOptions.DEFAULT, block)
    override fun inTransaction(): Boolean = state.get() != null
    override fun setRollbackOnly() { (state.get() ?: throw IllegalTransactionStateException("[$name] there is no open transaction")).rollbackOnly = true }

    /** MongoDB honours propagation and the rollback rules; isolation and read-only are not settings of a MongoDB transaction and are ignored. */
    override fun <R> transaction(options: TransactionOptions, block: () -> R): R {
        val outer = state.get()
        fun suspended(b: () -> R): R { state.set(null); current.set(null); try { return b() } finally { state.set(outer); current.set(outer?.session) } }
        return when (options.propagation) {
            Propagation.REQUIRED, Propagation.NESTED -> if (outer != null) joined(outer, options, block) else begin(options, block)
            Propagation.REQUIRES_NEW -> suspended { begin(options, block) }
            Propagation.SUPPORTS -> block()
            Propagation.MANDATORY -> if (outer == null) throw TransactionRequiredException("[$name] this call needs a transaction and none is open") else joined(outer, options, block)
            Propagation.NEVER -> if (outer != null) throw IllegalTransactionStateException("[$name] this call must not run inside a transaction") else block()
            Propagation.NOT_SUPPORTED -> suspended(block)
        }
    }

    private fun <R> joined(outer: MongoTx, options: TransactionOptions, block: () -> R): R =
        try { block() } catch (e: Throwable) { if (options.rollsBackOn(e)) outer.rollbackOnly = true; throw e }

    private fun <R> begin(options: TransactionOptions, block: () -> R): R {
        if (!transactions) return block()
        val session = client.startSession()
        val tx = MongoTx(session)
        try {
            session.startTransaction()
            current.set(session); state.set(tx)
            val result = try { block() } catch (e: Throwable) {
                if (options.rollsBackOn(e) || tx.rollbackOnly) runCatching { session.abortTransaction() } else runCatching { session.commitTransaction() }
                throw e
            }
            if (tx.rollbackOnly) { session.abortTransaction(); throw UnexpectedRollbackException("[$name] the transaction was marked rollback-only, so it was rolled back instead of committed") }
            session.commitTransaction()
            return result
        } finally {
            current.set(null); state.set(null)
            session.close()
        }
    }

    private inline fun <R> guard(block: () -> R): R = try { block() } catch (e: MongoWriteException) {
        throw if (e.error.category == ErrorCategory.DUPLICATE_KEY) DuplicateKeyException("[$name] ${e.message}", e) else OrmException("[$name] ${e.message}", e)
    } catch (e: MongoBulkWriteException) {
        throw if (e.writeErrors.any { it.category == ErrorCategory.DUPLICATE_KEY }) DuplicateKeyException("[$name] ${e.message}", e) else OrmException("[$name] ${e.message}", e)
    }

    // ---- schema ----

    override var synchronize = false

    override fun register(meta: EntityMeta<*>) {
        val first = synchronized(metas) { metas.put(meta.name, meta) == null }
        if (first && synchronize) {
            if (meta.name !in database.listCollectionNames()) database.createCollection(meta.name)
            createIndexes(meta)
        }
    }

    override fun createSchema() {
        val existing = database.listCollectionNames().toSet()
        synchronized(metas) { metas.values.toList() }.forEach {
            if (it.name !in existing) database.createCollection(it.name)
            createIndexes(it)
        }
    }

    /** What the entity declares, as MongoDB indexes: every unique column, and every `@Index`. Creating one that exists with the same shape is a no-op. */
    internal fun wantedIndexes(meta: EntityMeta<*>): List<WantedIndex> =
        meta.columns.filter { it.unique && !it.id }.map { WantedIndex("${it.name}_1", listOf(it.name), true) } +
            meta.indexes.map { i -> WantedIndex(i.name, i.properties.map { p -> meta.column(p).name }, i.unique) }

    /** The database itself, for hand-written migrations. */
    val db: MongoDatabase get() = database

    /** Every entity this datastore has been told about. */
    fun registeredEntities(): List<EntityMeta<*>> = synchronized(metas) { metas.values.toList() }

    /** What would have to change for the collections and indexes to match the registered entities. Reads only. */
    fun schemaChanges(entities: List<EntityMeta<*>> = registeredEntities()): List<MongoChange> {
        val out = ArrayList<MongoChange>()
        val existing = database.listCollectionNames().toSet()
        for (m in entities) {
            if (m.name !in existing) out += MongoChange.CreateCollection(m.name)
            val have = if (m.name in existing) database.getCollection(m.name).listIndexes().toList().filter { it.getString("name") != "_id_" } else emptyList()
            fun fields(d: Document) = (d["key"] as Document).keys.toList()
            val wantedList = wantedIndexes(m)
            for (w in wantedList) if (have.none { fields(it) == w.fields && (it.getBoolean("unique") == true) == w.unique }) out += MongoChange.CreateIndex(m.name, w.name, w.fields, w.unique)
            for (h in have) if (wantedList.none { it.fields == fields(h) && it.unique == (h.getBoolean("unique") == true) })
                out += MongoChange.DropIndex(m.name, h.getString("name"), fields(h), h.getBoolean("unique") == true)
        }
        return out
    }

    /** Applies the operations of a migration (the up or the down side). */
    fun applyOps(ops: List<Map<String, Any?>>) {
        for (op in ops) {
            val coll = op["collection"] as String
            when (val kind = op["op"] as String) {
                "createCollection" -> if (coll !in database.listCollectionNames()) database.createCollection(coll)
                "dropCollection" -> database.getCollection(coll).drop()
                "createIndex" -> {
                    @Suppress("UNCHECKED_CAST") val fields = op["fields"] as List<String>
                    database.getCollection(coll).createIndex(com.mongodb.client.model.Indexes.ascending(fields), com.mongodb.client.model.IndexOptions().unique(op["unique"] == true).name(op["name"] as String))
                }
                "dropIndex" -> runCatching { database.getCollection(coll).dropIndex(op["name"] as String) }
                else -> throw OrmException("Unknown migration operation '$kind'")
            }
        }
    }

    private fun createIndexes(meta: EntityMeta<*>) {
        for (w in wantedIndexes(meta)) {
            val keys = com.mongodb.client.model.Indexes.ascending(w.fields)
            col(meta).createIndex(keys, com.mongodb.client.model.IndexOptions().unique(w.unique).name(w.name))
        }
    }

    // ---- mapping ----

    private fun fieldOf(c: ColumnMeta) = if (c.id) "_id" else c.name

    private fun isObjectIdKey(m: EntityMeta<*>) = m.idStrategy == IdStrategy.OBJECT_ID && m.idColumn.type == ColumnType.STRING

    /** Converts a Kotlin value to what is stored in BSON for a column of [type]. */
    private fun toBson(type: ColumnType, v: Any?): Any? = when {
        v == null -> null
        v is Enum<*> -> v.name
        v is Instant -> Date.from(v)
        v is BigDecimal -> Decimal128(v)
        v is LocalDate || v is LocalDateTime -> v.toString()
        type == ColumnType.INT || type == ColumnType.SHORT -> (v as Number).toInt()
        type == ColumnType.LONG -> (v as Number).toLong()
        type == ColumnType.DECIMAL -> Decimal128(BigDecimal(v.toString()))
        type == ColumnType.UUID && v is String -> UUID.fromString(v)
        else -> v
    }

    private fun idToBson(m: EntityMeta<*>, id: Any?): Any? =
        if (isObjectIdKey(m) && id is String && ObjectId.isValid(id)) ObjectId(id) else toBson(m.idColumn.type, id)

    private inner class DocWriter(val m: EntityMeta<*>, val doc: Document) : RowWriter {
        private fun put(i: Int, v: Any?) {
            val c = m.columns[i]
            doc[fieldOf(c)] = if (c.id) idToBson(m, v) else toBson(c.type, v)
        }
        override fun setNull(i: Int) = put(i, null)
        override fun string(i: Int, v: String) = put(i, v)
        override fun int(i: Int, v: Int) = put(i, v)
        override fun long(i: Int, v: Long) = put(i, v)
        override fun short(i: Int, v: Short) = put(i, v.toInt())
        override fun bool(i: Int, v: Boolean) = put(i, v)
        override fun double(i: Int, v: Double) = put(i, v)
        override fun float(i: Int, v: Float) = put(i, v.toDouble())
        override fun decimal(i: Int, v: BigDecimal) = put(i, v)
        override fun uuid(i: Int, v: UUID) = put(i, v)
        override fun instant(i: Int, v: Instant) = put(i, v)
        override fun localDate(i: Int, v: LocalDate) = put(i, v)
        override fun localDateTime(i: Int, v: LocalDateTime) = put(i, v)
        override fun bytes(i: Int, v: ByteArray) = put(i, v)
    }

    private inner class DocReader(val m: EntityMeta<*>, val doc: Document, val columns: List<ColumnMeta>? = null) : RowReader {
        // columns maps a reader position to the column it reads: null for a whole entity (the entity's columns), the selected columns for a projection
        private fun v(i: Int): Any? = doc[fieldOf(columns?.get(i) ?: m.columns[i])]
        override fun isNull(i: Int) = v(i) == null
        override fun string(i: Int): String = when (val x = v(i)) { is ObjectId -> x.toHexString(); else -> x as String }
        override fun int(i: Int) = (v(i) as Number).toInt()
        override fun long(i: Int) = (v(i) as Number).toLong()
        override fun short(i: Int) = (v(i) as Number).toShort()
        override fun bool(i: Int) = v(i) as Boolean
        override fun double(i: Int) = (v(i) as Number).toDouble()
        override fun float(i: Int) = (v(i) as Number).toFloat()
        override fun decimal(i: Int): BigDecimal = when (val x = v(i)) { is Decimal128 -> x.bigDecimalValue(); else -> BigDecimal(x.toString()) }
        override fun uuid(i: Int): UUID = when (val x = v(i)) { is UUID -> x; else -> UUID.fromString(x.toString()) }
        override fun instant(i: Int): Instant = (v(i) as Date).toInstant()
        override fun localDate(i: Int): LocalDate = LocalDate.parse(v(i) as String)
        override fun localDateTime(i: Int): LocalDateTime = LocalDateTime.parse(v(i) as String)
        override fun bytes(i: Int): ByteArray = when (val x = v(i)) { is Binary -> x.data; else -> x as ByteArray }
    }

    private fun <T : Any> toDoc(m: EntityMeta<T>, e: T) = Document().also { m.write(e, DocWriter(m, it)) }
    private fun <T : Any> fromDoc(m: EntityMeta<T>, d: Document): T = m.read(DocReader(m, d))

    private fun <T : Any> withKey(m: EntityMeta<T>, e: T): T = when {
        !m.isNew(e) -> e
        m.idStrategy == IdStrategy.UUID -> m.withId(e, if (m.idColumn.type == ColumnType.UUID) UUID.randomUUID() else UUID.randomUUID().toString())
        m.idStrategy == IdStrategy.OBJECT_ID -> m.withId(e, ObjectId().toHexString())
        m.idStrategy == IdStrategy.IDENTITY -> throw OrmException("MongoDB has no auto-increment keys. Use @Generated(IdStrategy.OBJECT_ID) with a String id or IdStrategy.UUID with a UUID id.")
        else -> e
    }

    // ---- writes ----

    override fun <T : Any> insert(meta: EntityMeta<T>, entity: T): T = guard {
        val e = withKey(meta, entity)
        val s = current.get()
        if (s != null) col(meta).insertOne(s, toDoc(meta, e)) else col(meta).insertOne(toDoc(meta, e))
        e
    }

    override fun <T : Any> insertAll(meta: EntityMeta<T>, entities: List<T>): List<T> = transaction {
        guard {
            val items = entities.map { withKey(meta, it) }
            val docs = items.map { toDoc(meta, it) }
            val s = current.get()
            if (s != null) col(meta).insertMany(s, docs) else col(meta).insertMany(docs)
            items
        }
    }

    override fun <T : Any> upsert(meta: EntityMeta<T>, entity: T): T = guard {
        val doc = toDoc(meta, entity)
        val filter = Filters.eq("_id", idToBson(meta, meta.idOf(entity)))
        val s = current.get()
        if (s != null) col(meta).replaceOne(s, filter, doc, ReplaceOptions().upsert(true)) else col(meta).replaceOne(filter, doc, ReplaceOptions().upsert(true))
        entity
    }

    override fun <T : Any> update(meta: EntityMeta<T>, entity: T): T = guard {
        val v = meta.versionColumn
        val next = if (v != null) meta.withVersion(entity, meta.versionOf(entity) + 1) else entity
        val idFilter = Filters.eq("_id", idToBson(meta, meta.idOf(entity)))
        val filter = if (v != null) Filters.and(idFilter, Filters.eq(fieldOf(v), meta.versionOf(entity))) else idFilter
        val s = current.get()
        val doc = toDoc(meta, next)
        val r = if (s != null) col(meta).replaceOne(s, filter, doc) else col(meta).replaceOne(filter, doc)
        if (r.matchedCount == 0L) {
            if (v != null) throw OptimisticLockException("${meta.type.simpleName} ${meta.idOf(entity)} was changed or deleted by someone else (version ${meta.versionOf(entity)})")
            throw EntityNotFoundException("${meta.type.simpleName} ${meta.idOf(entity)} does not exist")
        }
        next
    }

    // ---- reads ----

    override fun <T : Any> findById(meta: EntityMeta<T>, id: Any): T? = guard {
        val f = Filters.eq("_id", idToBson(meta, id))
        val s = current.get()
        val d = (if (s != null) col(meta).find(s, f) else col(meta).find(f)).first()
        d?.let { fromDoc(meta, it) }
    }

    override fun <T : Any> find(meta: EntityMeta<T>, query: Query, args: Array<Any?>): List<T> = guard {
        if (query.lock != null) throw OrmException("MongoDB has no row locks: lock() is for SQL datastores")
        val s = current.get()
        var it = if (s != null) col(meta).find(s, filter(meta, query.where, args)) else col(meta).find(filter(meta, query.where, args))
        if (query.order.isNotEmpty()) {
            it = it.sort(Sorts.orderBy(query.order.map { o -> val f = fieldOf(meta.column(o.property)); if (o.desc) Sorts.descending(f) else Sorts.ascending(f) }))
        }
        query.offset?.let { o -> it = it.skip(o) }
        query.limit?.let { l -> it = it.limit(l) }
        it.map { d -> fromDoc(meta, d) }.into(ArrayList())
    }

    /** Only the selected fields of the matching documents (MongoDB's projection), each read as the entity reads that property. */
    override fun <T : Any> project(meta: EntityMeta<T>, query: Query, args: Array<Any?>): List<Map<String, Any?>> = guard {
        if (query.lock != null) throw OrmException("MongoDB has no row locks: lock() is for SQL datastores")
        val picks = query.select.orEmpty().map { SelectPick.of(meta, it) }
        if (picks.isEmpty()) throw OrmException("No column is selected for ${meta.type.simpleName}")
        // a @TableInheritance base also reads its kind, which names the child whose metadata reads each row's properties (as SQL does)
        val kind = meta.kindColumn
        val fields = (picks.map { it.column } + listOfNotNull(kind)).map { fieldOf(it) }.distinct()
        val s = current.get()
        val f = filter(meta, query.where, args)
        var it = (if (s != null) col(meta).find(s, f) else col(meta).find(f)).projection(Projections.include(fields))
        if (query.order.isNotEmpty()) {
            it = it.sort(Sorts.orderBy(query.order.map { o -> val fld = fieldOf(meta.column(o.property)); if (o.desc) Sorts.descending(fld) else Sorts.ascending(fld) }))
        }
        query.offset?.let { o -> it = it.skip(o) }
        query.limit?.let { l -> it = it.limit(l) }
        it.map { d ->
            val reader = DocReader(meta, d, picks.map { p -> p.column })
            val child = if (kind == null) null else d.getString(fieldOf(kind)).let { k -> meta.subtypeOf(k) ?: throw OrmException("${meta.type.simpleName} has no subtype for the kind '$k'") }
            val row = LinkedHashMap<String, Any?>()
            picks.forEachIndexed { i, p ->
                row[p.key] = when {
                    kind != null && p.column.name == kind.name -> reader.string(i)   // the kind of the row, selected by the base
                    child == null -> p.read(meta, reader, i)
                    child.storesOwn(p.column.property) -> p.read(child, reader, i)
                    else -> null                                   // a property that only another subtype stores
                }
            }
            row
        }.into(ArrayList())
    }

    /** Entities for a raw MongoDB filter document. Used by `MongoRepository.findRaw`. */
    fun <T : Any> findRaw(meta: EntityMeta<T>, filter: Document): List<T> = guard {
        val s = current.get()
        (if (s != null) col(meta).find(s, filter) else col(meta).find(filter)).map { d -> fromDoc(meta, d) }.into(ArrayList())
    }

    override fun count(meta: EntityMeta<*>, query: Query, args: Array<Any?>): Long = guard {
        val s = current.get()
        val f = filter(meta, query.where, args)
        val opts = CountOptions().also { o -> query.limit?.let { o.limit(it) } }
        if (s != null) col(meta).countDocuments(s, f, opts) else col(meta).countDocuments(f, opts)
    }

    // A bulk write is one transaction when none is open, as saveAll is: updateMany and deleteMany change one document at a time, so a
    // failure part-way (a duplicate unique value on the second document, say) would otherwise keep the documents already changed.
    // A write that matches at most one document is atomic on its own, so it runs without a transaction: a standalone server, which
    // rejects transactions, still deletes one product by id.
    private fun <R> bulk(meta: EntityMeta<*>, f: Bson, block: () -> R): R =
        if (current.get() != null || col(meta).countDocuments(f) <= 1) guard(block) else transaction { guard(block) }

    override fun delete(meta: EntityMeta<*>, query: Query, args: Array<Any?>): Long {
        val f = filter(meta, query.where, args)
        return bulk(meta, f) {
            val s = current.get()
            (if (s != null) col(meta).deleteMany(s, f) else col(meta).deleteMany(f)).deletedCount
        }
    }

    override fun updateWhere(meta: EntityMeta<*>, query: Query, args: Array<Any?>, set: List<Assignment>): Long {
        if (set.isEmpty()) throw OrmException("A bulk update needs at least one set(...)")
        val f = filter(meta, query.where, args)
        // each value is stored as an entity write stores it (a LocalDate as a string, say), so the entity reads give it back
        val u = Updates.combine(set.map { a -> val col = meta.column(a.property); Updates.set(fieldOf(col), toBsonValue(col, meta, a.value)) })
        return bulk(meta, f) {
            val s = current.get()
            (if (s != null) col(meta).updateMany(s, f, u) else col(meta).updateMany(f, u)).modifiedCount
        }
    }

    override fun ping() { database.runCommand(Document("ping", 1)) }

    override fun close() = client.close()

    // ---- Query -> BSON ----

    private fun filter(m: EntityMeta<*>, c: Condition?, args: Array<Any?>): Bson = if (c == null) Document() else cond(m, c, args)

    /**
     * The negation of [inner], with SQL's null rules. SQL's negations are unknown for a null column, so a null row is not matched; MongoDB's
     * `$ne`, `$nin` and `$nor` match null and missing fields, so a negated comparison of one column also requires the column to be set.
     * The cases that would otherwise compound are settled first: a double negation is the inner condition itself, `NOT (x IS NULL)` is
     * `x IS NOT NULL` and the reverse, and `NOT (x IN ())` holds for every row. A negation over several columns (a Not of an And or an Or)
     * keeps MongoDB's `$nor`, so it can differ from SQL when a column is null.
     */
    private fun negate(m: EntityMeta<*>, inner: Condition, args: Array<Any?>): Bson = when {
        inner is Not -> cond(m, inner.inner, args)
        inner is Cmp && inner.op == Op.IS_NULL -> Filters.ne(fieldOf(m.column(inner.property)), null)
        inner is Cmp && inner.op == Op.IS_NOT_NULL -> Filters.eq(fieldOf(m.column(inner.property)), null)
        inner is Cmp && inner.op == Op.IN && (args[inner.arg] as Collection<*>).isEmpty() -> Document()
        inner is Cmp -> Filters.and(Filters.nor(cond(m, inner, args)), Filters.ne(fieldOf(m.column(inner.property)), null))
        else -> Filters.nor(cond(m, inner, args))
    }

    private fun cond(m: EntityMeta<*>, c: Condition, args: Array<Any?>): Bson = when (c) {
        is And -> Filters.and(c.parts.map { cond(m, it, args) })
        is Or -> Filters.or(c.parts.map { cond(m, it, args) })
        // SQL's negations (<>, NOT IN, NOT (...)) are unknown for a null column, so such a row is not matched. MongoDB's $ne, $nin and $nor match
        // null and missing fields, so each negation of one column also requires the column to be set. A negation over several columns (a Not of
        // an And or an Or) keeps MongoDB's $nor: a per-column guard would be wrong there, so it can differ from SQL when a column is null.
        is Not -> negate(m, c.inner, args)
        // the orm resolves these into IN conditions before a document store sees them (see RelationFilters)
        is Match -> throw OrmException("internal: a condition on related rows (${c.relation}) reached MongoDB unresolved")
        is Cmp -> {
            if ('.' in c.property) throw OrmException("Filtering on a related entity ('${c.property}') needs a SQL datastore; MongoDB documents hold no joins. Load the relation with fetch() or query the other collection first")
            val col = m.column(c.property)
            val f = fieldOf(col)
            fun arg(i: Int = c.arg): Any? = if (col.id) idToBson(m, args[i]) else toBson(col.type, args[i])
            when (c.op) {
                Op.EQ -> Filters.eq(f, arg())
                // `<>` is unknown for a null column in SQL, so a null field is not matched here either (see Not above)
                Op.NE -> Filters.and(Filters.ne(f, arg()), Filters.ne(f, null))
                Op.LT -> Filters.lt(f, arg()); Op.LE -> Filters.lte(f, arg())
                Op.GT -> Filters.gt(f, arg()); Op.GE -> Filters.gte(f, arg())
                Op.LIKE -> Filters.regex(f, "^" + likeToRegex(args[c.arg].toString()) + "$")
                Op.STARTS_WITH -> Filters.regex(f, "^" + Pattern.quote(args[c.arg].toString()))
                Op.ENDS_WITH -> Filters.regex(f, Pattern.quote(args[c.arg].toString()) + "$")
                Op.CONTAINS -> Filters.regex(f, Pattern.quote(args[c.arg].toString()))
                Op.IN -> Filters.`in`(f, (args[c.arg] as Collection<*>).map { toBsonValue(col, m, it) })
                // NOT IN an empty list holds for every row, nulls included, as it does in SQL
                Op.NOT_IN -> (args[c.arg] as Collection<*>).let { values ->
                    if (values.isEmpty()) Document() else Filters.and(Filters.nin(f, values.map { toBsonValue(col, m, it) }), Filters.ne(f, null))
                }
                Op.BETWEEN -> Filters.and(Filters.gte(f, arg()), Filters.lte(f, arg(c.arg + 1)))
                Op.IS_NULL -> Filters.eq(f, null)
                Op.IS_NOT_NULL -> Filters.ne(f, null)
                Op.TRUE -> Filters.eq(f, true)
                Op.FALSE -> Filters.eq(f, false)
            }
        }
    }

    private fun toBsonValue(col: ColumnMeta, m: EntityMeta<*>, v: Any?) = if (col.id) idToBson(m, v) else toBson(col.type, v)

    /** SQL LIKE (`%`, `_`) as a regex body, everything else literal. */
    private fun likeToRegex(like: String): String = buildString {
        val lit = StringBuilder()
        fun flush() { if (lit.isNotEmpty()) { append(Pattern.quote(lit.toString())); lit.setLength(0) } }
        for (ch in like) when (ch) { '%' -> { flush(); append(".*") }; '_' -> { flush(); append('.') }; else -> lit.append(ch) }
        flush()
    }
}

