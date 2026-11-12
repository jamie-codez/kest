package store

import io.kest.core.*
import io.kest.orm.*
import io.kest.orm.mongo.mongo
import io.kest.orm.mysql.mysql
import io.kest.orm.postgres.postgres
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.*

@Entity("pg_items") data class PageItem(@Id @Generated val id: String? = null, val name: String, val status: String, val rank: Int, @DeleteDate val deletedAt: Instant? = null)

interface PageItemFinders : CrudRepository<PageItem, String> {
    fun findByStatus(status: String, pageable: Pageable): Page<PageItem>
    fun findByStatusOrderByRankAsc(status: String, pageable: Pageable): Slice<PageItem>
    fun findByStatus(status: String, sort: Sort): List<PageItem>
    fun findByRankGreaterThan(rank: Int, pageable: Pageable): List<PageItem>
}
@Repository("pg") interface PgPageItems : PageItemFinders
@Repository("my") interface MyPageItems : PageItemFinders
@Repository("mongo") interface MongoPageItems : PageItemFinders

class PaginationTest {
    private val opened = mutableListOf<Orm>()
    @AfterEach fun closePools() { opened.forEach { runCatching { it.close() } }; opened.clear() }

    @Test fun `pages, totals, stable order, sorting, slices, derived paged finders and rejected sorts, on every database`() {
        val orm = try {
            Orm { synchronize = true
                postgres("pg", env("PG_URL", "jdbc:postgresql://localhost:55432/kest"), env("PG_USER", "kest"), env("PG_PASSWORD", "kest"))
                mysql("my", env("MYSQL_URL", "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false"), env("MYSQL_USER", "root"), env("MYSQL_PASSWORD", "kest"))
                mongo("mongo", env("MONGO_URI", "mongodb://localhost:57017/?replicaSet=rs0"), database = "kest_page") }.also { opened += it; it.connection("pg").ping() }
        } catch (e: Exception) { assumeTrue(false, "databases not reachable"); return }
        for (c in listOf("pg", "my", "mongo")) {
            val repo: PageItemFinders = when (c) { "pg" -> PgPageItems_Impl(orm); "my" -> MyPageItems_Impl(orm); else -> MongoPageItems_Impl(orm) }
            orm.connection(c).let { s -> s.register(PageItem_Entity); s.delete(PageItem_Entity, Query.ALL, emptyArray()) }
            // 45 rows: 30 "open" with ranks that tie in pairs, 15 "closed"
            repo.saveAll((1..45).map { PageItem(name = "item%02d".format(it), status = if (it <= 30) "open" else "closed", rank = (it + 1) / 2) })

            val first = repo.findAll(PageRequest.of(1, 10, Sort.by("name")))
            assertEquals(45L, first.total, "[$c]"); assertEquals(5, first.pages); assertEquals(10, first.items.size); assertTrue(first.hasNext); assertFalse(first.hasPrevious)
            assertEquals((1..10).map { "item%02d".format(it) }, first.items.map { it.name }, "[$c] sorted ascending")
            val last = repo.findAll(PageRequest.of(5, 10, Sort.by("name"))); assertEquals(5, last.items.size, "[$c] a short last page"); assertEquals(45L, last.total); assertFalse(last.hasNext); assertTrue(last.hasPrevious)
            assertEquals(emptyList(), repo.findAll(PageRequest.of(6, 10, Sort.by("name"))).items, "[$c] past the end is empty, not an error"); assertEquals(45L, repo.findAll(PageRequest.of(6, 10)).total)
            assertEquals("item45", repo.findAll(PageRequest.of(1, 3, Sort.by("name").descending())).items.first().name, "[$c] descending")

            // every row once, in order, even when the sort key ties (ranks repeat): the id is the final tie-break
            val seen = (1..9).flatMap { repo.findAll(PageRequest.of(it, 5, Sort.by("rank"))).items.map { i -> i.id } }
            assertEquals(45, seen.size, "[$c]"); assertEquals(45, seen.toSet().size, "[$c] no row repeated or skipped between pages")

            // derived finders: page with total, slice without, list for one page, sort only
            val open = repo.findByStatus("open", PageRequest.of(2, 12, Sort.by("name")))
            assertEquals(30L, open.total, "[$c] the total counts only matching rows"); assertEquals(3, open.pages); assertEquals((13..24).map { "item%02d".format(it) }, open.items.map { it.name })
            assertEquals(30L, repo.findByStatus("open", PageRequest.of(3, 12)).let { it.items.size.let { n -> 24L + n } }, "[$c] the last page is short")
            val slice = repo.findByStatusOrderByRankAsc("closed", PageRequest.of(1, 10)); assertEquals(10, slice.items.size); assertTrue(slice.hasNext, "[$c] more exist")
            assertFalse(repo.findByStatusOrderByRankAsc("closed", PageRequest.of(2, 10)).hasNext, "[$c] 5 left on the second slice"); assertEquals(5, repo.findByStatusOrderByRankAsc("closed", PageRequest.of(2, 10)).items.size)
            assertEquals(listOf("item30", "item29"), repo.findByStatus("open", Sort.by("name").descending()).take(2).map { it.name }, "[$c] a Sort parameter")
            assertEquals(5, repo.findByRankGreaterThan(20, PageRequest.of(1, 5)).size, "[$c] a List with a Pageable is one page")

            // soft-deleted rows are not counted or returned
            repo.findByStatus("closed", Sort.by("name")).take(5).forEach { repo.deleteById(it.id!!) }
            val closed = repo.findByStatus("closed", PageRequest.of(1, 100)); assertEquals(10L, closed.total, "[$c] soft-deleted rows are left out"); assertEquals(10, closed.items.size)
            assertEquals(40L, repo.findAll(PageRequest.of(1, 5)).total)

            // bad input
            assertFailsWith<InvalidPagingException>("[$c]") { repo.findAll(PageRequest.of(1, 10, Sort.by("nope"))) }
            assertFailsWith<InvalidPagingException> { repo.findAll(PageRequest.of(1, 10, Sort.parse("name; drop table x"))) }
            assertFailsWith<InvalidPagingException> { PageRequest.of(0, 10) }; assertFailsWith<InvalidPagingException> { PageRequest.of(1, 0) }
            assertEquals("name,-rank", Sort.parse("name,-rank").toString()); assertEquals("-rank", Sort.parse("rank:desc").toString())
            assertEquals(1, repo.findAll(PageRequest.of(1, 1, Sort.by("rank").descending())).items.size)
        }
    }
}
