package store.docs

import io.kest.orm.*
import io.kest.orm.postgres.PostgresDialect
import io.kest.orm.sql.SqlDatastore
import java.time.Instant
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import kotlin.test.*
import store.env

// The bulk update, bulk delete and row lock examples for the query builder, run as tests. The connection is named "main" as in the docs.

@Entity("wb_items") data class Item(@Id @Generated val id: String? = null, val category: String, val price: Long, @DeleteDate val deletedAt: Instant? = null)

@Repository("main") interface Items : CrudRepository<Item, String>

class OrmWriteBuilderDocsTest {
    companion object {
        lateinit var orm: Orm
        var up = false
        @BeforeAll @JvmStatic fun connect() {
            up = try {
                orm = Orm {
                    synchronize = true
                    add(SqlDatastore.create("main", PostgresDialect, env("PG_URL", "jdbc:postgresql://localhost:55432/kest"), env("PG_USER", "kest"), env("PG_PASSWORD", "kest")))
                }
                true
            } catch (e: Exception) { println("databases not reachable, skipping: ${e.message}"); false }
        }
    }
    private fun need() = assumeTrue(up, "databases not reachable")

    /** Empties the table and writes the rows every test starts from. */
    private fun seed(): Items {
        val items = Items_Impl(orm)
        orm.connection("main").register(Item_Entity)
        orm.connection("main").delete(Item_Entity, Query.ALL, emptyArray())
        items.saveAll(listOf(Item(category = "tools", price = 10), Item(category = "tools", price = 20), Item(category = "food", price = 5), Item(category = "food", price = 7)))
        return items
    }

    @Test fun `updateWhere sets columns on the matched rows in one statement`() {
        need()
        val items = seed()
        val changed = items.updateWhere { set(Item::price, 99L); where(Item::category eq "tools") }
        assertEquals(2L, changed)
        assertEquals(listOf(99L, 99L), items.query { where(Item::category eq "tools") }.map { it.price })
        assertEquals(listOf(5L, 7L), items.query { where(Item::category eq "food"); addOrderBy(Item::price.asc()) }.map { it.price }, "other rows are untouched")
    }

    @Test fun `updateWhere without a where touches every row, and an empty set is refused`() {
        need()
        val items = seed()
        assertEquals(4L, items.updateWhere { set(Item::price, 1L) })
        assertFailsWith<OrmException> { items.updateWhere { where(Item::category eq "food") } }
    }

    @Test fun `bulk update and delete leave soft-deleted rows alone`() {
        need()
        val items = seed()
        items.deleteById(items.findAll().first { it.price == 5L }.id!!)                          // a soft delete: the row stays, stamped
        assertEquals(1L, items.updateWhere { set(Item::price, 0L); where(Item::category eq "food") }, "only the live food row")
        assertEquals(1L, items.deleteWhere { where(Item::price eq 0L) })
        assertEquals(listOf(10L, 20L), items.findAll().map { it.price }.sorted(), "the two tools are still live")
        assertEquals(listOf(0L, 5L, 10L, 20L), items.findAllIncludingDeleted().map { it.price }.sorted(), "the soft-deleted rows are still stored")
    }

    @Test fun `a row lock needs a transaction and is taken inside one`() {
        need()
        val items = seed()
        assertFailsWith<OrmException> { items.query { where(Item::category eq "tools"); lock() } }
        val locked = orm.connection("main").transaction {
            items.query { where(Item::category eq "tools"); addOrderBy(Item::price.asc()); lock() }
        }
        assertEquals(listOf(10L, 20L), locked.map { it.price })
        val one = orm.connection("main").transaction { items.queryOne { where(Item::price eq 20L); lock(RowLock.SHARE) } }
        assertEquals(20L, one?.price)
    }
}
