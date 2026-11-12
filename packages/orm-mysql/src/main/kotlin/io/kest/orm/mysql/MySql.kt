@file:JvmName("MySql")
package io.kest.orm.mysql

import io.kest.orm.ColumnMeta
import io.kest.orm.ColumnType
import io.kest.orm.sql.ColumnChange
import io.kest.orm.sql.DbColumn
import io.kest.orm.Orm
import io.kest.orm.sql.SqlDatastore
import io.kest.orm.sql.SqlDialect
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Types
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID

object MySqlDialect : SqlDialect {
    override val name = "mysql"
    override fun quote(identifier: String) = "`" + identifier.replace("`", "``") + "`"

    // A key or indexed text column cannot be unbounded TEXT in MySQL, so strings are VARCHAR(255) unless a length is given.
    override fun columnType(c: ColumnMeta): String = sizedType(c, { "VARCHAR($it)" }, { p, sc -> "DECIMAL($p,$sc)" }) ?: when (c.type) {
        ColumnType.STRING -> "VARCHAR(255)"
        ColumnType.ENUM -> "VARCHAR(64)"
        ColumnType.INT -> "INT"
        ColumnType.LONG -> "BIGINT"
        ColumnType.SHORT -> "SMALLINT"
        ColumnType.BOOLEAN -> "BOOLEAN"
        ColumnType.DOUBLE -> "DOUBLE"
        ColumnType.FLOAT -> "FLOAT"
        ColumnType.DECIMAL -> "DECIMAL(38,10)"
        ColumnType.UUID -> "CHAR(36)"
        ColumnType.INSTANT, ColumnType.LOCAL_DATE_TIME -> "DATETIME(6)"
        ColumnType.LOCAL_DATE -> "DATE"
        ColumnType.BYTES -> "LONGBLOB"
    }

    override fun identityClause() = " AUTO_INCREMENT"
    override fun nullClause() = " NULL"
    override fun inlineComment(comment: String) = " COMMENT '${comment.replace("'", "''")}'"

    // MySQL changes a column by restating all of it.
    override fun alterColumn(table: String, column: String, to: ColumnMeta, what: Set<ColumnChange>) =
        listOf("ALTER TABLE ${quote(table)} MODIFY COLUMN ${quote(column)} ${columnDefinition(to, false)}")

    override fun restoreColumn(table: String, from: DbColumn, what: Set<ColumnChange>) =
        listOf("ALTER TABLE ${quote(table)} MODIFY COLUMN ${quote(from.name)} ${from.ddlType}${if (from.nullable) " NULL" else " NOT NULL"}${from.default?.let { " DEFAULT $it" } ?: ""}")

    override fun dropIndex(table: String, name: String, unique: Boolean) = listOf("DROP INDEX ${quote(name)} ON ${quote(table)}")

    override fun upsert(table: String, columns: List<String>, idColumn: String, placeholders: List<String>, keepOnUpdate: Set<String>, keepIfNull: Set<String>): String {
        val update = columns.filter { it != idColumn && it !in keepOnUpdate }.ifEmpty { listOf(idColumn) }
        return "INSERT INTO $table (${columns.joinToString(", ")}) VALUES (${placeholders.joinToString(", ")}) " +
            "ON DUPLICATE KEY UPDATE " + update.joinToString(", ") { if (it in keepIfNull) "$it = COALESCE(VALUES($it), $it)" else "$it = VALUES($it)" }
    }

    override fun nullType(type: ColumnType) = when (type) {
        ColumnType.INSTANT, ColumnType.LOCAL_DATE_TIME -> Types.TIMESTAMP
        ColumnType.LOCAL_DATE -> Types.DATE
        ColumnType.BYTES -> Types.BINARY
        ColumnType.INT -> Types.INTEGER
        ColumnType.LONG -> Types.BIGINT
        ColumnType.SHORT -> Types.SMALLINT
        ColumnType.BOOLEAN -> Types.BOOLEAN
        ColumnType.DOUBLE -> Types.DOUBLE
        ColumnType.FLOAT -> Types.REAL
        ColumnType.DECIMAL -> Types.NUMERIC
        else -> Types.VARCHAR
    }

    override fun setUuid(ps: PreparedStatement, i: Int, v: UUID) = ps.setString(i, v.toString())
    override fun getUuid(rs: ResultSet, i: Int): UUID = UUID.fromString(rs.getString(i))
    override fun setInstant(ps: PreparedStatement, i: Int, v: Instant) = ps.setObject(i, LocalDateTime.ofInstant(v, ZoneOffset.UTC))
    override fun getInstant(rs: ResultSet, i: Int): Instant = rs.getObject(i, LocalDateTime::class.java).toInstant(ZoneOffset.UTC)
    override fun isDuplicateKey(e: SQLException) = e.errorCode == 1062
}

/** `mysql("reports", "jdbc:mysql://localhost/reports", user = "ro", password = "secret")` inside `Orm { ... }`. */
@JvmOverloads
fun Orm.Builder.mysql(name: String, url: String, user: String? = null, password: String? = null, poolSize: Int = 10) =
    add(SqlDatastore.create(name, MySqlDialect, url, user, password, poolSize))
