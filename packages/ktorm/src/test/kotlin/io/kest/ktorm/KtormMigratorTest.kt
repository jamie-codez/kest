package io.kest.ktorm

import io.kest.orm.migrations.Migration
import io.kest.orm.migrations.MigrationException
import org.junit.jupiter.api.Test
import org.ktorm.database.Database
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class KtormMigratorTest {
    private fun freshDatabase(name: String): Database =
        Database.connect("jdbc:h2:mem:$name;DB_CLOSE_DELAY=-1", user = "sa", password = "")

    private fun Database.tables(): List<String> = useConnection { c ->
        c.createStatement().use { st -> st.executeQuery("select table_name from information_schema.tables where table_schema = 'PUBLIC' order by table_name").use { rs ->
            generateSequence { if (rs.next()) rs.getString(1) else null }.toList()
        } }
    }

    private val createUsers = Migration.sql(1, "create users", "create table users (id int primary key, name varchar(50));")
    private val addEmail = Migration.sql(2, "add email", "alter table users add column email varchar(100);", down = "alter table users drop column email;")

    @Test fun `applies each migration once, in version order, and records it in the history table`() {
        val db = freshDatabase("ktorm-apply")
        val migrator = KtormMigrator(db)
        assertEquals(listOf(1L, 2L), migrator.pending(listOf(addEmail, createUsers)).map { it.version })

        val first = migrator.migrate(listOf(addEmail, createUsers))
        assertEquals(listOf(1L, 2L), first.applied.map { it.version })
        assertTrue(db.tables().contains("USERS"))

        val second = migrator.migrate(listOf(createUsers, addEmail))
        assertEquals(emptyList(), second.applied, "a second run has nothing to do")
        assertEquals(2, second.alreadyApplied)
        assertEquals(emptyList(), migrator.pending(listOf(createUsers, addEmail)))
    }

    @Test fun `a migration whose text changed after it ran is refused`() {
        val db = freshDatabase("ktorm-checksum")
        KtormMigrator(db).migrate(listOf(createUsers))
        val edited = Migration.sql(1, "create users", "create table users (id int primary key, name varchar(80));")
        val error = assertFailsWith<MigrationException> { KtormMigrator(db).migrate(listOf(edited)) }
        assertTrue(error.message!!.contains("changed after it was applied"), error.message)
    }

    @Test fun `revert undoes the newest migration with its down script`() {
        val db = freshDatabase("ktorm-revert")
        val migrator = KtormMigrator(db)
        migrator.migrate(listOf(createUsers, addEmail))
        assertTrue(addEmail.reversible)

        val undone = migrator.revert(listOf(createUsers, addEmail), steps = 1)
        assertEquals(listOf(2L), undone.map { it.version })
        assertEquals(listOf(2L), migrator.pending(listOf(createUsers, addEmail)).map { it.version }, "the reverted migration is pending again")
    }

    @Test fun `a migration without a down script cannot be reverted`() {
        val db = freshDatabase("ktorm-no-down")
        val migrator = KtormMigrator(db)
        migrator.migrate(listOf(createUsers))
        val error = assertFailsWith<MigrationException> { migrator.revert(listOf(createUsers), steps = 1) }
        assertTrue(error.message!!.contains("has no down script"), error.message)
    }

    @Test fun `two migrations with the same version are refused`() {
        val db = freshDatabase("ktorm-dup")
        val twin = Migration.sql(1, "create other", "create table other (id int);")
        assertFailsWith<MigrationException> { KtormMigrator(db).migrate(listOf(createUsers, twin)) }
    }

    @Test fun `a code migration needs the Orm datastore, so it is refused with a clear message`() {
        val db = freshDatabase("ktorm-code")
        val code = Migration.code(1, "seed") { }
        val error = assertFailsWith<MigrationException> { KtormMigrator(db).migrate(listOf(code)) }
        assertTrue(error.message!!.contains("Write it as SQL to use it with Ktorm"), error.message)
    }
}
