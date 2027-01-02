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
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

enum class Kind { SMALL, LARGE }

@Entity("items")
data class Item(
    @Id @Generated val id: String? = null,
    @Unique val sku: String,
    val name: String,
    val qty: Int = 0,
    val price: BigDecimal = BigDecimal.ZERO,
    val kind: Kind = Kind.SMALL,
    val addedAt: Instant = Instant.now().truncatedTo(ChronoUnit.MILLIS),
    val note: String? = null,
    val due: LocalDate? = null,
    val checkedAt: LocalDateTime? = null,
    @Version val version: Long = 0,
)

/** One set of query methods, implemented once per database. */
interface ItemQueries : CrudRepository<Item, String> {
    fun findBySku(sku: String): Item?
    fun findByKindOrderByQtyDesc(kind: Kind): List<Item>
    fun findByQtyBetween(min: Int, max: Int): List<Item>
    fun findByNameIn(names: List<String>): List<Item>
    fun findByNameStartingWithAndQtyGreaterThanEqual(prefix: String, qty: Int): List<Item>
    fun findByNoteIsNull(): List<Item>
    fun findTop2ByOrderByQtyDesc(): List<Item>
    fun findByKindOrQtyLessThan(kind: Kind, qty: Int): List<Item>
    fun countByKind(kind: Kind): Long
    fun existsBySku(sku: String): Boolean
    fun deleteByKind(kind: Kind): Long
}

@Repository("pg") interface PgItems : ItemQueries
@Repository("my") interface MyItems : ItemQueries
@Repository("mongo") interface MongoItems : ItemQueries

/** The same behaviour, checked on PostgreSQL, MySQL and MongoDB: this is the contract every datastore plugin must meet. */
class OrmContractTest {

    companion object {
        lateinit var orm: Orm
        var up = false

        @BeforeAll @JvmStatic fun connect() {
            up = try {
                orm = Orm {
                    synchronize = true
                    postgres("pg", env("PG_URL", "jdbc:postgresql://localhost:55432/kest"), env("PG_USER", "kest"), env("PG_PASSWORD", "kest"))
                    mysql("my", env("MYSQL_URL", "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false"), env("MYSQL_USER", "root"), env("MYSQL_PASSWORD", "kest"))
                    mongo("mongo", env("MONGO_URI", "mongodb://localhost:57017/?replicaSet=rs0"), database = "kest_test")
                }
                listOf(PgItems_Impl(orm), MyItems_Impl(orm), MongoItems_Impl(orm)).forEach { it.deleteAll() }
                true
            } catch (e: Exception) { println("databases not reachable, skipping: ${e.message}"); false }
        }
    }

    private class Db(val name: String, val conn: String, val repo: ItemQueries)

    private fun dbs() = listOf(Db("postgres", "pg", PgItems_Impl(orm)), Db("mysql", "my", MyItems_Impl(orm)), Db("mongodb", "mongo", MongoItems_Impl(orm)))

    private fun case(name: String, body: Db.() -> Unit): List<DynamicTest> {
        assumeTrue(up, "databases not reachable")
        return dbs().map { db -> DynamicTest.dynamicTest("$name [${db.name}]") { db.repo.deleteAll(); db.body() } }
    }

    private var n = 0
    private fun item(name: String = "widget", qty: Int = 1, kind: Kind = Kind.SMALL, note: String? = null) =
        Item(sku = "sku-${System.nanoTime()}-${n++}", name = name, qty = qty, kind = kind, note = note, price = BigDecimal("9.99"))

    @TestFactory fun `insert generates a key and round-trips every column`() = case("roundtrip") {
        val saved = repo.save(item(note = "hi"))
        assertNotNull(saved.id)
        val found = assertNotNull(repo.findById(saved.id!!))
        assertEquals(saved.sku, found.sku); assertEquals(Kind.SMALL, found.kind); assertEquals("hi", found.note)
        assertEquals(saved.addedAt, found.addedAt)
        assertEquals(0, BigDecimal("9.99").compareTo(found.price))
    }

    @TestFactory fun `save of an existing key is one upsert and never duplicates`() = case("upsert") {
        val a = repo.save(item(name = "a"))
        val b = repo.save(a.copy(name = "renamed"))        // versioned entity: checked update
        assertEquals(1, repo.count())
        assertEquals("renamed", repo.findById(a.id!!)!!.name)
        assertEquals(1, b.version)
    }

    @TestFactory fun `derived queries`() = case("derived") {
        repo.saveAll(listOf(item("apple", 5, Kind.SMALL, "x"), item("apricot", 20, Kind.LARGE), item("banana", 7, Kind.LARGE, "y"), item("cherry", 1, Kind.SMALL)))
        assertEquals(listOf("apricot", "banana"), repo.findByKindOrderByQtyDesc(Kind.LARGE).map { it.name })
        assertEquals(setOf("apple", "banana"), repo.findByQtyBetween(5, 7).map { it.name }.toSet())
        assertEquals(setOf("apple", "cherry"), repo.findByNameIn(listOf("apple", "cherry", "none")).map { it.name }.toSet())
        assertEquals(listOf("apricot"), repo.findByNameStartingWithAndQtyGreaterThanEqual("ap", 10).map { it.name })
        assertEquals(setOf("apricot", "cherry"), repo.findByNoteIsNull().map { it.name }.toSet())
        assertEquals(listOf("apricot", "banana"), repo.findTop2ByOrderByQtyDesc().map { it.name })
        assertEquals(setOf("apple", "cherry", "apricot", "banana"), repo.findByKindOrQtyLessThan(Kind.LARGE, 6).map { it.name }.toSet())
        assertEquals(2, repo.countByKind(Kind.LARGE))
        assertEquals(emptyList(), repo.findByNameIn(emptyList()))
        val any = repo.findAll().first()
        assertTrue(repo.existsBySku(any.sku)); assertTrue(!repo.existsBySku("nope"))
        assertEquals(any.sku, repo.findBySku(any.sku)!!.sku); assertNull(repo.findBySku("nope"))
        assertEquals(2, repo.deleteByKind(Kind.LARGE)); assertEquals(2, repo.count())
    }

    @TestFactory fun `a unique violation is a DuplicateKeyException and stores nothing`() = case("unique") {
        val a = item()
        repo.save(a)
        assertThrows<DuplicateKeyException> { repo.save(item().copy(sku = a.sku)) }
        assertEquals(1, repo.count())
    }

    @TestFactory fun `a stale update loses with OptimisticLockException`() = case("optimistic") {
        val v0 = repo.save(item())
        repo.save(v0.copy(qty = 10))                          // someone else wins
        assertThrows<OptimisticLockException> { repo.save(v0.copy(qty = 99)) }
        assertEquals(10, repo.findById(v0.id!!)!!.qty)
    }

    @TestFactory fun `saveAll is all or nothing`() = case("saveAll") {
        val existing = repo.save(item())
        val batch = listOf(item("ok1"), item("ok2"), item("dup").copy(sku = existing.sku), item("ok3"))
        assertThrows<DuplicateKeyException> { repo.saveAll(batch) }
        assertEquals(1, repo.count(), "nothing from the failed batch may remain")
    }

    /** The EntityRepository of this store for Item, the way `@InjectRepository` hands it out. */
    private fun Db.finder(): EntityRepository<Item> =
        if (conn == "mongo") MongoRepositories.of(orm, Item_Entity, conn) else SqlRepositories.of(orm, Item_Entity, conn)

    private fun Db.seedWhereRows() = repo.saveAll(listOf(
        item("apple", 5, Kind.SMALL, "x"), item("apricot", 20, Kind.LARGE), item("banana", 7, Kind.LARGE, "y"), item("cherry", 1, Kind.SMALL),
    ))

    private fun names(rows: List<Item>) = rows.map { it.name }.toSet()

    @TestFactory fun `a plain null in a where map is refused, and IsNull matches it`() = case("null check") {
        seedWhereRows()
        val f = finder()
        assertEquals(setOf("apricot", "cherry"), names(f.findBy(mapOf("note" to IsNull()))))
        assertThrows<OrmException> { f.findBy(mapOf("note" to null)) }
        assertThrows<OrmException> { f.countBy(mapOf("note" to null)) }
    }

    @TestFactory fun `where operators in a map compare, match, and negate`() = case("operators") {
        seedWhereRows()
        val f = finder()
        assertEquals(setOf("apricot", "banana"), names(f.findBy(mapOf("qty" to MoreThan(5)))))
        assertEquals(setOf("apricot", "banana"), names(f.findBy(mapOf("qty" to MoreThanOrEqual(7)))))
        assertEquals(setOf("apple", "cherry"), names(f.findBy(mapOf("qty" to LessThanOrEqual(5)))))
        assertEquals(setOf("cherry"), names(f.findBy(mapOf("qty" to LessThan(2)))))
        assertEquals(setOf("apricot", "cherry"), names(f.findBy(mapOf("qty" to In(listOf(1, 20))))))
        assertEquals(emptySet(), names(f.findBy(mapOf("qty" to In(emptyList<Int>())))))
        assertEquals(setOf("apple", "apricot", "banana"), names(f.findBy(mapOf("qty" to Between(5, 20)))))
        assertEquals(setOf("apple", "apricot"), names(f.findBy(mapOf("name" to Like("ap%")))))
        assertEquals(setOf("banana", "cherry"), names(f.findBy(mapOf("name" to Not(Like("ap%"))))))
        assertEquals(setOf("apricot", "cherry"), names(f.findBy(mapOf("note" to IsNull()))))
        assertEquals(setOf("apple", "banana"), names(f.findBy(mapOf("note" to Not(null)))))
        assertEquals(setOf("apricot", "banana"), names(f.findBy(mapOf("kind" to Not(Kind.SMALL)))))
        assertEquals(setOf("apricot"), names(f.findBy(mapOf("kind" to Kind.LARGE, "qty" to MoreThan(10)))), "entries in one map are ANDed")
        assertEquals(1L, f.countBy(mapOf("name" to Equal("apple"))))
        assertTrue(f.existsBy(mapOf("qty" to MoreThan(19))))
        assertEquals("apricot", f.findOneBy(mapOf("qty" to MoreThan(19)))?.name)
        assertEquals(setOf("apricot", "banana"), names(f.findPage(FindOptions(where = mapOf("qty" to MoreThan(5)), order = mapOf("name" to SortDirection.ASC)))))
    }

    @TestFactory fun `where a list of maps is an OR`() = case("or") {
        seedWhereRows()
        val f = finder()
        assertEquals(setOf("apple", "apricot"), names(f.findBy(listOf(mapOf("name" to "apple"), mapOf("qty" to MoreThan(15))))))
        assertEquals(2L, f.countBy(listOf(mapOf("name" to "apple"), mapOf("qty" to MoreThan(15)))))
        assertTrue(f.existsBy(listOf(mapOf("name" to "nope"), mapOf("name" to "cherry"))))
        assertEquals("apricot", f.findOneBy(listOf(mapOf("name" to "zzz"), mapOf("qty" to MoreThan(15))))?.name)
        assertThrows<OrmException> { f.findBy(emptyList<Map<String, Any?>>()) }
    }

    @TestFactory fun `where updateBy and deleteBy take the same criteria`() = case("updateBy") {
        seedWhereRows()
        val f = finder()
        assertEquals(2L, f.updateBy(mapOf("kind" to Kind.LARGE), mapOf("note" to "bulk")))
        assertEquals(setOf("apricot", "banana"), names(f.findBy(mapOf("note" to "bulk"))))
        assertEquals(2L, f.updateBy(listOf(mapOf("name" to "apple"), mapOf("name" to "cherry")), mapOf("qty" to 0)))
        assertEquals(setOf("apple", "cherry"), names(f.findBy(mapOf("qty" to 0))))
        assertEquals(0L, f.updateBy(mapOf("name" to "nobody"), mapOf("qty" to 9)))
        assertThrows<OrmException> { f.updateBy(mapOf("name" to "apple"), emptyMap()) }
        assertThrows<OrmException> { f.updateBy(mapOf("name" to "apple"), mapOf("qty" to MoreThan(1))) }

        // apple and cherry both have qty 0 now, so the OR removes exactly those two
        assertEquals(2L, f.deleteBy(listOf(mapOf("name" to "apple"), mapOf("qty" to LessThanOrEqual(0)))))
        assertEquals(setOf("apricot", "banana"), names(f.findBy(emptyMap())))
        assertThrows<OrmException> { f.deleteBy(emptyList<Map<String, Any?>>()) }
        assertEquals(2L, f.countBy(emptyMap()), "the refused delete removed nothing")
    }

    @TestFactory fun `bulk writes refuse a where with no criteria and change no row`() = case("bulk refuse") {
        seedWhereRows()
        val f = finder()
        val refused = assertThrows<OrmException> { f.deleteBy(emptyMap()) }
        assertTrue(refused.message!!.contains("deleteAll()"), "the message says what to use instead: ${refused.message}")
        assertThrows<OrmException> { f.deleteBy(listOf(mapOf("sku" to "x"), emptyMap())) }
        assertThrows<OrmException> { f.deleteBy(listOf<Map<String, Any?>>(emptyMap())) }
        assertThrows<OrmException> { f.updateBy(emptyMap(), mapOf("qty" to 9)) }
        assertThrows<OrmException> { f.updateBy(listOf(mapOf("sku" to "x"), emptyMap()), mapOf("qty" to 9)) }
        assertThrows<OrmException> { f.updateBy(listOf<Map<String, Any?>>(emptyMap()), mapOf("qty" to 9)) }
        assertEquals(4L, f.countBy(emptyMap()), "a refused delete removes no row")
        assertEquals(0L, f.countBy(mapOf("qty" to 9)), "a refused update changes no value")
        // reads keep TypeORM's meaning: an empty where is every row
        assertEquals(4L, f.countBy(emptyMap()))
        assertTrue(f.existsBy(emptyMap()))
        assertEquals(4, f.findBy(emptyMap()).size)
        assertEquals(4, f.find(FindOptions(where = listOf(mapOf("sku" to "x"), emptyMap()))).size)
        assertEquals(4, f.count(listOf<Map<String, Any?>>(emptyMap())).toInt())
    }

    @TestFactory fun `a bulk update that hits a unique violation changes no row`() = case("bulk atomic") {
        val a = repo.save(item("a1"))
        val b = repo.save(item("b1"))
        val taken = "taken-${System.nanoTime()}"                // unused, so both rows would get it
        assertThrows<DuplicateKeyException> { finder().updateBy(mapOf("name" to In(listOf("a1", "b1"))), mapOf("sku" to taken)) }
        assertEquals(a.sku, repo.findById(a.id!!)!!.sku, "the first row must not keep the change the second one failed")
        assertEquals(b.sku, repo.findById(b.id!!)!!.sku)
        assertEquals(0L, finder().countBy(mapOf("sku" to taken)), "no row may keep the value that was refused")
    }

    @TestFactory fun `updateBy sets dates that read back and match a filter`() = case("bulk dates") {
        val a = repo.save(item("a1"))
        repo.save(item("b1"))
        val due = LocalDate.of(2030, 2, 3)
        val checked = LocalDateTime.of(2030, 2, 3, 10, 30)
        assertEquals(2L, finder().updateBy(mapOf("name" to In(listOf("a1", "b1"))), mapOf("due" to due, "checkedAt" to checked)))
        val read = assertNotNull(repo.findById(a.id!!))
        assertEquals(due, read.due, "the entity read gets the date back, as an entity write stores it")
        assertEquals(checked, read.checkedAt)
        assertEquals(setOf("a1", "b1"), names(finder().findBy(mapOf("due" to due))))
        assertEquals(setOf("a1", "b1"), names(finder().findBy(mapOf("checkedAt" to checked))))
        assertEquals(0L, finder().countBy(mapOf("due" to LocalDate.of(2030, 2, 4))))
    }

    @TestFactory fun `negation and inequality leave out a row whose column is null, as SQL does`() = case("negation") {
        repo.saveAll(listOf(item("held", note = "hold"), item("ready", note = "ready"), item("open")))
        val f = finder()
        assertEquals(setOf("ready"), names(f.findBy(mapOf("note" to Not("hold")))))
        assertEquals(1L, f.countBy(mapOf("note" to Not("hold"))))
        assertEquals(setOf("ready"), names(f.findBy(mapOf("note" to Not(In(listOf("hold")))))))
        assertEquals(setOf("held", "ready"), names(f.findBy(mapOf("note" to Not(IsNull())))))
        assertEquals(1L, f.deleteBy(mapOf("note" to Not("hold"))), "the delete matches what the read matched")
        assertEquals(setOf("held", "open"), names(f.findBy(emptyMap())), "the row with a null note is kept")
    }

    @TestFactory fun `double negation and negated null checks match as SQL does`() = case("double negation") {
        repo.saveAll(listOf(item("held", note = "hold"), item("ready", note = "ready"), item("open")))
        val f = finder()
        assertEquals(setOf("held"), names(f.findBy(mapOf("note" to Not(Not(Equal("hold")))))), "NOT NOT p is p, so a null row stays out")
        assertEquals(setOf("open"), names(f.findBy(mapOf("note" to Not(Not(null))))), "NOT NOT null is IS NULL")
        assertEquals(setOf("held", "ready"), names(f.findBy(mapOf("note" to Not(null)))), "NOT IS NOT NULL is IS NOT NULL")
        assertEquals(setOf("held", "ready"), names(f.findBy(mapOf("note" to Not(IsNull())))), "NOT IS NULL is IS NOT NULL")
        assertEquals(1L, f.deleteBy(mapOf("note" to Not(Not(Equal("hold"))))), "the bulk delete removes only the matching row")
        assertEquals(setOf("ready", "open"), names(f.findBy(emptyMap())), "the rows that did not match are kept, the null one included")
    }

    @TestFactory fun `NOT IN an empty list matches every row, nulls included`() = case("empty not-in") {
        repo.saveAll(listOf(item("held", note = "hold"), item("open")))
        val f = finder()
        assertEquals(setOf("held", "open"), names(f.findBy(mapOf("note" to Not(In(emptyList<String>()))))), "NOT (x IN ()) holds for every row")
        assertEquals(setOf("held", "open"), names(f.query { where(Item::note notWithin emptyList<String>()) }), "x NOT IN () holds for every row")
        assertEquals(2L, f.countBy(mapOf("note" to Not(In(emptyList<String>())))))
    }

    @TestFactory fun `find takes where, order, take and skip`() = case("find") {
        seedWhereRows()
        val f = finder()
        assertEquals(listOf("apricot", "banana", "apple", "cherry"), f.find(FindOptions(order = mapOf("qty" to SortDirection.DESC))).map { it.name })
        assertEquals(listOf("banana", "apple"), f.find(FindOptions(order = mapOf("qty" to SortDirection.DESC), take = 2, skip = 1)).map { it.name }, "skip 1 and take 2")
        assertEquals(listOf("apple", "apricot", "banana"), f.find(FindOptions(where = mapOf("qty" to MoreThan(1)), order = mapOf("name" to SortDirection.ASC))).map { it.name })
        assertEquals(setOf("apple", "cherry"), names(f.find(FindOptions(where = listOf(mapOf("name" to "apple"), mapOf("qty" to LessThan(2)))))))
        assertEquals(1, f.find(FindOptions(where = listOf(mapOf("kind" to Kind.LARGE), mapOf("kind" to Kind.SMALL)), take = 1)).size)
        assertThrows<OrmException> { f.find(FindOptions(take = -1)) }
    }

    @TestFactory fun `queryExists and the sort direction enum, in the typed DSL`() = case("queryExists") {
        seedWhereRows()
        val f = finder()
        assertTrue(f.queryExists { where(Item::name eq "apricot") })
        assertFalse(f.queryExists { where(Item::name eq "nope") })
        assertFalse(f.queryExists { where((Item::name eq "apricot") and (Item::name eq "apple")) }, "no row has both names")
        assertTrue(f.queryExists(), "no block: any row")
        assertEquals(listOf("apricot", "banana", "apple", "cherry"), f.query { orderBy(Item::qty.sort(SortDirection.DESC)) }.map { it.name })
        assertEquals(f.query { orderBy(Item::qty.asc()) }.map { it.name }, f.query { orderBy(Item::qty.sort(SortDirection.ASC)) }.map { it.name }, "sort(ASC) is asc()")
        assertEquals(listOf("apricot"), f.findPage(FindOptions(order = mapOf("qty" to SortDirection.DESC), take = 1)).map { it.name })
    }

    @TestFactory fun `FindOptions carries the where, order, paging and relations`() = case("findOptions") {
        seedWhereRows()
        val f = finder()
        assertEquals(4, f.find().size, "no options: every row")
        assertEquals(4, f.find(FindOptions()).size)
        assertEquals(listOf("apple"), f.find(FindOptions(where = mapOf("name" to "apple"))).map { it.name }, "a map is one where")
        assertEquals(listOf("apple", "cherry"), f.find(FindOptions(where = listOf(mapOf("name" to "apple"), mapOf("qty" to LessThan(2))), order = mapOf("name" to SortDirection.ASC))).map { it.name }, "a list is an OR")
        assertThrows<OrmException> { f.find(FindOptions(relations = listOf(Join("boxes")))) }
        assertThrows<OrmException> { f.findAndCount(FindOptions(relations = listOf(Join("boxes")))) }
    }

    @TestFactory fun `count takes the same where`() = case("count") {
        seedWhereRows()
        val f = finder()
        assertEquals(4L, f.count(emptyMap()))
        assertEquals(2L, f.count(mapOf("kind" to Kind.SMALL)))
        assertEquals(3L, f.count(mapOf("qty" to MoreThanOrEqual(5))))
        assertEquals(3L, f.count(listOf(mapOf("name" to "apple"), mapOf("qty" to MoreThan(6)))))
    }

    @TestFactory fun `findAndCount returns the page and the total of every match`() = case("findAndCount") {
        seedWhereRows()
        val f = finder()
        assertEquals(4L, f.findAndCount().second, "no arguments: every row is counted")
        val (page, total) = f.findAndCount(FindOptions(where = mapOf("qty" to MoreThan(1)), order = mapOf("name" to SortDirection.ASC), take = 2, skip = 1))
        assertEquals(listOf("apricot", "banana"), page.map { it.name }, "skip 1 of the matches, ordered by name")
        assertEquals(3L, total, "the total counts every match, ignoring take and skip")
        assertEquals(listOf("apricot"), f.findAndCount(FindOptions(order = mapOf("qty" to SortDirection.DESC), take = 1)).first.map { it.name })
        assertEquals(4L, f.findAndCount(FindOptions(order = mapOf("qty" to SortDirection.DESC), take = 1)).second)
        val (orPage, orTotal) = f.findAndCount(FindOptions(where = listOf(mapOf("name" to "apple"), mapOf("qty" to LessThan(2))), order = mapOf("name" to SortDirection.ASC), take = 1))
        assertEquals(listOf("apple"), orPage.map { it.name }, "an OR of where maps")
        assertEquals(2L, orTotal)
        assertEquals(f.findAllAndCount(FindOptions(where = mapOf("kind" to Kind.LARGE), order = mapOf("name" to SortDirection.ASC), take = 1)).second,
            f.findAndCount(FindOptions(where = mapOf("kind" to Kind.LARGE), order = mapOf("name" to SortDirection.ASC), take = 1)).second, "findAllAndCount is the same pair")
        assertThrows<OrmException> { f.findAndCount(FindOptions(take = -1)) }
    }

    // ---- an OR of where maps, for the list overloads: each is checked against the Map overloads on the same seeded rows ----
    // orA matches apple, apricot and banana; orB matches apricot and banana. Their union is three rows, and each is returned once.
    private val orA: Map<String, Any?> = mapOf("qty" to MoreThan(4))
    private val orB: Map<String, Any?> = mapOf("kind" to Kind.LARGE)
    private fun projectedNames(rows: List<Projection<Item>>) = rows.map { it[Item::name] }.toSet()

    /** An OR of two clauses reads the union of their single-clause results, and a row that matches both clauses is returned once. */
    private fun assertUnion(a: Set<String>, b: Set<String>, or: Set<String>, rowCount: Int) {
        assertEquals(a + b, or, "an OR of two clauses is the union of the two single-clause reads")
        assertEquals((a + b).size, rowCount, "a row that matches both clauses is returned once")
    }

    @TestFactory fun `findBy takes an OR of where maps, with and without columns`() = case("findBy or") {
        seedWhereRows()
        val f = finder()
        val all = f.findBy(listOf(orA, orB))
        assertUnion(names(f.findBy(orA)), names(f.findBy(orB)), names(all), all.size)
        val cols = listOf("name")
        val projected = f.findBy(listOf(orA, orB), cols)
        assertUnion(projectedNames(f.findBy(orA, cols)), projectedNames(f.findBy(orB, cols)), projectedNames(projected), projected.size)
        assertEquals(4, f.findBy(listOf(emptyMap<String, Any?>(), orA)).size, "an empty map in an OR matches every row, as in TypeORM")
        assertThrows<OrmException> { f.findBy(emptyList<Map<String, Any?>>(), cols) }
    }

    @TestFactory fun `findOneBy takes an OR of where maps, with and without columns`() = case("findOneBy or") {
        seedWhereRows()
        val f = finder()
        val apricot = mapOf("name" to "apricot"); val cherry = mapOf("name" to "cherry")
        assertTrue(f.findOneBy(listOf(apricot, cherry))?.name in setOf("apricot", "cherry"), "the first row of the union")
        assertEquals("cherry", f.findOneBy(listOf(mapOf("name" to "nope"), cherry))?.name)
        assertEquals("cherry", assertNotNull(f.findOneBy(listOf(mapOf("name" to "nope"), cherry), listOf("name")))[Item::name])
        assertNull(f.findOneBy(listOf(mapOf("name" to "nope")), listOf("name")))
        assertEquals(2L, f.countBy(listOf(apricot, cherry)))
    }

    @TestFactory fun `findPage takes an OR of where maps, with and without columns`() = case("findPage or") {
        seedWhereRows()
        val f = finder()
        val union = (names(f.findBy(orA)) + names(f.findBy(orB))).sorted()
        assertEquals(union, f.findPage(FindOptions(where = listOf(orA, orB), order = mapOf("name" to SortDirection.ASC))).map { it.name })
        assertEquals(union.reversed().drop(1).take(2), f.findPage(FindOptions(where = listOf(orA, orB), order = mapOf("name" to SortDirection.DESC), take = 2, skip = 1)).map { it.name })
        assertEquals(union, f.findPage(FindOptions(where = listOf(orA, orB), order = mapOf("name" to SortDirection.ASC)), columns = listOf("name")).map { it[Item::name] })
        assertEquals(union.drop(1).take(2), f.findPage(FindOptions(where = listOf(orA, orB), order = mapOf("name" to SortDirection.ASC), take = 2, skip = 1), columns = listOf("name")).map { it[Item::name] })
    }

    @TestFactory fun `findAll and findAllAndCount take an OR of where maps`() = case("findAll or") {
        seedWhereRows()
        val f = finder()
        val union = (names(f.findBy(orA)) + names(f.findBy(orB))).sorted()
        val order = mapOf("name" to SortDirection.ASC)
        assertEquals(union, f.findAll(FindOptions(where = listOf(orA, orB), order = order)).map { it.name })
        assertEquals(union.drop(1).take(1), f.findAll(FindOptions(where = listOf(orA, orB), order = order, take = 1, skip = 1)).map { it.name })
        val (page, total) = f.findAllAndCount(FindOptions(where = listOf(orA, orB), order = order, take = 1, skip = 1))
        assertEquals(union.drop(1).take(1), page.map { it.name })
        assertEquals(union.size.toLong(), total, "the total ignores take and skip")
        assertEquals(f.countBy(listOf(orA, orB)), total, "and matches countBy over the same OR")
        // FindOptions.where takes a Map or a List of Maps; the no-argument call uses the defaults
        assertEquals(2, f.find(FindOptions(where = orB)).size)
        assertEquals(2, f.find(FindOptions(where = listOf(orB))).size)
        assertEquals(2, f.findAll(FindOptions(where = listOf(orB))).size)
        assertEquals(4L, f.findAndCount().second)
        assertThrows<OrmException> { f.findAll(FindOptions(where = emptyList<Map<String, Any?>>())) }
    }

    @TestFactory fun `find, findAll, findAndCount and findAllAndCount take an OR of where maps, with columns`() = case("projected or") {
        seedWhereRows()
        val f = finder()
        val cols = listOf("name")
        val order = mapOf("name" to SortDirection.ASC)
        val union = (names(f.findBy(orA)) + names(f.findBy(orB))).sorted()
        assertEquals(union, f.find(FindOptions(where = listOf(orA, orB), order = order), columns = cols).map { it[Item::name] })
        assertEquals(union, f.findAll(FindOptions(where = listOf(orA, orB), order = order), columns = cols).map { it[Item::name] })
        val (page, total) = f.findAndCount(FindOptions(where = listOf(orA, orB), order = order, take = 1, skip = 1), columns = cols)
        assertEquals(union.drop(1).take(1), page.map { it[Item::name] })
        assertEquals(union.size.toLong(), total)
        val (all, allTotal) = f.findAllAndCount(FindOptions(where = listOf(orA, orB), order = order, take = 1, skip = 1), columns = cols)
        assertEquals(union.drop(1).take(1), all.map { it[Item::name] })
        assertEquals(union.size.toLong(), allTotal)
        val or = f.find(FindOptions(where = listOf(orA, orB), order = order), columns = cols)
        assertUnion(projectedNames(f.find(FindOptions(where = orA, order = order), columns = cols)), projectedNames(f.find(FindOptions(where = orB, order = order), columns = cols)), projectedNames(or), or.size)
        assertThrows<OrmException> { f.find(FindOptions(where = emptyList<Map<String, Any?>>()), columns = cols) }
    }

    @TestFactory fun `insertMany stores every new row with its key, and is all or nothing`() = case("insertMany") {
        val rows = repo.insertMany(listOf(item("a1"), item("a2"), item("a3")))
        assertEquals(3, rows.size)
        assertTrue(rows.all { it.id != null }, "each inserted row gets its key")
        assertEquals(3, repo.count())
        assertEquals(emptyList(), repo.insertMany(emptyList()))
        val existing = rows.first()
        assertThrows<DuplicateKeyException> { repo.insertMany(listOf(item("ok1"), item("dup").copy(sku = existing.sku), item("ok2"))) }
        assertEquals(3, repo.count(), "nothing from the failed batch may remain")
    }

    @TestFactory fun `transaction commits together and rolls back together`() = case("transaction") {
        orm.transaction(conn) { repo.save(item("t1")); repo.save(item("t2")) }
        assertEquals(2, repo.count())
        assertThrows<IllegalStateException> {
            orm.transaction(conn) { repo.save(item("t3")); repo.deleteAll(); error("boom") }
        }
        assertEquals(2, repo.count(), "the rollback must undo both the insert and the delete")
        orm.transaction(conn) {                               // nesting joins the outer transaction
            orm.transaction(conn) { repo.save(item("t4")) }
            assertThrows<IllegalStateException> { error("inner") }
        }
        assertEquals(3, repo.count())
    }

    @TestFactory fun `concurrent read-modify-write with version retry loses no update`() = case("concurrency") {
        val start = repo.save(item(qty = 0))
        val threads = 8; val each = 25
        val pool = Executors.newFixedThreadPool(threads); val gate = CountDownLatch(1); val conflicts = AtomicInteger()
        val jobs = (1..threads).map {
            pool.submit {
                gate.await()
                repeat(each) {
                    while (true) {
                        val cur = repo.findById(start.id!!)!!
                        try { repo.save(cur.copy(qty = cur.qty + 1)); break } catch (e: OptimisticLockException) { conflicts.incrementAndGet() }
                    }
                }
            }
        }
        gate.countDown(); jobs.forEach { it.get() }; pool.shutdown()
        assertEquals(threads * each, repo.findById(start.id!!)!!.qty, "every increment must land exactly once")
        println("  [$name] ${conflicts.get()} conflicts were detected and retried")
    }
}
