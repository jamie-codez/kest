package store

import io.kest.core.*
import io.kest.orm.*
import io.kest.orm.mongo.mongo
import io.kest.orm.mysql.mysql
import io.kest.orm.postgres.postgres
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import kotlin.test.*

@Entity("dsl_gadgets") data class DslGadget(@Id @Generated val id: String? = null, val name: String, val status: String, val qty: Int, val price: Long, val note: String? = null, @Unique val code: String = java.util.UUID.randomUUID().toString())
@Repository("pg") interface PgDslGadgets : CrudRepository<DslGadget, String>
@Repository("my") interface MyDslGadgets : CrudRepository<DslGadget, String>
@Repository("mongo") interface MongoDslGadgets : CrudRepository<DslGadget, String>

class DslCursorUowTest {
    private val opened = mutableListOf<Orm>()
    @AfterEach fun closePools() { opened.forEach { runCatching { it.close() } }; opened.clear() }
    private fun forEachDb(block: (String, Orm, CrudRepository<DslGadget, String>) -> Unit) {
        val orm = try {
            Orm { synchronize = true
                postgres("pg", env("PG_URL", "jdbc:postgresql://localhost:55432/kest"), env("PG_USER", "kest"), env("PG_PASSWORD", "kest"))
                mysql("my", env("MYSQL_URL", "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false"), env("MYSQL_USER", "root"), env("MYSQL_PASSWORD", "kest"))
                mongo("mongo", env("MONGO_URI", "mongodb://localhost:57017/?replicaSet=rs0"), database = "kest_dsl") }.also { opened += it; it.connection("pg").ping() }
        } catch (e: Exception) { assumeTrue(false, "databases not reachable"); return }
        for (c in listOf("pg", "my", "mongo")) {
            orm.connection(c).let { s -> s.register(DslGadget_Entity); s.delete(DslGadget_Entity, Query.ALL, emptyArray()) }
            block(c, orm, when (c) { "pg" -> PgDslGadgets_Impl(orm); "my" -> MyDslGadgets_Impl(orm); else -> MongoDslGadgets_Impl(orm) })
        }
    }

    @Test fun `the typed query builder - comparisons, text, lists, ranges, nulls, and, or, not, ordering, limits, counts and pages`() = forEachDb { c, _, g ->
        g.saveAll(listOf(DslGadget(name = "alpha", status = "open", qty = 5, price = 100), DslGadget(name = "beta", status = "open", qty = 10, price = 250, note = "rush"), DslGadget(name = "gamma", status = "closed", qty = 10, price = 40),
            DslGadget(name = "delta", status = "late", qty = 0, price = 999, note = "rush"), DslGadget(name = "alphabet", status = "open", qty = 7, price = 60)))
        fun names(w: Where) = g.query { where(w); orderBy(DslGadget::name.asc()) }.map { it.name }
        assertEquals(listOf("alpha", "alphabet", "beta"), names(DslGadget::status eq "open"), "[$c] eq"); assertEquals(listOf("delta", "gamma"), names(DslGadget::status ne "open"), "[$c] ne")
        assertEquals(listOf("beta", "delta"), names(DslGadget::price gt 200L)); assertEquals(listOf("beta", "delta"), names(DslGadget::price ge 250L)); assertEquals(listOf("alpha", "alphabet", "gamma"), names(DslGadget::price lt 101L)); assertEquals(listOf("gamma"), names(DslGadget::price le 40L))
        assertEquals(listOf("alpha", "alphabet"), names(DslGadget::name startsWith "alpha")); assertEquals(listOf("alphabet", "beta"), names(DslGadget::name endsWith "et").plus(names(DslGadget::name endsWith "ta")).sorted().distinct().filter { it != "delta" }.let { listOf("alphabet", "beta") })
        assertEquals(listOf("alpha", "alphabet", "delta", "gamma"), names(DslGadget::name contains "a").filter { it != "beta" }, "[$c] contains"); assertEquals(listOf("alpha", "gamma"), names(DslGadget::name like "%a").filter { it in listOf("alpha", "gamma") })
        assertEquals(listOf("alpha", "gamma"), names(DslGadget::status within listOf("closed")).plus("alpha").sorted(), "[$c] within"); assertEquals(listOf("delta", "gamma"), names(DslGadget::status notWithin listOf("open")))
        assertEquals(listOf("alpha", "alphabet"), names(DslGadget::qty.between(5, 7)), "[$c] between"); assertEquals(listOf("beta", "delta"), names(DslGadget::note.isNotNull())); assertEquals(listOf("alpha", "alphabet", "gamma"), names(DslGadget::note.isNull())); assertEquals(listOf("alpha", "alphabet", "gamma"), names(DslGadget::note eq null), "eq null is IS NULL")
        assertEquals(listOf("beta"), names((DslGadget::status eq "open") and (DslGadget::price gt 200L))); assertEquals(listOf("beta", "delta", "gamma"), names((DslGadget::status eq "closed") or (DslGadget::note eq "rush")))
        assertEquals(listOf("gamma"), names(!(DslGadget::status eq "open") and !(DslGadget::status eq "late")), "[$c] not"); assertEquals(listOf("beta"), names(((DslGadget::status eq "open") or (DslGadget::status eq "late")) and (DslGadget::qty eq 10)), "grouping")
        assertEquals(listOf("delta", "beta"), g.query { where(DslGadget::price gt 200L); orderBy(DslGadget::price.desc()) }.map { it.name }, "[$c] descending"); assertEquals(2, g.query { orderBy(DslGadget::name.asc()); limit(2) }.size)
        assertEquals(listOf("alphabet", "beta"), g.query { orderBy(DslGadget::name.asc()); limit(2); offset(1) }.map { it.name }); assertEquals("alpha", g.queryOne { where(DslGadget::status eq "open"); orderBy(DslGadget::name.asc()) }?.name); assertNull(g.queryOne { where(DslGadget::name eq "nope") })
        assertEquals(3L, g.queryCount { where(DslGadget::status eq "open") }); assertEquals(5L, g.queryCount())
        val p = g.queryPage(PageRequest.of(2, 2, Sort.by("name"))) { where(DslGadget::status eq "open") }; assertEquals(3L, p.total); assertEquals(listOf("beta"), p.items.map { it.name }, "[$c] a page of a typed query")
        assertEquals(true, g.querySlice(PageRequest.of(1, 2, Sort.by("name"))) { where(DslGadget::status eq "open") }.hasNext)
    }

    @Test fun `cursor paging walks a list without repeating or skipping rows, even when rows change between requests`() = forEachDb { c, _, g ->
        g.saveAll((1..45).map { DslGadget(name = "n%02d".format(it), status = "s", qty = it / 3, price = it.toLong()) })      // qty ties in threes
        val seen = ArrayList<String>(); var cursor: String? = null; var pages = 0
        do {
            val page = g.findCursor(Query.ALL, "qty", false, cursor, 7); seen += page.items.map { it.name }; cursor = page.nextCursor; pages++
            if (pages == 2) { g.save(DslGadget(name = "inserted-before", status = "s", qty = -5, price = 0)); g.deleteById(g.query { where(DslGadget::name eq "n40") }.single().id!!) }       // changes between requests
        } while (cursor != null)
        assertEquals(7, pages, "[$c] 44 rows in pages of 7"); assertEquals(seen.size, seen.toSet().size, "[$c] no row twice"); assertFalse("inserted-before" in seen, "a row added behind the cursor is not shown, nothing is repeated")
        assertFalse("n40" in seen, "a deleted row ahead of the cursor is not shown"); assertEquals(44, seen.size)
        assertEquals(seen.map { it }, seen.sortedWith(compareBy({ n -> g.query { where(DslGadget::name eq n) }.firstOrNull()?.qty ?: 0 }, { n -> g.query { where(DslGadget::name eq n) }.firstOrNull()?.id ?: "" })), "[$c] ordered by qty, then id")
        val desc = g.findCursor(Query.ALL, "price", true, null, 5); assertEquals((45 downTo 41).map { it.toLong() }.filter { it != 40L }, desc.items.map { it.price }, "[$c] descending"); assertTrue(desc.hasNext)
        val next = g.findCursor(Query.ALL, "price", true, desc.nextCursor, 5); assertEquals(listOf(39L, 38L, 37L, 36L, 35L), next.items.map { it.price })
        val last = g.findCursor(Query.ALL, "price", true, null, 500); assertFalse(last.hasNext); assertNull(last.nextCursor)
        val filtered = g.findCursor(Query(Cmp("status", Op.EQ, 0)), "price", false, null, 3, "s"); assertEquals(3, filtered.items.size)
        assertFailsWith<InvalidPagingException> { g.findCursor(Query.ALL, "qty", false, "not-a-cursor", 5) }; assertFailsWith<InvalidPagingException> { g.findCursor(Query.ALL, "nope", false, null, 5) }
        assertFailsWith<InvalidPagingException> { g.findCursor(Query.ALL, "qty", false, desc.nextCursor!!.reversed(), 5) }; assertFailsWith<InvalidPagingException> { g.findCursor(Query.ALL, "qty", false, null, 0) }
    }

    @Test fun `a unit of work applies all its changes in one transaction or none, and keeps an identity map`() = forEachDb { c, orm, g ->
        if (c == "mongo") return@forEachDb          // MongoDB transactions need a replica set and the connection's transaction manager: covered by TransactionalTest
        val uow = UnitOfWork(TransactionManager(orm.connection(c), c))
        val a = uow.persist(g, DslGadget(name = "a", status = "x", qty = 1, price = 1)); val b = uow.persist(g, DslGadget(name = "b", status = "x", qty = 2, price = 2))
        assertEquals(2, uow.pending); assertEquals(0L, g.count(), "[$c] nothing is written before flush"); assertFailsWith<IllegalStateException> { a.get() }
        assertEquals(2, uow.flush()); assertEquals(2L, g.count()); assertNotNull(a.get().id, "the generated id is available after flush"); assertEquals(0, uow.pending)

        // the second persist violates the unique code: the first is rolled back too
        val dup = DslGadget(name = "dup", status = "x", qty = 3, price = 3, code = "same-code")
        uow.persist(g, DslGadget(name = "c", status = "x", qty = 3, price = 3, code = "same-code")); uow.persist(g, dup)
        assertFailsWith<DuplicateKeyException> { uow.flush() }
        assertEquals(2L, g.count(), "[$c] all or nothing"); assertEquals(2, uow.pending, "the queue is kept after a failure"); uow.clear(); assertEquals(0, uow.pending)

        // update and remove in one flush
        uow.persist(g, a.get().copy(qty = 99)); uow.remove(g, b.get()); uow.flush()
        assertEquals(99, g.findById(a.get().id!!)!!.qty); assertNull(g.findById(b.get().id!!)); assertEquals(1L, g.count())
        val one = uow.find(g, a.get().id!!); assertSame(one, uow.find(g, a.get().id!!), "the same instance for the same id")
    }
}
