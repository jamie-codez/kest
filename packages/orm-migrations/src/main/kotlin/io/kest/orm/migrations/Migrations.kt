package io.kest.orm.migrations

import io.kest.orm.*
import io.kest.orm.sql.SqlDatastore
import java.security.MessageDigest
import java.time.Instant

/** One row of the history table. */
@Entity("kest_migrations")
data class MigrationRecord(@Id val version: Long, val name: String, val checksum: String, val appliedAt: String)

class MigrationException(message: String) : OrmException(message)

/**
 * Where migrations run: any SQL database that can run statements, read the history table and open a transaction.
 * The Orm datastore ([Migrator]) and Ktorm's `Database` (`KtormMigrator` in the ktorm package) each provide one.
 */
interface MigrationStore {
    /** The database product in lower case: `postgresql`, `mysql`, `h2`... PostgreSQL and MySQL take a lock while migrations run. */
    val dialectName: String

    /** Runs [block] in one transaction. Nested calls join it. Throwing rolls it back. */
    fun <R> transaction(block: () -> R): R

    /** Runs one statement with its arguments. */
    fun execute(sql: String, args: Array<Any?> = emptyArray())

    /** Runs a query whose columns are `version, name, checksum, applied_at`, the history table. */
    fun history(sql: String, args: Array<Any?> = emptyArray()): List<MigrationRecord>

    /** Runs a query that returns one number, or null. */
    fun scalar(sql: String): Long?

    /** The Orm datastore, which code migrations run against. Null for a store that is not an Orm datastore. */
    val datastore: Datastore? get() = null
}

/** A migration: SQL text, or code for anything SQL cannot express. [checksum] guards against editing a migration after it ran. */
class Migration private constructor(
    val version: Long,
    val name: String,
    val checksum: String,
    private val upSql: List<String>?,
    private val downSql: List<String>?,
    private val upCode: ((Datastore) -> Unit)?,
    private val downCode: ((Datastore) -> Unit)?,
) {
    /** True when this migration knows how to undo itself. */
    val reversible: Boolean get() = downSql != null || downCode != null

    internal fun up(store: MigrationStore) {
        if (upSql != null) return upSql.forEach { store.execute(it) }
        val code = upCode ?: throw MigrationException("Migration $version '$name' has no script")
        code(codeStore(store, "run"))
    }

    internal fun down(store: MigrationStore) {
        if (downSql != null) return downSql.forEach { store.execute(it) }
        val code = downCode ?: throw MigrationException("Migration $version '$name' has no down script, so it cannot be reverted")
        code(codeStore(store, "undo"))
    }

    private fun codeStore(store: MigrationStore, verb: String): Datastore =
        store.datastore ?: throw MigrationException("Migration $version '$name' is written in code, so it can only $verb on the Orm datastore. Write it as SQL to use it with Ktorm.")

    companion object {
        /** `Migration.sql(1, "create users", "create table users (...); create index ...;")`. Statements are separated by `;`. */
        @JvmStatic @JvmOverloads fun sql(version: Long, name: String, script: String, down: String? = null) =
            Migration(version, name, sha256(script), statements(script), down?.let { statements(it) }, null, null)

        /** A migration written in code, for the Orm datastore. Give it a [revision] you bump when you change it, since code has no text to hash. */
        @JvmStatic @JvmOverloads fun code(version: Long, name: String, revision: String = "1", down: ((Datastore) -> Unit)? = null, run: (Datastore) -> Unit) =
            Migration(version, name, sha256("code:$name:$revision"), null, null, run, down)

        /**
         * Reads `V<version>__<name>.sql` files (and the matching `U<version>__<name>.sql` that undoes it, when present) from a classpath directory listed in an index file `<dir>/migrations.txt` (one file name per line),
         * e.g. `fromClasspath("db/migration")`. An index is needed because jars cannot be listed portably.
         */
        @JvmStatic fun fromClasspath(dir: String, loader: ClassLoader = Thread.currentThread().contextClassLoader): List<Migration> {
            val index = loader.getResourceAsStream("${dir.trim('/')}/migrations.txt")?.bufferedReader()?.readLines()
                ?: throw MigrationException("No ${dir.trim('/')}/migrations.txt on the classpath listing the migration files")
            return index.map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") && it.startsWith("V") }.map { file ->
                val m = Regex("^V(\\d+)__(.+)\\.sql$").matchEntire(file) ?: throw MigrationException("Migration file '$file' must be named V<number>__<name>.sql")
                val text = loader.getResourceAsStream("${dir.trim('/')}/$file")?.bufferedReader()?.readText() ?: throw MigrationException("Listed migration '$file' was not found")
                val down = loader.getResourceAsStream("${dir.trim('/')}/U${file.substring(1)}")?.bufferedReader()?.readText()
                sql(m.groupValues[1].toLong(), m.groupValues[2].replace('_', ' '), text, down)
            }
        }

        /** Splits a script on `;` outside quotes and `--` comments. */
        internal fun statements(script: String): List<String> {
            val out = ArrayList<String>(); val cur = StringBuilder(); var quote: Char? = null; var i = 0
            while (i < script.length) {
                val c = script[i]
                when {
                    quote != null -> { cur.append(c); if (c == quote) quote = null }
                    c == '\'' || c == '"' || c == '`' -> { quote = c; cur.append(c) }
                    c == '-' && script.startsWith("--", i) -> { while (i < script.length && script[i] != '\n') i++; continue }
                    c == ';' -> { cur.toString().trim().takeIf { it.isNotEmpty() }?.let(out::add); cur.setLength(0) }
                    else -> cur.append(c)
                }
                i++
            }
            cur.toString().trim().takeIf { it.isNotEmpty() }?.let(out::add)
            return out
        }

        private fun sha256(text: String) = MessageDigest.getInstance("SHA-256").digest(text.replace("\r\n", "\n").trim().toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

class MigrationResult(val applied: List<Migration>, val alreadyApplied: Int)

/**
 * Applies migrations over any [MigrationStore]: pending ones in version order, once each, with a history table and a lock on PostgreSQL and MySQL.
 * [Migrator] runs it on the Orm datastore, and `KtormMigrator` (the ktorm package) runs it on a Ktorm `Database`.
 */
open class MigrationRunner(protected val store: MigrationStore) {
    private val log = io.kest.core.Logger("Migrator")

    /**
     * Applies the migrations that have not run yet. Safe to run from every instance at startup: a database-level lock makes the others wait,
     * then they find nothing left to do. A migration whose text changed after it ran, or a gap in history, stops the run with a clear error.
     */
    fun migrate(migrations: List<Migration>): MigrationResult {
        val sorted = migrations.sortedBy { it.version }
        sorted.groupBy { it.version }.filterValues { it.size > 1 }.keys.firstOrNull()?.let { throw MigrationException("Two migrations have version $it") }
        // The history table is created INSIDE the lock: CREATE TABLE IF NOT EXISTS is not safe when instances race to run it.
        return store.transaction {
            withLock {
                store.execute(CREATE_HISTORY)
                run(sorted)
            }
        }
    }

    /** The migrations that have not run yet, in the order they would. Reads only (creates nothing). */
    fun pending(migrations: List<Migration>): List<Migration> {
        val done = runCatching { store.history("select version, name, checksum, applied_at from kest_migrations").map { it.version }.toSet() }.getOrDefault(emptySet())
        return migrations.sortedBy { it.version }.filter { it.version !in done }
    }

    /**
     * Undoes the newest [steps] applied migrations, newest first, each with its own `down` script, like TypeORM `migration:revert`.
     * Stops with an error at a migration that has no down script. Returns the ones undone.
     */
    @JvmOverloads fun revert(migrations: List<Migration>, steps: Int = 1): List<Migration> = store.transaction {
        withLock {
            store.execute(CREATE_HISTORY)
            val history = store.history("select version, name, checksum, applied_at from kest_migrations order by version desc")
            val byVersion = migrations.associateBy { it.version }
            val undone = ArrayList<Migration>()
            for (rec in history.take(steps)) {
                val m = byVersion[rec.version] ?: throw MigrationException("Migration ${rec.version} '${rec.name}' is applied but not in the code, so it cannot be reverted")
                if (!m.reversible) throw MigrationException("Migration ${m.version} '${m.name}' has no down script, so it cannot be reverted")
                log.log("Reverting ${m.version} '${m.name}'")
                m.down(store)
                store.execute("delete from kest_migrations where version = ?", arrayOf(m.version))
                undone += m
            }
            undone
        }
    }

    private fun run(sorted: List<Migration>): MigrationResult {
        val history = store.history("select version, name, checksum, applied_at from kest_migrations order by version").associateBy { it.version }
        for (m in sorted) history[m.version]?.let { if (it.checksum != m.checksum) throw MigrationException("Migration ${m.version} '${m.name}' was changed after it was applied (checksum differs). Add a new migration instead.") }
        val missing = history.keys.filter { v -> sorted.none { it.version == v } }
        if (missing.isNotEmpty()) throw MigrationException("The database has migrations that are not in the code: $missing")
        val applied = ArrayList<Migration>()
        val newest = history.keys.maxOrNull() ?: Long.MIN_VALUE
        for (m in sorted) {
            if (m.version in history) continue
            if (m.version < newest) throw MigrationException("Migration ${m.version} '${m.name}' is older than the newest applied one ($newest); versions must only grow")
            log.log("Applying ${m.version} '${m.name}'")
            m.up(store)
            store.execute("insert into kest_migrations (version, name, checksum, applied_at) values (?, ?, ?, ?)", arrayOf(m.version, m.name, m.checksum, Instant.now().toString()))
            applied += m
        }
        return MigrationResult(applied, history.size)
    }

    /** One migrator at a time per database: PostgreSQL advisory lock (released at commit), MySQL named lock (released at the end). */
    private fun <R> withLock(body: () -> R): R = when (store.dialectName) {
        "postgresql" -> { store.execute("select pg_advisory_xact_lock(727274)"); body() }
        "mysql" -> {
            val got = store.scalar("select get_lock('kest_migrations', 60)")
            if (got != 1L) throw MigrationException("Could not get the migration lock within 60 seconds")
            try { body() } finally { store.scalar("select release_lock('kest_migrations')") }
        }
        else -> body()
    }

    private companion object {
        const val CREATE_HISTORY = "create table if not exists kest_migrations (version bigint primary key, name varchar(255) not null, checksum varchar(64) not null, applied_at varchar(40) not null)"
    }
}

/** The Orm datastore as a migration store. */
internal class OrmMigrationStore(private val store: SqlDatastore) : MigrationStore {
    override val dialectName: String get() = store.dialectName
    override fun <R> transaction(block: () -> R): R = store.transaction(block)
    override fun execute(sql: String, args: Array<Any?>) { store.nativeUpdate(sql, args) }
    override fun history(sql: String, args: Array<Any?>): List<MigrationRecord> = store.nativeQuery(MigrationRecord_Entity, sql, args)
    override fun scalar(sql: String): Long? = store.nativeScalar(sql)
    override val datastore: Datastore get() = store
}

private fun sqlStore(orm: Orm, connection: String): SqlDatastore =
    (orm.connection(connection) as? SqlDatastore) ?: throw MigrationException("Connection '$connection' is not a SQL database")

/**
 * Applies pending migrations in version order, once each. Safe to run from every instance at startup: a database-level lock makes the others wait,
 * then they find nothing left to do. A migration whose text changed after it ran, or a gap in history, stops the run with a clear error.
 * SQL databases only (PostgreSQL, MySQL). Use `KtormMigrator` for a Ktorm database.
 */
class Migrator(orm: Orm, connection: String = Orm.DEFAULT) : MigrationRunner(OrmMigrationStore(sqlStore(orm, connection)))

/** What [MigrationGenerator.generate] wrote. */
class GeneratedMigration(val version: Long, val name: String, val changes: List<String>, val up: java.io.File, val down: java.io.File)

/**
 * Compares the entities in code with the tables in the database and writes the migration that closes the gap, like `typeorm migration:generate`.
 * It writes `V<timestamp>__<name>.sql` (up) and `U<timestamp>__<name>.sql` (down) into a directory and lists them in `migrations.txt`, which
 * [Migration.fromClasspath] reads. Review the files before committing them: a renamed column shows up as a drop plus an add.
 *
 * ```
 * val orm = container.get(Orm::class)                      // after the repositories exist, so their entities are registered
 * val made = MigrationGenerator(orm, "main").generate("add_user_phone", File("src/main/resources/db/migration"))
 * ```
 * Only the tables of the entities the application registered are compared. A table the code does not know is left alone.
 * Ktorm tables are not entities, so they are not compared: write Ktorm migrations as SQL.
 */
class MigrationGenerator(private val orm: Orm, private val connection: String = Orm.DEFAULT) {
    private val store: SqlDatastore = sqlStore(orm, connection)

    /** The differences, as text, without writing anything. */
    fun preview(): List<String> = store.schemaChanges().map { it.description }

    /** Writes the migration, or returns null when the database already matches the code. */
    @JvmOverloads fun generate(name: String, dir: java.io.File, version: Long = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss")).toLong()): GeneratedMigration? {
        val changes = store.schemaChanges()
        if (changes.isEmpty()) return null
        val d = store.sqlDialect
        val safe = name.trim().replace(Regex("[^A-Za-z0-9]+"), "_").trim('_').ifEmpty { "migration" }
        val header = changes.joinToString("\n") { "-- ${it.description}" }
        val up = changes.flatMap { it.up(d) }.joinToString(";\n", postfix = ";\n")
        val down = changes.asReversed().flatMap { it.down(d) }.joinToString(";\n", postfix = ";\n")
        dir.mkdirs()
        val upFile = java.io.File(dir, "V${version}__$safe.sql").also { it.writeText("$header\n$up") }
        val downFile = java.io.File(dir, "U${version}__$safe.sql").also { it.writeText("$header\n$down") }
        val index = java.io.File(dir, "migrations.txt")
        val lines = if (index.isFile) index.readLines().filter { it.isNotBlank() } else emptyList()
        index.writeText((lines + upFile.name + downFile.name).joinToString("\n", postfix = "\n"))
        return GeneratedMigration(version, safe, changes.map { it.description }, upFile, downFile)
    }

    /** Applies the differences straight to the database without a migration file, like TypeORM `schema:sync`. For development only. */
    fun synchronize(): List<String> {
        val changes = store.schemaChanges()
        store.executeDdl(changes.flatMap { it.up(store.sqlDialect) })
        return changes.map { it.description }
    }
}
