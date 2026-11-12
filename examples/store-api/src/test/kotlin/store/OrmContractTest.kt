package store

import io.kest.orm.*
import io.kest.orm.mongo.mongo
import io.kest.orm.mysql.mysql
import io.kest.orm.postgres.postgres
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.assertThrows
import java.math.BigDecimal
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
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
