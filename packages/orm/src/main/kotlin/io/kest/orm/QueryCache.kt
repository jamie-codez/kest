package io.kest.orm

import io.kest.cache.CacheStore
import io.kest.cache.InMemoryCacheStore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.math.BigDecimal
import java.math.BigInteger
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.UUID

/**
 * The query-result cache of one connection, like TypeORM's `cache` option. Choose the provider with [store]:
 * ```
 * Orm {
 *     postgres("main", "jdbc:postgresql://localhost/shop", "shop", System.getenv("DB_PASSWORD"))
 *     queryCache("main") {
 *         store = RedisCacheStore("redis", 6379, "shop:orm:")     // any CacheStore: memory, Caffeine, files, Redis, Memcached, layered
 *         duration = Duration.ofMinutes(1)
 *     }
 * }
 * ```
 * Only the methods marked `@QueryCache` are cached, unless [alwaysEnabled] caches every find, count and findById.
 */
class QueryCacheOptions {
    /** Where the results are kept. Shared stores (Redis, Memcached) let every instance use the same results. */
    var store: CacheStore = InMemoryCacheStore(10_000)

    /** How long a result lives when its query does not say. Null keeps it until a write or [QueryResultCache.clear]. */
    var duration: Duration? = Duration.ofSeconds(30)

    /** Cache every find, count and findById on this connection, not only the queries marked `@QueryCache`. */
    var alwaysEnabled: Boolean = false

    /** Drop the cached results of the connection whenever a repository writes to it. Off, results live until their [duration] ends. */
    var invalidateOnWrite: Boolean = true

    /**
     * A failing cache store is bypassed: the read goes to the database, and the result is not stored. Invalidation is not covered:
     * when a write cannot clear the cached results, the write throws, so a stale result is never served silently.
     */
    var ignoreErrors: Boolean = true

    /** Prefix of every key, so several applications can share one store. */
    var prefix: String = "kest:orm:"
}

/** A query marked for caching. [seconds] is its lifetime (-1: the connection's [QueryCacheOptions.duration], 0: no expiry); [id] names it for [QueryResultCache.remove]. */
class QueryCacheSpec(val seconds: Long = -1, val id: String = "")

/** Caches the result of this repository method in the query cache of its connection. See [QueryCacheOptions]. */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class QueryCache(val seconds: Long = -1, val id: String = "")

/**
 * Drops cached query results. Obtained from `orm.queryResultCache("main")`.
 *
 * Writes through a repository already drop the results of their connection (see [QueryCacheOptions.invalidateOnWrite]). Use this for
 * writes that bypass repositories, or to drop the results of one `@QueryCache(id = ...)` query.
 */
class QueryResultCache internal constructor(private val connection: String, private val options: QueryCacheOptions) {
    private val root = options.prefix + connection
    private val generationKey = "$root:gen"

    /** Drops the cached results of the queries whose `id` is one of [ids]. Other queries keep theirs. */
    fun remove(ids: Collection<String>) {
        ids.forEach { bump(idKey(it)) }
    }

    /** Drops every cached result of this connection. */
    fun clear() = bump(generationKey)

    internal fun invalidate() {
        if (options.invalidateOnWrite) clear()
    }

    private fun idKey(id: String) = "$root:id:$id"

    /** Gives a key a fresh token. Entries stored under the old token are never read again, so nothing is deleted. */
    private fun bump(key: String) = options.store.set(key, newToken().toByteArray(Charsets.UTF_8), null)

    /** The token of [key]. A missing one gets a fresh token (never a constant), so entries of an evicted token are unreachable. */
    private fun generation(key: String): String {
        options.store.get(key)?.let { return String(it, Charsets.UTF_8) }
        val fresh = newToken()
        options.store.set(key, fresh.toByteArray(Charsets.UTF_8), null)
        return fresh
    }

    private fun newToken(): String = UUID.randomUUID().toString()

    /**
     * Returns the cached result of [shape] with [args], or runs [load] and stores what it returns. Reads inside a transaction are
     * never cached: they may see rows that are not committed yet.
     */
    internal fun <R : Any> read(
        spec: QueryCacheSpec?,
        shape: () -> String,
        args: Array<Any?>,
        inTransaction: Boolean,
        encode: (R) -> ByteArray,
        decode: (ByteArray) -> R,
        load: () -> R,
    ): R {
        if (inTransaction || (spec == null && !options.alwaysEnabled)) return load()
        val key = try {
            keyOf(spec, shape(), args)
        } catch (e: Exception) {
            if (e !is UncacheableValue && !options.ignoreErrors) throw e
            return load()
        }
        val hit: R? = try {
            options.store.get(key)?.let(decode)
        } catch (e: Exception) {
            if (!options.ignoreErrors) throw e
            null
        }
        if (hit != null) return hit
        val value = load()
        try {
            options.store.set(key, encode(value), ttlOf(spec))
        } catch (e: UncacheableValue) {
            // a value of a type the cache cannot hold is simply not stored
        } catch (e: Exception) {
            if (!options.ignoreErrors) throw e
        }
        return value
    }

    /** The key covers the connection's token, the query's id token (when it has one), the query shape and its arguments. */
    private fun keyOf(spec: QueryCacheSpec?, shape: String, args: Array<Any?>): String {
        val generation = generation(generationKey)
        val idGeneration = spec?.id?.takeIf { it.isNotEmpty() }?.let { generation(idKey(it)) } ?: ""
        val material = Wire.encode { out ->
            Wire.write(out, generation)
            Wire.write(out, idGeneration)
            Wire.write(out, shape)
            Wire.write(out, args.size)
            args.forEach { Wire.write(out, it) }
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(material)
        return "$root:q:" + digest.joinToString("") { "%02x".format(it) }
    }

    private fun ttlOf(spec: QueryCacheSpec?): Duration? = when {
        spec == null || spec.seconds < 0 -> options.duration
        spec.seconds == 0L -> null
        else -> Duration.ofSeconds(spec.seconds)
    }
}

/** Writes through a repository: the connection's datastore, with the query cache of the connection dropped after each write. */
internal class CachingWrites(private val inner: Datastore, private val cache: QueryResultCache) : Datastore by inner {
    override fun <T : Any> insert(meta: EntityMeta<T>, entity: T): T = inner.insert(meta, entity).also { cache.invalidate() }
    override fun <T : Any> insertAll(meta: EntityMeta<T>, entities: List<T>): List<T> = inner.insertAll(meta, entities).also { cache.invalidate() }
    override fun <T : Any> upsert(meta: EntityMeta<T>, entity: T): T = inner.upsert(meta, entity).also { cache.invalidate() }
    override fun <T : Any> update(meta: EntityMeta<T>, entity: T): T = inner.update(meta, entity).also { cache.invalidate() }
    override fun delete(meta: EntityMeta<*>, query: Query, args: Array<Any?>): Long = inner.delete(meta, query, args).also { cache.invalidate() }
    override fun updateWhere(meta: EntityMeta<*>, query: Query, args: Array<Any?>, set: List<Assignment>): Long = inner.updateWhere(meta, query, args, set).also { cache.invalidate() }
    override fun nativeUpdate(sql: String, args: Array<Any?>): Long = inner.nativeUpdate(sql, args).also { cache.invalidate() }
}

/** A value the cache cannot hold (an unsupported type). Such a read is simply not cached. */
internal class UncacheableValue(message: String) : RuntimeException(message)

/**
 * A query's identity that is the same on every instance: the entity, its column layout, the conditions, the order and the paging.
 * Cached rows are stored by column position, so the layout is part of the identity: a field moved to another place (for example into a
 * `@MappedSuperclass`) must miss the cache rather than decode the old values into the new fields.
 */
internal fun shapeOf(meta: EntityMeta<*>, q: Query): String =
    "${meta.type.qualifiedName}|${layoutOf(meta)}|${conditionShape(q.where)}|" +
        q.order.joinToString(",") { it.property + if (it.desc) " desc" else "" } + "|${q.limit}|${q.offset}"

/** The columns in position order, with the name, property and type each one holds. */
internal fun layoutOf(meta: EntityMeta<*>): String =
    meta.columns.joinToString(";") { "${it.name}:${it.property}:${it.type}" }

/** The identity of a whole-table, by-id or count read that has no query: the entity, its column layout and the read. */
internal fun builtInShape(meta: EntityMeta<*>, read: String): String = "${meta.type.qualifiedName}|${layoutOf(meta)}|$read"

private fun conditionShape(c: Condition?): String = when (c) {
    null -> "-"
    is Cmp -> "cmp(${c.property},${c.op.name},${c.arg})"
    is And -> c.parts.joinToString(",", "and(", ")") { conditionShape(it) }
    is Or -> c.parts.joinToString(",", "or(", ")") { conditionShape(it) }
    is Not -> "not(${conditionShape(c.inner)})"
    is Match -> "match(${c.relation},${conditionShape(c.inner)})"
}

/** Encodes and decodes cached values. Every value carries a type tag, so a round trip gives back the same type. */
internal object Wire {
    private const val T_NULL = 0
    private const val T_STRING = 1
    private const val T_INT = 2
    private const val T_LONG = 3
    private const val T_SHORT = 4
    private const val T_BOOL = 5
    private const val T_DOUBLE = 6
    private const val T_FLOAT = 7
    private const val T_DECIMAL = 8
    private const val T_UUID = 9
    private const val T_INSTANT = 10
    private const val T_DATE = 11
    private const val T_DATETIME = 12
    private const val T_BYTES = 13
    private const val T_ENUM = 14

    fun encode(body: (DataOutputStream) -> Unit): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use(body)
        return bytes.toByteArray()
    }

    fun write(out: DataOutputStream, v: Any?) {
        when (v) {
            null -> out.writeByte(T_NULL)
            is String -> { out.writeByte(T_STRING); bytes(out, v.toByteArray(Charsets.UTF_8)) }
            is Int -> { out.writeByte(T_INT); out.writeInt(v) }
            is Long -> { out.writeByte(T_LONG); out.writeLong(v) }
            is Short -> { out.writeByte(T_SHORT); out.writeShort(v.toInt()) }
            is Boolean -> { out.writeByte(T_BOOL); out.writeBoolean(v) }
            is Double -> { out.writeByte(T_DOUBLE); out.writeDouble(v) }
            is Float -> { out.writeByte(T_FLOAT); out.writeFloat(v) }
            is BigDecimal -> { out.writeByte(T_DECIMAL); bytes(out, v.unscaledValue().toByteArray()); out.writeInt(v.scale()) }
            is UUID -> { out.writeByte(T_UUID); out.writeLong(v.mostSignificantBits); out.writeLong(v.leastSignificantBits) }
            is Instant -> { out.writeByte(T_INSTANT); out.writeLong(v.epochSecond); out.writeInt(v.nano) }
            is LocalDate -> { out.writeByte(T_DATE); out.writeLong(v.toEpochDay()) }
            is LocalDateTime -> { out.writeByte(T_DATETIME); out.writeLong(v.toLocalDate().toEpochDay()); out.writeLong(v.toLocalTime().toNanoOfDay()) }
            is ByteArray -> { out.writeByte(T_BYTES); bytes(out, v) }
            is Enum<*> -> { out.writeByte(T_ENUM); bytes(out, v.declaringJavaClass.name.toByteArray()); bytes(out, v.name.toByteArray()) }
            else -> throw UncacheableValue("${v::class.qualifiedName} cannot be held in the query cache")
        }
    }

    fun read(input: DataInputStream): Any? = when (val tag = input.readByte().toInt()) {
        T_NULL -> null
        T_STRING -> String(bytes(input), Charsets.UTF_8)
        T_INT -> input.readInt()
        T_LONG -> input.readLong()
        T_SHORT -> input.readShort()
        T_BOOL -> input.readBoolean()
        T_DOUBLE -> input.readDouble()
        T_FLOAT -> input.readFloat()
        T_DECIMAL -> BigDecimal(BigInteger(bytes(input)), input.readInt())
        T_UUID -> UUID(input.readLong(), input.readLong())
        T_INSTANT -> Instant.ofEpochSecond(input.readLong(), input.readInt().toLong())
        T_DATE -> LocalDate.ofEpochDay(input.readLong())
        T_DATETIME -> LocalDateTime.of(LocalDate.ofEpochDay(input.readLong()), LocalTime.ofNanoOfDay(input.readLong()))
        T_BYTES -> bytes(input)
        else -> throw IllegalStateException("unknown cache value tag $tag")
    }

    private fun bytes(out: DataOutputStream, b: ByteArray) { out.writeInt(b.size); out.write(b) }
    private fun bytes(input: DataInputStream): ByteArray = ByteArray(input.readInt()).also { input.readFully(it) }
}

internal fun encodeLong(v: Long): ByteArray = Wire.encode { it.writeLong(v) }
internal fun decodeLong(b: ByteArray): Long = DataInputStream(ByteArrayInputStream(b)).readLong()

/** Rows are cached as their column values, in column order, and rebuilt with the entity's own [EntityMeta.read]. */
internal fun <T : Any> encodeRows(meta: EntityMeta<T>, rows: List<T>): ByteArray = Wire.encode { out ->
    out.writeInt(rows.size)
    for (row in rows) {
        val capture = RowCapture(meta.columns.size)
        meta.write(row, capture)
        capture.values.forEach { Wire.write(out, it) }
    }
}

internal fun <T : Any> decodeRows(meta: EntityMeta<T>, bytes: ByteArray): List<T> {
    val input = DataInputStream(ByteArrayInputStream(bytes))
    return List(input.readInt()) { meta.read(RowValues(Array(meta.columns.size) { Wire.read(input) })) }
}

/** A cursor page is cached with the cursor it was read with, so a cached page and its next cursor always agree. */
internal fun <T : Any> encodeCursorPage(meta: EntityMeta<T>, page: io.kest.core.CursorPage<T>): ByteArray {
    val next = page.nextCursor?.toByteArray(Charsets.UTF_8)
    val rows = encodeRows(meta, page.items)
    return Wire.encode { out ->
        out.writeInt(next?.size ?: -1)
        if (next != null) out.write(next)
        out.writeInt(rows.size)
        out.write(rows)
    }
}

internal fun <T : Any> decodeCursorPage(meta: EntityMeta<T>, bytes: ByteArray, size: Int): io.kest.core.CursorPage<T> {
    val input = DataInputStream(ByteArrayInputStream(bytes))
    val nextSize = input.readInt()
    val next = if (nextSize < 0) null else ByteArray(nextSize).also { input.readFully(it) }.toString(Charsets.UTF_8)
    val rows = ByteArray(input.readInt()).also { input.readFully(it) }
    return io.kest.core.CursorPage(decodeRows(meta, rows), size, next)
}

private class RowCapture(size: Int) : RowWriter {
    val values = arrayOfNulls<Any>(size)
    override fun setNull(i: Int) { values[i] = null }
    override fun string(i: Int, v: String) { values[i] = v }
    override fun int(i: Int, v: Int) { values[i] = v }
    override fun long(i: Int, v: Long) { values[i] = v }
    override fun short(i: Int, v: Short) { values[i] = v }
    override fun bool(i: Int, v: Boolean) { values[i] = v }
    override fun double(i: Int, v: Double) { values[i] = v }
    override fun float(i: Int, v: Float) { values[i] = v }
    override fun decimal(i: Int, v: BigDecimal) { values[i] = v }
    override fun uuid(i: Int, v: UUID) { values[i] = v }
    override fun instant(i: Int, v: Instant) { values[i] = v }
    override fun localDate(i: Int, v: LocalDate) { values[i] = v }
    override fun localDateTime(i: Int, v: LocalDateTime) { values[i] = v }
    override fun bytes(i: Int, v: ByteArray) { values[i] = v }
}

private class RowValues(private val values: Array<Any?>) : RowReader {
    override fun isNull(i: Int) = values[i] == null
    override fun string(i: Int) = values[i] as String
    override fun int(i: Int) = values[i] as Int
    override fun long(i: Int) = values[i] as Long
    override fun short(i: Int) = values[i] as Short
    override fun bool(i: Int) = values[i] as Boolean
    override fun double(i: Int) = values[i] as Double
    override fun float(i: Int) = values[i] as Float
    override fun decimal(i: Int) = values[i] as BigDecimal
    override fun uuid(i: Int) = values[i] as UUID
    override fun instant(i: Int) = values[i] as Instant
    override fun localDate(i: Int) = values[i] as LocalDate
    override fun localDateTime(i: Int) = values[i] as LocalDateTime
    override fun bytes(i: Int) = values[i] as ByteArray
}
