package store

import io.kest.core.InvalidPagingException
import io.kest.core.PageRequest
import io.kest.core.Pageable
import io.kest.core.Slice
import io.kest.core.Sort
import io.kest.orm.*
import io.kest.orm.jdbc.Modifying
import io.kest.orm.jdbc.Param
import io.kest.orm.jdbc.SqlQuery
import io.kest.orm.mysql.mysql
import io.kest.orm.postgres.postgres
import io.kest.orm.sql.SqlDatastore
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import kotlin.test.*

@Entity("rq_items") data class RqItem(@Id @Generated val id: String? = null, val name: String, val category: String, val price: Long)

/** Raw SQL methods, shared by both databases. The same statements run on PostgreSQL and MySQL. */
interface RqItems : CrudRepository<RqItem, String> {
    @SqlQuery("select * from rq_items where category = :category order by name")
    fun byCategory(category: String): List<RqItem>

    @SqlQuery("select * from rq_items where price >= ?1 order by price desc")
    fun atLeast(min: Long): List<RqItem>

    @SqlQuery("select * from rq_items where category in (:categories) order by name")
    fun inCategories(categories: List<String>): List<RqItem>

    @SqlQuery("select * from rq_items where category = :category", countQuery = "select count(*) from rq_items where category = :category")
    fun pagedByCategory(category: String, pageable: Pageable): io.kest.core.Page<RqItem>

    @SqlQuery("select * from rq_items where category = :category")
    fun pagedWithoutCountQuery(category: String, pageable: Pageable): io.kest.core.Page<RqItem>

    @SqlQuery("select * from rq_items where category = :category")
    fun sortedByCategory(category: String, sort: Sort): List<RqItem>

    @SqlQuery("select * from rq_items where category = :category")
    fun sliceOfCategory(category: String, pageable: Pageable): Slice<RqItem>

    @SqlQuery("select count(*) from rq_items")
    fun countAll(): Long

    @SqlQuery("select max(price) from rq_items")
    fun maxPrice(): Long?

    @SqlQuery("select name from rq_items where price = (select max(price) from rq_items)")
    fun topName(): String

    @SqlQuery("select name, price from rq_items order by price")
    fun priceList(): List<Map<String, Any?>>

    @SqlQuery("select * from rq_items where name = :name")
    fun byName(name: String): RqItem?

    @Modifying @SqlQuery("update rq_items set price = price + :amount where category = :category")
    fun raise(category: String, @Param("amount") by: Long): Int
}

@Repository("pg") interface RqPgItems : RqItems
@Repository("my") interface RqMyItems : RqItems

class RawQueryTest {
    private val opened = mutableListOf<Orm>()
    @AfterEach fun closePools() { opened.forEach { runCatching { it.close() } }; opened.clear() }

    private fun orm(): Orm = try {
        Orm { synchronize = true
            postgres("pg", env("PG_URL", "jdbc:postgresql://localhost:55432/kest"), env("PG_USER", "kest"), env("PG_PASSWORD", "kest"))
            mysql("my", env("MYSQL_URL", "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false"), env("MYSQL_USER", "root"), env("MYSQL_PASSWORD", "kest")) }
            .also { opened += it; it.connection("pg").ping(); it.connection("my").ping() }
    } catch (e: Exception) { assumeTrue(false, "databases not reachable"); error("unreachable") }

    /** Recreates the table with four items: tools a 5, b 15, d 30, and food c 7. */
    private fun seed(orm: Orm, conn: String): RqItems {
        val ds = orm.connection(conn) as SqlDatastore
        ds.nativeUpdate("DROP TABLE IF EXISTS rq_items", emptyArray()); ds.register(RqItem_Entity)
        val repo: RqItems = if (conn == "pg") RqPgItems_Impl(orm) else RqMyItems_Impl(orm)
        repo.save(RqItem(name = "a", category = "tools", price = 5))
        repo.save(RqItem(name = "b", category = "tools", price = 15))
        repo.save(RqItem(name = "c", category = "food", price = 7))
        repo.save(RqItem(name = "d", category = "tools", price = 30))
        return repo
    }

    @Test fun `raw SQL methods - placeholders, collections, paging, sorting, scalars, maps and updates`() {
        val orm = orm()
        for (c in listOf("pg", "my")) {
            val repo = seed(orm, c)

            assertEquals(listOf("a", "b", "d"), repo.byCategory("tools").map { it.name }, "[$c] :name binds a parameter")
            assertEquals(listOf(30L, 15L), repo.atLeast(10).map { it.price }, "[$c] ?1 binds the first parameter")
            assertEquals(4, repo.inCategories(listOf("food", "tools")).size, "[$c] a collection expands to one placeholder per element")
            assertTrue(repo.inCategories(emptyList()).isEmpty(), "[$c] an empty collection matches nothing")

            val page1 = repo.pagedByCategory("tools", PageRequest(1, 2, Sort.by("name")))
            assertEquals(listOf("a", "b"), page1.items.map { it.name }, "[$c] the first page, sorted")
            assertEquals(3L, page1.total, "[$c] the total from countQuery")
            assertEquals(listOf("d"), repo.pagedByCategory("tools", PageRequest(2, 2, Sort.by("name"))).items.map { it.name }, "[$c] the second page")
            assertEquals(3L, repo.pagedWithoutCountQuery("tools", PageRequest(1, 2)).total, "[$c] without countQuery the total wraps the statement")

            assertEquals(listOf(30L, 15L, 5L), repo.sortedByCategory("tools", Sort.by("price").descending()).map { it.price }, "[$c] a Sort orders the rows")
            assertFailsWith<InvalidPagingException>("[$c] a sort on an unknown property is refused") { repo.sortedByCategory("tools", Sort.by("nope")) }

            val slice = repo.sliceOfCategory("tools", PageRequest(1, 2, Sort.by("name")))
            assertEquals(listOf("a", "b"), slice.items.map { it.name }); assertTrue(slice.hasNext, "[$c] more rows follow")
            assertFalse(repo.sliceOfCategory("tools", PageRequest(2, 2, Sort.by("name"))).hasNext, "[$c] the last slice")

            assertEquals(4L, repo.countAll(), "[$c] a scalar count")
            assertEquals(30L, repo.maxPrice(), "[$c] a nullable scalar")
            assertEquals("d", repo.topName(), "[$c] a scalar string")
            assertEquals("a", repo.priceList().first()["name"], "[$c] rows as maps")
            assertEquals(15L, (repo.priceList()[2]["price"] as Number).toLong(), "[$c] the map's values are the database's")
            assertEquals(15L, repo.byName("b")!!.price, "[$c] a nullable entity")
            assertNull(repo.byName("zzz"), "[$c] no row is null")

            assertEquals(3, repo.raise("tools", 2), "[$c] @Modifying returns the changed rows")
            assertEquals(32L, repo.maxPrice(), "[$c] the update was applied")
            assertEquals(4L, repo.countAll(), "[$c] the update did not add rows")
        }
    }
}
