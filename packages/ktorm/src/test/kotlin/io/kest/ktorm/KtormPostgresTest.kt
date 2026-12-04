package io.kest.ktorm

import io.kest.orm.migrations.Migration
import io.kest.orm.migrations.MigrationException
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.ktorm.database.Database
import org.ktorm.dsl.*
import org.ktorm.schema.Table
import org.ktorm.schema.int
import org.ktorm.schema.varchar
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

// Pagination and migrations on PostgreSQL, from the tools/test-infra.sh container. Skips itself when PostgreSQL is not listening on localhost:55432.

object Catalog : Table<Nothing>("docs_catalog") {
    val id = int("id").primaryKey()
    val title = varchar("title")
}

class KtormPostgresTest {
    private val admin = "jdbc:postgresql://localhost:55432/kest"

    private fun reachable() = try { Socket().use { it.connect(InetSocketAddress("localhost", 55432), 300) }; true } catch (_: Exception) { false }

    /** A database of its own, so the migration history of one test cannot leak into another. */
    private fun freshDatabase(): String {
        val name = "kest_ktorm_" + System.nanoTime()
        Database.connect(admin, user = "kest", password = "kest").useConnection { c -> c.createStatement().use { it.execute("create database $name") } }
        return "jdbc:postgresql://localhost:55432/$name"
    }

    @Test fun `pagination works once the PostgreSQL support is on the classpath, and the total ignores the page`() {
        assumeTrue(reachable(), "PostgreSQL is not running on localhost:55432 (tools/test-infra.sh up db)")
        val app = io.kest.core.Kest.create<KtormDocsModule> { import(KtormModule.register { url = freshDatabase(); user = "kest"; password = "kest" }) }
        try {
            val db = app.get(Database::class)
            db.useConnection { c -> c.createStatement().use { st ->
                st.execute("create table docs_catalog (id int primary key, title varchar(100) not null)")
                for (i in 1..5) st.execute("insert into docs_catalog (id, title) values ($i, 'item $i')")
            } }

            // page 2 of 2 items: offset 2, count 2
            val query = db.from(Catalog).select().orderBy(Catalog.id.asc()).limit(2, 2)
            assertEquals(listOf("item 3", "item 4"), query.map { it[Catalog.title] })
            assertEquals(5, query.totalRecordsInAllPages, "the total counts every row, not just the page")
        } finally { app.close() }
    }

    @Test fun `a migration that fails rolls back its own statements on PostgreSQL`() {
        assumeTrue(reachable(), "PostgreSQL is not running on localhost:55432 (tools/test-infra.sh up db)")
        val url = freshDatabase()
        val db = Database.connect(url, user = "kest", password = "kest")
        val first = Migration.sql(1, "create catalog", "create table docs_catalog (id int primary key, title varchar(100));")
        val broken = Migration.sql(2, "broken", "create table docs_broken (id int); select 1 / 0;")
        KtormMigrator(db).migrate(listOf(first))

        assertFailsWith<Exception> { KtormMigrator(db).migrate(listOf(first, broken)) }

        val tables = db.useConnection { c -> c.createStatement().use { st -> st.executeQuery("select count(*) from information_schema.tables where table_name = 'docs_broken'").use { rs -> rs.next(); rs.getLong(1) } } }
        assertEquals(0L, tables, "the CREATE TABLE in the failed migration was rolled back with it")
        assertEquals(listOf(2L), KtormMigrator(db).pending(listOf(first, broken)).map { it.version }, "the failed migration is still pending, not recorded as applied")
    }

    @Test fun `a migration whose text changed is refused on PostgreSQL too`() {
        assumeTrue(reachable(), "PostgreSQL is not running on localhost:55432 (tools/test-infra.sh up db)")
        val db = Database.connect(freshDatabase(), user = "kest", password = "kest")
        KtormMigrator(db).migrate(listOf(Migration.sql(1, "catalog", "create table docs_catalog (id int primary key);")))
        val edited = Migration.sql(1, "catalog", "create table docs_catalog (id int primary key, title text);")
        val error = assertFailsWith<MigrationException> { KtormMigrator(db).migrate(listOf(edited)) }
        assertTrue(error.message!!.contains("changed after it was applied"))
    }
}
