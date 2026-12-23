package store

import io.kest.core.*
import io.kest.orm.*
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.*

enum class Tier { FREE, PAID }

@Entity("select_accounts") data class SelectAccount(
    @Id @Generated val id: String? = null,
    val name: String,
    val email: String,
    @Column(select = false) val passwordHash: String? = null,      // not loaded by whole-entity reads, but a named column is
    val tier: Tier = Tier.FREE,
    val score: Int = 0,
    @DeleteDate val deletedAt: Instant? = null,
)

// The same derived methods on each connection: the processor generates an implementation per repository interface.
@Repository("pg") interface PgAccounts : CrudRepository<SelectAccount, String> {
    @Select("name", "email") fun findByTier(tier: Tier): List<Projection<SelectAccount>>
    @Select("name", "passwordHash") fun findOneByEmail(email: String): Projection<SelectAccount>?
    @Select("name") fun findByTier(tier: Tier, page: Pageable): Page<Projection<SelectAccount>>
    @Select("name", "score") fun findByTierOrderByScoreDesc(tier: Tier): List<Projection<SelectAccount>>
}
@Repository("my") interface MyAccounts : CrudRepository<SelectAccount, String> {
    @Select("name", "email") fun findByTier(tier: Tier): List<Projection<SelectAccount>>
    @Select("name", "passwordHash") fun findOneByEmail(email: String): Projection<SelectAccount>?
    @Select("name") fun findByTier(tier: Tier, page: Pageable): Page<Projection<SelectAccount>>
    @Select("name", "score") fun findByTierOrderByScoreDesc(tier: Tier): List<Projection<SelectAccount>>
}
@Repository("mongo") interface MongoAccounts : CrudRepository<SelectAccount, String> {
    @Select("name", "email") fun findByTier(tier: Tier): List<Projection<SelectAccount>>
    @Select("name", "passwordHash") fun findOneByEmail(email: String): Projection<SelectAccount>?
    @Select("name") fun findByTier(tier: Tier, page: Pageable): Page<Projection<SelectAccount>>
    @Select("name", "score") fun findByTierOrderByScoreDesc(tier: Tier): List<Projection<SelectAccount>>
}


// A relation condition in a selection: the parent's columns are read, filtered by the children (PostgreSQL only: the relation entities are pinned to it).
@Entity("sel_companies", connection = "pg") data class SelCompany(
    @Id @Generated val id: String? = null, val name: String,
    @OneToMany(SelStaff::class, "companyId") val staff: List<SelStaff> = emptyList(),
)
@Entity("sel_staff", connection = "pg") data class SelStaff(@Id @Generated val id: String? = null, val companyId: String, val name: String, val role: String)
@Repository("pg") interface PgSelCompanies : CrudRepository<SelCompany, String> {
    @Select("name") fun findByStaffRole(role: String): List<Projection<SelCompany>>
}
@Repository("pg") interface PgSelStaff : CrudRepository<SelStaff, String>

class ColumnSelectionTest {
    private val opened = mutableListOf<Orm>()
    @AfterEach fun closePools() { opened.forEach { runCatching { it.close() } }; opened.clear() }

    private fun forEachDb(block: (String, CrudRepository<SelectAccount, String>, Any) -> Unit) {
        val orm = try {
            Orm { synchronize = true
                postgres("pg", env("PG_URL", "jdbc:postgresql://localhost:55432/kest"), env("PG_USER", "kest"), env("PG_PASSWORD", "kest"))
                mysql("my", env("MYSQL_URL", "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false"), env("MYSQL_USER", "root"), env("MYSQL_PASSWORD", "kest"))
                mongo("mongo", env("MONGO_URI", "mongodb://localhost:57017/?replicaSet=rs0"), database = "kest_select") }.also { opened += it; it.connection("pg").ping() }
        } catch (e: Exception) { assumeTrue(false, "databases not reachable"); return }
        for (c in listOf("pg", "my", "mongo")) {
            orm.connection(c).let { s -> s.register(SelectAccount_Entity); s.delete(SelectAccount_Entity, Query.ALL, emptyArray()) }
            val (repo, derived) = when (c) {
                "pg" -> PgAccounts_Impl(orm) to PgAccounts_Impl(orm)
                "my" -> MyAccounts_Impl(orm) to MyAccounts_Impl(orm)
                else -> MongoAccounts_Impl(orm) to MongoAccounts_Impl(orm)
            }
            block(c, repo, derived)
        }
    }

    private fun seed(g: CrudRepository<SelectAccount, String>) {
        g.saveAll(listOf(
            SelectAccount(name = "ada", email = "ada@x.io", passwordHash = "h-ada", tier = Tier.PAID, score = 9),
            SelectAccount(name = "bo", email = "bo@x.io", passwordHash = "h-bo", tier = Tier.PAID, score = 4),
            SelectAccount(name = "cy", email = "cy@x.io", passwordHash = "h-cy", tier = Tier.FREE, score = 7),
            SelectAccount(name = "di", email = "di@x.io", passwordHash = "h-di", tier = Tier.PAID, score = 1),
        ))
    }

    @Test fun `a selection reads only the named columns, typed as the entity reads them`() = forEachDb { c, g, _ ->
        seed(g)
        val rows = g.findSelected(SelectAccount::name, SelectAccount::email) { where(SelectAccount::tier eq Tier.PAID); orderBy(SelectAccount::name.asc()) }
        assertEquals(listOf("ada", "bo", "di"), rows.map { it[SelectAccount::name] }, "[$c] the rows that match, in order")
        assertEquals("ada@x.io", rows.first()[SelectAccount::email], "[$c] a named column has its value")
        assertTrue(SelectAccount::score !in rows.first() && SelectAccount::tier !in rows.first(), "[$c] unnamed columns are not read")
        assertFailsWith<OrmException>("[$c] an unselected column throws") { rows.first()[SelectAccount::score] }
    }

    @Test fun `a select = false column is read when it is named, and is hidden from whole-entity reads on SQL`() = forEachDb { c, g, _ ->
        seed(g)
        assertEquals("h-ada", g.findSelectedOne(SelectAccount::passwordHash) { where(SelectAccount::name eq "ada") }?.get(SelectAccount::passwordHash), "[$c] named")
        // select = false is a SQL flag: MongoDB ignores it, so the hidden column is only hidden on the SQL connections
        if (c != "mongo") {
            assertNull(g.query { where(SelectAccount::name eq "ada") }.single().passwordHash, "[$c] a whole entity does not load it")
            assertNull(g.findById(g.query { where(SelectAccount::name eq "ada") }.single().id!!)?.passwordHash, "[$c] findById does not load it")
        }
    }

    @Test fun `a selected enum comes back as the enum, and the id, one row and by-id reads honour the selection`() = forEachDb { c, g, _ ->
        seed(g)
        val ada = g.query { where(SelectAccount::name eq "ada") }.single()
        assertEquals(Tier.PAID, g.findSelectedById(ada.id!!, SelectAccount::tier)?.get(SelectAccount::tier), "[$c] by id, typed")
        assertNull(g.findSelectedById("missing-id", SelectAccount::name), "[$c] no row")
        assertEquals("cy", g.findSelectedOne(SelectAccount::name) { where(SelectAccount::tier eq Tier.FREE) }?.get(SelectAccount::name), "[$c] first match")
        assertNull(g.findSelectedOne(SelectAccount::name) { where(SelectAccount::score gt 100) }, "[$c] none")
    }

    @Test fun `pages, slices and cursors of a selection read the same rows as the whole-entity ones`() = forEachDb { c, g, _ ->
        seed(g)
        val page = g.findSelectedPage(PageRequest.of(1, 2, Sort.by("name")), SelectAccount::name) { where(SelectAccount::tier eq Tier.PAID) }
        assertEquals(3L, page.total, "[$c] total")
        assertEquals(listOf("ada", "bo"), page.items.map { it[SelectAccount::name] }, "[$c] the first page")
        assertEquals(listOf("di"), g.findSelectedPage(PageRequest.of(2, 2, Sort.by("name")), SelectAccount::name) { where(SelectAccount::tier eq Tier.PAID) }.items.map { it[SelectAccount::name] })
        assertTrue(g.findSelectedSlice(PageRequest.of(1, 2, Sort.by("name")), SelectAccount::name) { where(SelectAccount::tier eq Tier.PAID) }.hasNext, "[$c] a slice knows there is more")
        val seen = ArrayList<String>(); var cursor: String? = null
        do {
            val p = g.findSelectedCursor(SelectAccount::score, size = 2, after = cursor, descending = false, SelectAccount::name)
            seen += p.items.map { it[SelectAccount::name] }; cursor = p.nextCursor
        } while (cursor != null)
        assertEquals(listOf("di", "bo", "cy", "ada"), seen, "[$c] a cursor walks the rows in the sort order, read through the selection")
    }

    @Test fun `a soft-deleted row is left out of a selection`() = forEachDb { c, g, _ ->
        seed(g)
        g.deleteById(g.query { where(SelectAccount::name eq "bo") }.single().id!!)
        assertEquals(listOf("ada", "cy", "di"), g.findSelected(SelectAccount::name) { orderBy(SelectAccount::name.asc()) }.map { it[SelectAccount::name] }, "[$c] scoped like entities")
    }

    @Test fun `derived methods can return a selection, as a list, a page, or one row`() = forEachDb { c, g, d ->
        seed(g)
        val paid = when (d) {
            is PgAccounts -> d.findByTier(Tier.PAID)
            is MyAccounts -> d.findByTier(Tier.PAID)
            else -> (d as MongoAccounts).findByTier(Tier.PAID)
        }
        assertEquals(setOf("ada", "bo", "di"), paid.map { it[SelectAccount::name] }.toSet(), "[$c] a derived list")
        assertEquals("ada@x.io", paid.first { it[SelectAccount::name] == "ada" }[SelectAccount::email])
        val one = when (d) { is PgAccounts -> d.findOneByEmail("cy@x.io"); is MyAccounts -> d.findOneByEmail("cy@x.io"); else -> (d as MongoAccounts).findOneByEmail("cy@x.io") }
        assertEquals("h-cy", one?.get(SelectAccount::passwordHash), "[$c] a derived one, with a select = false column")
        val byScore = when (d) { is PgAccounts -> d.findByTierOrderByScoreDesc(Tier.PAID); is MyAccounts -> d.findByTierOrderByScoreDesc(Tier.PAID); else -> (d as MongoAccounts).findByTierOrderByScoreDesc(Tier.PAID) }
        assertEquals(listOf("ada", "bo", "di"), byScore.map { it[SelectAccount::name] }, "[$c] a derived sort")
        val pageOut = when (d) { is PgAccounts -> d.findByTier(Tier.PAID, PageRequest.of(1, 2, Sort.by("name"))); is MyAccounts -> d.findByTier(Tier.PAID, PageRequest.of(1, 2, Sort.by("name"))); else -> (d as MongoAccounts).findByTier(Tier.PAID, PageRequest.of(1, 2, Sort.by("name"))) }
        assertEquals(3L, pageOut.total, "[$c] a derived page")
        assertEquals(listOf("ada", "bo"), pageOut.items.map { it[SelectAccount::name] })
    }

    @Test fun `the typed reads take a column list, and return projections of those columns`() = forEachDb { c, g, _ ->
        seed(g)
        val ada = g.query { where(SelectAccount::name eq "ada") }.single()
        assertEquals("ada@x.io", g.findById(ada.id!!, listOf("name", "email"))?.get(SelectAccount::email), "[$c] findById with columns")
        assertNull(g.findById("missing-id", listOf("name")), "[$c] findById with columns: no row")
        assertEquals(4, g.findAll(listOf("name")).size, "[$c] findAll with columns")
        assertEquals(listOf("di", "bo", "cy", "ada"), g.findAll(Sort.by("score"), listOf("name")).map { it[SelectAccount::name] }, "[$c] findAll with a sort and columns")
        val page = g.findAll(PageRequest.of(1, 2, Sort.by("name")), listOf("name"))
        assertEquals(listOf("ada", "bo"), page.items.map { it[SelectAccount::name] }, "[$c] findAll with a page and columns")
        assertEquals(4L, page.total, "[$c] its total")
        assertFalse(SelectAccount::email in g.findAll(listOf("name")).first(), "[$c] unnamed columns are not read")
    }

    @Test fun `the typed reads take property references, the same as the column names`() = forEachDb { c, g, _ ->
        seed(g)
        val ada = g.query { where(SelectAccount::name eq "ada") }.single()
        assertEquals("ada@x.io", g.findById(ada.id!!, SelectAccount::name, SelectAccount::email)?.get(SelectAccount::email), "[$c] findById with property references")
        assertNull(g.findById("missing-id", SelectAccount::name), "[$c] findById with property references: no row")
        assertEquals(4, g.findAll(SelectAccount::name).size, "[$c] findAll with property references")
        assertEquals(listOf("di", "bo", "cy", "ada"), g.findAll(Sort.by(SelectAccount::score), listOf("name")).map { it[SelectAccount::name] }, "[$c] a sort by a property reference")
        val page = g.findAll(PageRequest.of(1, 2, Sort.by(SelectAccount::name)), SelectAccount::name)
        assertEquals(listOf("ada", "bo"), page.items.map { it[SelectAccount::name] }, "[$c] a page with property references")
        assertEquals(4L, page.total, "[$c] its total")
        assertFalse(SelectAccount::email in g.findAll(SelectAccount::name).first(), "[$c] unnamed properties are not read")
    }

    @Test fun `a whole-entity read refuses a selection instead of ignoring it`() = forEachDb { c, g, _ ->
        seed(g)
        assertFailsWith<OrmException>("[$c] findWhere with a select") { g.findWhere(Query(select = listOf("name"))) }
    }

    @Test fun `a selection filtered by a relation reads the parent columns for the parents that have a matching child`() {
        val orm = try { Orm { synchronize = true; postgres("pg", env("PG_URL", "jdbc:postgresql://localhost:55432/kest"), env("PG_USER", "kest"), env("PG_PASSWORD", "kest")) }.also { opened += it; it.connection("pg").ping() } }
            catch (e: Exception) { assumeTrue(false, "databases not reachable"); return }
        orm.connection("pg").let { s -> s.register(SelCompany_Entity); s.register(SelStaff_Entity); s.delete(SelStaff_Entity, Query.ALL, emptyArray()); s.delete(SelCompany_Entity, Query.ALL, emptyArray()) }
        val companies = PgSelCompanies_Impl(orm); val staff = PgSelStaff_Impl(orm)
        val acme = companies.save(SelCompany(name = "acme")); val zen = companies.save(SelCompany(name = "zen")); companies.save(SelCompany(name = "idle"))
        staff.saveAll(listOf(SelStaff(companyId = acme.id!!, name = "ann", role = "dev"), SelStaff(companyId = acme.id!!, name = "bob", role = "sales"), SelStaff(companyId = zen.id!!, name = "cy", role = "dev")))
        assertEquals(listOf("acme", "zen"), companies.findByStaffRole("dev").map { it[SelCompany::name] }.sorted(), "the companies with a developer, reading only the name")
        assertEquals(emptyList(), companies.findByStaffRole("legal").map { it[SelCompany::name] }, "no match")
    }
}
