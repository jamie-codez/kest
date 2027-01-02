package store

import io.kest.core.SortDirection
import io.kest.orm.*
import io.kest.orm.mongo.MongoRepositories
import io.kest.orm.sql.SqlRepositories
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import kotlin.test.assertEquals

// Joined reads: a shelf has boxes. Box.shelfId "" is an orphan box with no shelf.
@Entity("jq_shelves") data class JqShelf(
    @Id @Generated val id: String? = null,
    val name: String,
    @OneToMany(JqBox::class, "shelfId") val boxes: List<JqBox> = emptyList(),
    @OneToMany(JqNote::class, "shelfId") val notes: List<JqNote> = emptyList(),
)

@Entity("jq_boxes") data class JqBox(
    @Id @Generated val id: String? = null,
    val shelfId: String = "",
    val label: String,
    @DeleteDate val deletedAt: Instant? = null,
)

// no soft delete: a FULL join is possible on this relation (not on boxes)
@Entity("jq_notes") data class JqNote(@Id @Generated val id: String? = null, val shelfId: String = "", val text: String)

/**
 * Joins and column selection on PostgreSQL and MySQL. Needs both databases: set PG_URL and MYSQL_URL (and PG_USER, PG_PASSWORD, MYSQL_USER,
 * MYSQL_PASSWORD as needed). Without them the tests are skipped.
 */
class JoinQueriesTest {

    companion object {
        lateinit var orm: Orm
        var up = false

        @BeforeAll @JvmStatic fun connect() {
            val pg = System.getenv("PG_URL"); val my = System.getenv("MYSQL_URL"); val mongo = System.getenv("MONGO_URI")
            up = pg != null && my != null && try {
                orm = Orm {
                    synchronize = true
                    postgres("pg", pg, System.getenv("PG_USER") ?: "kest", System.getenv("PG_PASSWORD") ?: "kest")
                    mysql("my", my, System.getenv("MYSQL_USER") ?: "root", System.getenv("MYSQL_PASSWORD") ?: "kest")
                    if (mongo != null) mongo("mongo", mongo, database = "kest_test")
                }
                true
            } catch (e: Exception) { println("databases not reachable, skipping: ${e.message}"); false }
        }
    }

    private fun shelves(conn: String): EntityRepository<JqShelf> = SqlRepositories.of(orm, JqShelf_Entity, conn)
    private fun boxes(conn: String): EntityRepository<JqBox> = SqlRepositories.of(orm, JqBox_Entity, conn)
    private fun notes(conn: String): EntityRepository<JqNote> = SqlRepositories.of(orm, JqNote_Entity, conn)

    /**
     * Shelves Main (alpha, beta, gamma; note n1), Annex (none), Loft (delta). One orphan box and one orphan note, with no shelf.
     * One box on Main is soft-deleted.
     */
    private fun seed(conn: String): Pair<EntityRepository<JqShelf>, EntityRepository<JqBox>> {
        val s = shelves(conn); val b = boxes(conn); val n = notes(conn)
        s.deleteAll(); b.deleteAll(); n.deleteAll()
        val main = s.save(JqShelf(name = "Main")); s.save(JqShelf(name = "Annex")); val loft = s.save(JqShelf(name = "Loft"))
        b.saveAll(listOf(
            JqBox(shelfId = main.id!!, label = "alpha"), JqBox(shelfId = main.id!!, label = "beta"), JqBox(shelfId = main.id!!, label = "gamma"),
            JqBox(shelfId = loft.id!!, label = "delta"), JqBox(shelfId = "", label = "orphan"),
        ))
        b.save(JqBox(shelfId = main.id!!, label = "zeta"))
        b.deleteBy(mapOf("label" to "zeta"))
        n.saveAll(listOf(JqNote(shelfId = main.id!!, text = "n1"), JqNote(shelfId = "", text = "loose")))
        return s to b
    }

    private class Conn(val conn: String)

    private fun case(name: String, body: Conn.() -> Unit): List<DynamicTest> {
        assumeTrue(up, "PG_URL and MYSQL_URL are not set")
        return listOf("pg" to "postgres", "my" to "mysql").map { (conn, label) ->
            DynamicTest.dynamicTest("$name [$label]") { Conn(conn).body() }
        }
    }

    private fun Projection<*>.cell(key: String): Any? = toMap()[key]
    private fun pairs(rows: List<Projection<*>>, a: String, b: String): Set<Pair<Any?, Any?>> = rows.map { it.cell(a) to it.cell(b) }.toSet()

    @TestFactory fun `a LEFT join keeps parents with no related rows`() = case("left join") {
        val (s, _) = seed(conn)
        val rows = s.find(FindOptions(relations = listOf(Join("boxes"))), columns = listOf("name", "boxes.label"))
        assertEquals(5, rows.size)
        assertEquals(
            setOf("Annex" to null, "Loft" to "delta", "Main" to "alpha", "Main" to "beta", "Main" to "gamma"),
            pairs(rows, "name", "boxes.label"),
        )
    }

    @TestFactory fun `an INNER join drops parents with no related rows`() = case("inner join") {
        val (s, _) = seed(conn)
        val rows = s.findAll(FindOptions(where = emptyMap(), relations = listOf(Join("boxes", JoinType.INNER))), columns = listOf("name"))
        assertEquals(listOf("Loft", "Main", "Main", "Main"), rows.map { it.cell("name") as String }.sorted())
    }

    @TestFactory fun `a join where filters the related rows in its ON clause`() = case("join where") {
        val (s, _) = seed(conn)
        val rows = s.find(FindOptions(relations = listOf(Join("boxes", JoinType.LEFT, mapOf("label" to "alpha")))), columns = listOf("name", "boxes.label"))
        assertEquals(setOf("Annex" to null, "Loft" to null, "Main" to "alpha"), pairs(rows, "name", "boxes.label"))
    }

    @TestFactory fun `a RIGHT join keeps related rows with no parent`() = case("right join") {
        val (s, _) = seed(conn)
        val rows = s.find(FindOptions(relations = listOf(Join("boxes", JoinType.RIGHT))), columns = listOf("name", "boxes.label"))
        assertEquals(
            setOf("Main" to "alpha", "Main" to "beta", "Main" to "gamma", "Loft" to "delta", null to "orphan"),
            pairs(rows, "name", "boxes.label"),
        )
    }

    @TestFactory fun `the where of a RIGHT join filters its related rows`() = case("right join where") {
        val (s, _) = seed(conn)
        val rows = s.find(FindOptions(relations = listOf(Join("boxes", JoinType.RIGHT, mapOf("label" to "orphan")))), columns = listOf("name", "boxes.label"))
        assertEquals(setOf(null to "orphan"), pairs(rows, "name", "boxes.label"))
    }

    @TestFactory fun `a FULL join keeps both sides where the database has one`() = case("full join") {
        val (s, _) = seed(conn)
        // a soft-deleted table cannot take a FULL join (a deleted row would drop its parent), so that is refused on every database
        assertThrows<OrmException> { s.find(FindOptions(relations = listOf(Join("boxes", JoinType.FULL))), columns = listOf("name", "boxes.label")) }
        val full = { s.find(FindOptions(relations = listOf(Join("notes", JoinType.FULL))), columns = listOf("name", "notes.text")) }
        if (conn == "my") {
            assertThrows<OrmException> { full() }                       // MySQL has no FULL OUTER JOIN
        } else {
            assertEquals(setOf("Annex" to null, "Loft" to null, "Main" to "n1", null to "loose"), pairs(full(), "name", "notes.text"))
        }
    }

    @TestFactory fun `soft-deleted related rows never match a join`() = case("soft deleted") {
        val (s, _) = seed(conn)
        val left = s.find(FindOptions(relations = listOf(Join("boxes"))), columns = listOf("boxes.label"))
        assertEquals(false, left.any { it.cell("boxes.label") == "zeta" })
        val right = s.find(FindOptions(relations = listOf(Join("boxes", JoinType.RIGHT))), columns = listOf("boxes.label"))
        assertEquals(false, right.any { it.cell("boxes.label") == "zeta" })
    }

    @TestFactory fun `the where and order of a joined find are applied to the parent`() = case("joined where order") {
        val (s, _) = seed(conn)
        val rows = s.find(FindOptions(where = mapOf("name" to "Main"), order = mapOf("name" to SortDirection.ASC), relations = listOf(Join("boxes", JoinType.INNER))), columns = listOf("name", "boxes.label"))
        assertEquals(setOf("alpha", "beta", "gamma"), rows.map { it.cell("boxes.label") as String }.toSet())
    }

    @TestFactory fun `findAllAndCount pages over the joined rows and counts them`() = case("paged join") {
        val (s, _) = seed(conn)
        val (rows, total) = s.findAllAndCount(FindOptions(where = emptyMap(), order = mapOf("name" to SortDirection.ASC), take = 2, skip = 0, relations = listOf(Join("boxes"))), columns = listOf("name", "boxes.label"))
        assertEquals(2, rows.size)
        assertEquals(5L, total)
        assertEquals("Annex", rows[0].cell("name"))
        assertEquals("Loft", rows[1].cell("name"))
    }

    @TestFactory fun `findAndCount takes columns and joins`() = case("findAndCount joins") {
        val (s, _) = seed(conn)
        val (rows, total) = s.findAndCount(FindOptions(relations = listOf(Join("boxes"))), columns = listOf("name", "boxes.label"))
        assertEquals(5, rows.size)
        assertEquals(5L, total)
    }

    @TestFactory fun `findAndCount pages the joined rows, and its total ignores take and skip`() = case("findAndCount paged join") {
        val (s, _) = seed(conn)
        val (page, total) = s.findAndCount(FindOptions(where = emptyMap(), order = mapOf("name" to SortDirection.ASC), take = 2, skip = 1, relations = listOf(Join("boxes"))), columns = listOf("name", "boxes.label"))
        assertEquals(listOf("Loft", "Main"), page.map { it.cell("name") as String }, "skip 1 of the joined rows ordered by name")
        assertEquals(5L, total, "every joined row counts, whatever the paging")
    }

    @TestFactory fun `findAndCount with where and joins counts the matching joined rows`() = case("findAndCount where join") {
        val (s, _) = seed(conn)
        val (rows, total) = s.findAndCount(FindOptions(where = mapOf("name" to "Main"), take = 2, relations = listOf(Join("boxes", JoinType.INNER))), columns = listOf("name", "boxes.label"))
        assertEquals(2, rows.size)
        assertEquals(3L, total, "Main has three live boxes; the soft-deleted one is not counted")
        assertEquals(total, s.findAllAndCount(FindOptions(where = mapOf("name" to "Main"), relations = listOf(Join("boxes", JoinType.INNER))), columns = listOf("name", "boxes.label")).second)
    }

    @TestFactory fun `the TypeORM-style findAll and findAllAndCount take where and order`() = case("find all") {
        val (s, _) = seed(conn)
        assertEquals(listOf("Main"), s.findAll(FindOptions(where = mapOf("name" to "Main"))).map { it.name })
        val (rows, total) = s.findAllAndCount(FindOptions(where = emptyMap(), order = mapOf("name" to SortDirection.DESC), take = 1))
        assertEquals(listOf("Main"), rows.map { it.name })
        assertEquals(3L, total)
    }

    @TestFactory fun `a joined column needs its join`() = case("unjoined column") {
        val (s, _) = seed(conn)
        assertThrows<OrmException> { s.find(FindOptions(), columns = listOf("boxes.label")) }
    }

    @TestFactory fun `joins are refused on MongoDB, which has no joined read`(): List<DynamicTest> {
        assumeTrue(up && System.getenv("MONGO_URI") != null, "MONGO_URI is not set")
        return listOf(DynamicTest.dynamicTest("joins refused [mongodb]") {
            val shelves: EntityRepository<JqShelf> = MongoRepositories.of(orm, JqShelf_Entity, "mongo")
            assertThrows<OrmException> { shelves.find(FindOptions(relations = listOf(Join("boxes"))), columns = listOf("name", "boxes.label")) }
        })
    }

    @TestFactory fun `an OR of where maps with columns and joins reads the union of its clauses`() = case("joined or") {
        val (s, _) = seed(conn)
        val main = mapOf("name" to "Main")
        val mainOrLoft = mapOf("name" to In(listOf("Main", "Loft")))      // overlaps main: a joined row that matches both is returned once
        val cols = listOf("name", "boxes.label")
        val joins = listOf(Join("boxes"))
        val union = pairs(s.find(FindOptions(where = main, relations = joins), columns = cols) + s.find(FindOptions(where = mainOrLoft, relations = joins), columns = cols), "name", "boxes.label")
        val or = s.find(FindOptions(where = listOf(main, mainOrLoft), relations = joins), columns = cols)
        assertEquals(union, pairs(or, "name", "boxes.label"))
        assertEquals(4, or.size, "Main's three boxes and Loft's one, each once")
        val (page, total) = s.findAndCount(FindOptions(where = listOf(main, mainOrLoft), order = mapOf("name" to SortDirection.ASC), take = 2, skip = 1, relations = joins), columns = cols)
        assertEquals(listOf("Main", "Main"), page.map { it.cell("name") as String }, "skip 1 of the joined rows ordered by name")
        assertEquals(4L, total, "the total counts the joined rows, ignoring take and skip")
        assertEquals(4L, s.findAllAndCount(FindOptions(where = listOf(main, mainOrLoft), relations = joins), columns = cols).second)
        assertThrows<OrmException> { s.find(FindOptions(where = emptyList<Map<String, Any?>>(), relations = joins), columns = cols) }
    }

    @TestFactory fun `a joined find needs at least one column`() = case("no columns") {
        val (s, _) = seed(conn)
        assertThrows<OrmException> { s.find(FindOptions(relations = listOf(Join("boxes"))), columns = emptyList()) }
    }
}
