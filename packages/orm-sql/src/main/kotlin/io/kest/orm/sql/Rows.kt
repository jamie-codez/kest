package io.kest.orm.sql

import io.kest.orm.ColumnType
import io.kest.orm.RowReader
import io.kest.orm.RowWriter
import java.math.BigDecimal
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

/** Reads a result row for a generated mapper. [map] (column position -> result column, 1-based) is only set for native queries. */
internal class JdbcReader(private val rs: ResultSet, private val dialect: SqlDialect, private val map: IntArray? = null) : RowReader {
    private fun c(i: Int) = if (map == null) i + 1 else map[i]
    override fun isNull(i: Int) = rs.getObject(c(i)) == null
    override fun string(i: Int): String = rs.getString(c(i))
    override fun int(i: Int) = rs.getInt(c(i))
    override fun long(i: Int) = rs.getLong(c(i))
    override fun short(i: Int) = rs.getShort(c(i))
    override fun bool(i: Int) = rs.getBoolean(c(i))
    override fun double(i: Int) = rs.getDouble(c(i))
    override fun float(i: Int) = rs.getFloat(c(i))
    override fun decimal(i: Int): BigDecimal = rs.getBigDecimal(c(i))
    override fun uuid(i: Int): UUID = dialect.getUuid(rs, c(i))
    override fun instant(i: Int): Instant = dialect.getInstant(rs, c(i))
    override fun localDate(i: Int): LocalDate = rs.getObject(c(i), LocalDate::class.java)
    override fun localDateTime(i: Int): LocalDateTime = rs.getObject(c(i), LocalDateTime::class.java)
    override fun bytes(i: Int): ByteArray = rs.getBytes(c(i))
}

/** Binds an entity's columns to statement parameters. [positions] maps column position to parameter index (0 = not bound). */
internal class JdbcWriter(private val ps: PreparedStatement, private val dialect: SqlDialect, private val positions: IntArray) : RowWriter {
    private val types = arrayOfNulls<ColumnType>(positions.size)
    fun withTypes(t: List<ColumnType>) = apply { t.forEachIndexed { i, ty -> types[i] = ty } }

    private inline fun at(i: Int, bind: (Int) -> Unit) { val p = positions[i]; if (p > 0) bind(p) }
    override fun setNull(i: Int) = at(i) { ps.setNull(it, dialect.nullType(types[i] ?: ColumnType.STRING)) }
    override fun string(i: Int, v: String) = at(i) { ps.setString(it, v) }
    override fun int(i: Int, v: Int) = at(i) { ps.setInt(it, v) }
    override fun long(i: Int, v: Long) = at(i) { ps.setLong(it, v) }
    override fun short(i: Int, v: Short) = at(i) { ps.setShort(it, v) }
    override fun bool(i: Int, v: Boolean) = at(i) { ps.setBoolean(it, v) }
    override fun double(i: Int, v: Double) = at(i) { ps.setDouble(it, v) }
    override fun float(i: Int, v: Float) = at(i) { ps.setFloat(it, v) }
    override fun decimal(i: Int, v: BigDecimal) = at(i) { ps.setBigDecimal(it, v) }
    override fun uuid(i: Int, v: UUID) = at(i) { dialect.setUuid(ps, it, v) }
    override fun instant(i: Int, v: Instant) = at(i) { dialect.setInstant(ps, it, v) }
    override fun localDate(i: Int, v: LocalDate) = at(i) { ps.setObject(it, v) }
    override fun localDateTime(i: Int, v: LocalDateTime) = at(i) { ps.setObject(it, v) }
    override fun bytes(i: Int, v: ByteArray) = at(i) { ps.setBytes(it, v) }
}

/** Binds a query argument (any Kotlin value) according to the column type it is compared with. */
internal fun bindValue(ps: PreparedStatement, i: Int, type: ColumnType, value: Any?, dialect: SqlDialect) {
    if (value == null) { ps.setNull(i, dialect.nullType(type)); return }
    when (type) {
        ColumnType.STRING, ColumnType.ENUM -> ps.setString(i, if (value is Enum<*>) value.name else value.toString())
        ColumnType.INT -> ps.setInt(i, (value as Number).toInt())
        ColumnType.LONG -> ps.setLong(i, (value as Number).toLong())
        ColumnType.SHORT -> ps.setShort(i, (value as Number).toShort())
        ColumnType.BOOLEAN -> ps.setBoolean(i, value as Boolean)
        ColumnType.DOUBLE -> ps.setDouble(i, (value as Number).toDouble())
        ColumnType.FLOAT -> ps.setFloat(i, (value as Number).toFloat())
        ColumnType.DECIMAL -> ps.setBigDecimal(i, if (value is BigDecimal) value else BigDecimal(value.toString()))
        ColumnType.UUID -> dialect.setUuid(ps, i, if (value is UUID) value else UUID.fromString(value.toString()))
        ColumnType.INSTANT -> dialect.setInstant(ps, i, value as Instant)
        ColumnType.LOCAL_DATE, ColumnType.LOCAL_DATE_TIME -> ps.setObject(i, value)
        ColumnType.BYTES -> ps.setBytes(i, value as ByteArray)
    }
}

/** For hand-written SQL, where there is no column to take the type from. */
internal fun bindAny(ps: PreparedStatement, i: Int, value: Any?, dialect: SqlDialect) = when (value) {
    null -> ps.setNull(i, Types.NULL)
    is Enum<*> -> ps.setString(i, value.name)
    is UUID -> dialect.setUuid(ps, i, value)
    is Instant -> dialect.setInstant(ps, i, value)
    else -> ps.setObject(i, value)
}
