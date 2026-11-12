package io.kest.orm.sql

import io.kest.orm.ColumnMeta
import io.kest.orm.ColumnType
import io.kest.orm.EntityMeta
import io.kest.orm.IdStrategy
import java.sql.Connection

/** A column as the database reports it. */
class DbColumn(val name: String, val typeName: String, val size: Int, val scale: Int, val nullable: Boolean, val default: String?, val autoIncrement: Boolean) {
    /** The type as DDL text, e.g. `varchar(255)`, `numeric(38,10)`, `int4`: what a rollback needs to put the column back. */
    val ddlType: String get() = when (typeName.lowercase()) {
        "varchar", "char", "bpchar", "character varying" -> "$typeName($size)"
        "numeric", "decimal" -> "$typeName($size,$scale)"
        else -> typeName
    }
    /** A canonical form for comparing with what the entity wants, see [TypeNorm]. */
    val normalized: String get() = TypeNorm.normalize(typeName, size, scale)
}
class DbIndex(val name: String, val columns: List<String>, val unique: Boolean)
class DbTable(val name: String, val columns: List<DbColumn>, val primaryKey: List<String>, val indexes: List<DbIndex>) {
    fun column(name: String) = columns.firstOrNull { it.name.equals(name, ignoreCase = true) }
}

/** Reads the current schema through JDBC metadata, so it works the same on PostgreSQL and MySQL. */
object Introspector {
    /** The table, or null when it does not exist. */
    fun table(c: Connection, name: String): DbTable? {
        val md = c.metaData
        val catalog = runCatching { c.catalog }.getOrNull(); val schema = runCatching { c.schema }.getOrNull()
        val cols = ArrayList<DbColumn>()
        md.getColumns(catalog, schema, name, null).use { rs ->
            while (rs.next()) {
                if (!rs.getString("TABLE_NAME").equals(name, ignoreCase = true)) continue
                val auto = runCatching { rs.getString("IS_AUTOINCREMENT") == "YES" }.getOrDefault(false)
                cols += DbColumn(rs.getString("COLUMN_NAME"), rs.getString("TYPE_NAME"), rs.getInt("COLUMN_SIZE"), rs.getInt("DECIMAL_DIGITS"),
                    rs.getInt("NULLABLE") != java.sql.DatabaseMetaData.columnNoNulls, rs.getString("COLUMN_DEF"), auto)
            }
        }
        if (cols.isEmpty()) return null
        val pk = ArrayList<Pair<Int, String>>()
        md.getPrimaryKeys(catalog, schema, name).use { rs -> while (rs.next()) pk += rs.getInt("KEY_SEQ") to rs.getString("COLUMN_NAME") }
        val pkNames = pk.sortedBy { it.first }.map { it.second }
        val byIndex = LinkedHashMap<String, Triple<Boolean, ArrayList<Pair<Int, String>>, Boolean>>()
        md.getIndexInfo(catalog, schema, name, false, false).use { rs ->
            while (rs.next()) {
                val idx = rs.getString("INDEX_NAME") ?: continue
                val col = rs.getString("COLUMN_NAME") ?: continue
                byIndex.getOrPut(idx) { Triple(!rs.getBoolean("NON_UNIQUE"), ArrayList(), false) }.second += rs.getInt("ORDINAL_POSITION") to col
            }
        }
        val indexes = byIndex.map { (n, t) -> DbIndex(n, t.second.sortedBy { it.first }.map { it.second }, t.first) }
            .filter { idx -> !(idx.unique && idx.columns.map(String::lowercase) == pkNames.map(String::lowercase)) }      // the primary key's own index
        return DbTable(name, cols, pkNames, indexes)
    }

    /** Names of every table in the current schema (case as stored). */
    fun tables(c: Connection): Set<String> {
        val out = LinkedHashSet<String>()
        c.metaData.getTables(runCatching { c.catalog }.getOrNull(), runCatching { c.schema }.getOrNull(), "%", arrayOf("TABLE")).use { rs -> while (rs.next()) out += rs.getString("TABLE_NAME") }
        return out
    }
}

/** Reduces PostgreSQL's and MySQL's many names for a type to one vocabulary, so `int4` and `INT` compare equal. */
object TypeNorm {
    fun normalize(rawName: String, size: Int? = null, scale: Int? = null): String {
        val m = Regex("^\\s*([a-zA-Z ]+?)\\s*(?:\\(\\s*(\\d+)\\s*(?:,\\s*(\\d+))?\\s*\\))?\\s*$").matchEntire(rawName)
        val base = (m?.groupValues?.get(1) ?: rawName).lowercase().replace(Regex("\\s+"), " ")
        val sz = m?.groupValues?.get(2)?.takeIf { it.isNotEmpty() }?.toInt() ?: size
        val sc = m?.groupValues?.get(3)?.takeIf { it.isNotEmpty() }?.toInt() ?: scale
        return when (base) {
            "int", "int4", "integer", "serial" -> "integer"
            "bigint", "int8", "bigserial" -> "bigint"
            "smallint", "int2" -> "smallint"
            "bool", "boolean", "bit", "tinyint" -> "boolean"
            "double", "double precision", "float8" -> "double"
            "float", "real", "float4" -> "float"
            "numeric", "decimal" -> if (sz != null && sz > 0) "decimal($sz,${sc ?: 0})" else "decimal"
            "varchar", "character varying" -> if (sz != null && sz > 0 && sz < Int.MAX_VALUE / 2) "varchar($sz)" else "text"
            "char", "bpchar", "character" -> "char(${sz ?: 1})"
            "text", "mediumtext", "longtext", "tinytext", "clob" -> "text"
            "uuid" -> "uuid"
            "timestamptz", "timestamp with time zone" -> "timestamptz"
            "timestamp", "timestamp without time zone", "datetime", "datetime2" -> "timestamp"
            "date" -> "date"
            "bytea", "longblob", "blob", "mediumblob", "varbinary", "binary" -> "bytes"
            else -> base
        }
    }

    /** The wanted column's type in the same vocabulary. */
    fun wanted(dialect: SqlDialect, c: ColumnMeta): String = normalize(dialect.columnType(c))

    /** True when two defaults mean the same: after [normalizeDefault], or equal as numbers (`0` and MySQL's `0.00`). */
    fun sameDefault(a: String?, b: String?): Boolean {
        val x = normalizeDefault(a); val y = normalizeDefault(b)
        if (x == y) return true
        val nx = x.toBigDecimalOrNull(); val ny = y.toBigDecimalOrNull()
        return nx != null && ny != null && nx.compareTo(ny) == 0
    }

    /** Defaults compared without casts, quotes and parentheses: `'draft'::text` equals `'draft'`. */
    fun normalizeDefault(d: String?): String {
        var s = (d ?: return "").trim()
        s = s.replace(Regex("::[a-zA-Z_ ]+(\\([\\d, ]*\\))?"), "")
        while (s.length >= 2 && s.first() == '(' && s.last() == ')') s = s.substring(1, s.length - 1).trim()
        if (s.length >= 2 && s.first() == '\'' && s.last() == '\'') s = s.substring(1, s.length - 1)
        return s.lowercase().replace("current_timestamp()", "current_timestamp").replace("now()", "current_timestamp")
    }
}

// ---------------------------------------------------------------- the changes between code and database

/** One step of a migration. [up] and [down] render to SQL for a dialect. */
sealed class SchemaChange {
    abstract fun up(d: SqlDialect): List<String>
    abstract fun down(d: SqlDialect): List<String>
    abstract val description: String

    class CreateTable(val meta: EntityMeta<*>) : SchemaChange() {
        override val description get() = "create table ${meta.name}"
        override fun up(d: SqlDialect) = SchemaDdl.createTable(d, meta)
        override fun down(d: SqlDialect) = listOf("DROP TABLE ${d.quote(meta.name)}")
    }
    class DropTable(val table: DbTable) : SchemaChange() {
        override val description get() = "drop table ${table.name}"
        override fun up(d: SqlDialect) = listOf("DROP TABLE ${d.quote(table.name)}")
        override fun down(d: SqlDialect): List<String> = listOf(
            "CREATE TABLE ${d.quote(table.name)} (" + table.columns.joinToString(", ") { c -> "${d.quote(c.name)} ${c.ddlType}${if (c.nullable) "" else " NOT NULL"}" } +
                (if (table.primaryKey.isEmpty()) "" else ", PRIMARY KEY (${table.primaryKey.joinToString { d.quote(it) }})") + ")"
        ) + table.indexes.map { i -> "CREATE ${if (i.unique) "UNIQUE " else ""}INDEX ${d.quote(i.name)} ON ${d.quote(table.name)} (${i.columns.joinToString { d.quote(it) }})" }
    }
    class AddColumn(val table: String, val column: ColumnMeta) : SchemaChange() {
        override val description get() = "add column $table.${column.name}"
        override fun up(d: SqlDialect) = SchemaDdl.addColumn(d, table, column)
        override fun down(d: SqlDialect) = listOf("ALTER TABLE ${d.quote(table)} DROP COLUMN ${d.quote(column.name)}")
    }
    class DropColumn(val table: String, val column: DbColumn) : SchemaChange() {
        override val description get() = "drop column $table.${column.name}"
        override fun up(d: SqlDialect) = listOf("ALTER TABLE ${d.quote(table)} DROP COLUMN ${d.quote(column.name)}")
        override fun down(d: SqlDialect) = listOf("ALTER TABLE ${d.quote(table)} ADD COLUMN ${d.quote(column.name)} ${column.ddlType}${if (column.nullable) "" else " NOT NULL"}")
    }
    /** [to] is the wanted column, [from] what the database has; [what] says which aspects differ. */
    class AlterColumn(val table: String, val from: DbColumn, val to: ColumnMeta, val what: Set<ColumnChange>) : SchemaChange() {
        override val description get() = "alter column $table.${to.name} (${what.joinToString { it.name.lowercase() }})"
        override fun up(d: SqlDialect) = d.alterColumn(table, to.name, to, what)
        override fun down(d: SqlDialect) = d.restoreColumn(table, from, what)
    }
    class CreateIndex(val table: String, val name: String, val columns: List<String>, val unique: Boolean) : SchemaChange() {
        override val description get() = "create ${if (unique) "unique " else ""}index $name on $table"
        override fun up(d: SqlDialect) = listOf("CREATE ${if (unique) "UNIQUE " else ""}INDEX ${d.quote(name)} ON ${d.quote(table)} (${columns.joinToString { d.quote(it) }})")
        override fun down(d: SqlDialect) = d.dropIndex(table, name, unique)
    }
    class DropIndex(val table: String, val index: DbIndex) : SchemaChange() {
        override val description get() = "drop ${if (index.unique) "unique " else ""}index ${index.name} on $table"
        override fun up(d: SqlDialect) = d.dropIndex(table, index.name, index.unique)
        override fun down(d: SqlDialect) = listOf("CREATE ${if (index.unique) "UNIQUE " else ""}INDEX ${d.quote(index.name)} ON ${d.quote(table)} (${index.columns.joinToString { d.quote(it) }})")
    }
}

enum class ColumnChange { TYPE, NULLABLE, DEFAULT }

/** DDL text that is the same on every dialect, built from dialect pieces. */
object SchemaDdl {
    fun columnSql(d: SqlDialect, m: EntityMeta<*>, c: ColumnMeta) = "${d.quote(c.name)} ${d.columnDefinition(c, m.idStrategy == IdStrategy.IDENTITY && c.id)}"

    /** `CREATE TABLE`, then comments and indexes. Unique single columns are inline constraints (what `@Unique` always did). */
    fun createTable(d: SqlDialect, m: EntityMeta<*>): List<String> {
        val cols = m.columns.joinToString(", ") { c -> columnSql(d, m, c) + if (c.unique && !c.id) " UNIQUE" else "" }
        val out = arrayListOf("CREATE TABLE ${d.quote(m.name)} ($cols, PRIMARY KEY (${d.quote(m.idColumn.name)}))")
        m.columns.filter { it.comment.isNotEmpty() }.forEach { out += d.commentStatements(m.name, it) }
        for (i in m.indexes) out += "CREATE ${if (i.unique) "UNIQUE " else ""}INDEX ${d.quote(i.name)} ON ${d.quote(m.name)} (${i.properties.joinToString { p -> d.quote(m.column(p).name) }})"
        return out
    }

    fun addColumn(d: SqlDialect, table: String, c: ColumnMeta): List<String> =
        listOf("ALTER TABLE ${d.quote(table)} ADD COLUMN ${d.quote(c.name)} ${d.columnDefinition(c, false)}${if (c.unique) " UNIQUE" else ""}") + (if (c.comment.isEmpty()) emptyList() else d.commentStatements(table, c))
}

/**
 * The differences between the entities in code and the tables in the database, as [SchemaChange]s. Only tables of the given entities are looked at:
 * a table the code does not know is left alone unless [dropUnknown] (then it is listed for the tables passed in [known]).
 */
object SchemaDiff {
    fun diff(c: Connection, d: SqlDialect, entities: List<EntityMeta<*>>): List<SchemaChange> {
        val out = ArrayList<SchemaChange>()
        for (m in entities) {
            val db = Introspector.table(c, m.name)
            if (db == null) { out += SchemaChange.CreateTable(m); continue }
            val seen = HashSet<String>()
            for (col in m.columns) {
                val have = db.column(col.name)
                if (have == null) { out += SchemaChange.AddColumn(m.name, col); continue }
                seen += have.name.lowercase()
                val what = LinkedHashSet<ColumnChange>()
                if (!col.id && TypeNorm.wanted(d, col) != have.normalized) what += ColumnChange.TYPE
                if (!col.id && col.nullable != have.nullable) what += ColumnChange.NULLABLE
                val identity = m.idStrategy == IdStrategy.IDENTITY && col.id
                if (!identity && !have.autoIncrement && !col.id && !TypeNorm.sameDefault(col.default, have.default)) what += ColumnChange.DEFAULT
                if (what.isNotEmpty()) out += SchemaChange.AlterColumn(m.name, have, col, what)
            }
            for (have in db.columns) if (have.name.lowercase() !in seen) out += SchemaChange.DropColumn(m.name, have)

            // Uniques and indexes are compared by what they cover, not by name (the database names inline UNIQUEs itself).
            fun key(unique: Boolean, cols: List<String>) = (if (unique) "u:" else "i:") + cols.joinToString(",") { it.lowercase() }
            val wanted = LinkedHashMap<String, Triple<String, List<String>, Boolean>>()
            for (col in m.columns) if (col.unique && !col.id) wanted[key(true, listOf(col.name))] = Triple("uq_${m.name}_${col.name}", listOf(col.name), true)
            for (i in m.indexes) { val cols = i.properties.map { m.column(it).name }; wanted[key(i.unique, cols)] = Triple(i.name, cols, i.unique) }
            val have = db.indexes.associateBy { key(it.unique, it.columns) }
            for ((k, w) in wanted) if (k !in have) {
                // a unique index also serves as a plain index
                if (!w.third && have.containsKey(key(true, w.second))) continue
                if (w.third) out += SchemaChange.CreateIndex(m.name, w.first, w.second, true) else out += SchemaChange.CreateIndex(m.name, w.first, w.second, false)
            }
            for ((k, idx) in have) if (k !in wanted && !(idx.unique.not() && wanted.containsKey(key(true, idx.columns)))) out += SchemaChange.DropIndex(m.name, idx)
        }
        return out
    }
}
