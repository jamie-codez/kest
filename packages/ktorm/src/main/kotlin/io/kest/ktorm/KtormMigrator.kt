package io.kest.ktorm

import io.kest.orm.migrations.MigrationRecord
import io.kest.orm.migrations.MigrationRunner
import io.kest.orm.migrations.MigrationStore
import org.ktorm.database.Database

/**
 * Ktorm's [Database] as a migration store. Statements run on the connection of the transaction the migrator opened, so a failed
 * migration rolls back with the rest of its run (on databases with transactional DDL, such as PostgreSQL).
 */
class KtormMigrationStore(private val database: Database) : MigrationStore {
    override val dialectName: String by lazy { database.useConnection { it.metaData.databaseProductName.lowercase() } }

    override fun <R> transaction(block: () -> R): R = database.useTransaction { block() }

    override fun execute(sql: String, args: Array<Any?>) {
        database.useConnection { c -> c.prepareStatement(sql).use { ps -> bind(ps, args); ps.execute() } }
    }

    override fun history(sql: String, args: Array<Any?>): List<MigrationRecord> = database.useConnection { c ->
        c.prepareStatement(sql).use { ps ->
            bind(ps, args)
            ps.executeQuery().use { rs ->
                val rows = ArrayList<MigrationRecord>()
                while (rs.next()) rows += MigrationRecord(rs.getLong("version"), rs.getString("name"), rs.getString("checksum"), rs.getString("applied_at"))
                rows
            }
        }
    }

    override fun scalar(sql: String): Long? = database.useConnection { c ->
        c.createStatement().use { st -> st.executeQuery(sql).use { rs -> if (rs.next()) rs.getObject(1)?.let { (it as Number).toLong() } else null } }
    }

    private fun bind(ps: java.sql.PreparedStatement, args: Array<Any?>) = args.forEachIndexed { i, a -> ps.setObject(i + 1, a) }
}

/**
 * Applies versioned SQL migrations to a Ktorm database: `KtormMigrator(db).migrate(Migration.fromClasspath("db/migration"))`.
 * It is the same runner as the Orm `Migrator`: a history table, checksums, a lock on PostgreSQL and MySQL, and `revert` with `U` scripts.
 * Code migrations are not available here, since they run against the Orm datastore; write them as SQL.
 */
class KtormMigrator(database: Database) : MigrationRunner(KtormMigrationStore(database))
