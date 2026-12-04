package store

import io.kest.core.PageRequest
import io.kest.orm.*
import io.kest.orm.mongo.mongo
import io.kest.orm.mysql.mysql
import io.kest.orm.postgres.PostgresDialect
import io.kest.orm.sql.SqlDatastore
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import kotlin.test.*

// ---- the owner of accounts, and the accounts: the relation lets queryWith load them in one batch
@Entity("qr_owners") data class QrOwner(
    @Id @Generated val id: String? = null, val name: String,
    @OneToMany(QrAccount::class, "ownerId") val accounts: List<QrAccount> = emptyList(),
)
@Entity("qr_accounts") data class QrAccount(
    @Id @Generated val id: String? = null, val ownerId: String = "", val holder: String, val balance: Long,
)

@Repository("pg") interface QrPgOwners : CrudRepository<QrOwner, String>
@Repository("my") interface QrMyOwners : CrudRepository<QrOwner, String>
@Repository("mongo") interface QrMongoOwners : CrudRepository<QrOwner, String>
@Repository("pg") interface QrPgAccounts : CrudRepository<QrAccount, String>
@Repository("my") interface QrMyAccounts : CrudRepository<QrAccount, String>
@Repository("mongo") interface QrMongoAccounts : CrudRepository<QrAccount, String>

class QueryToolsTest {
    companion object {
        lateinit var orm: Orm
        var up = false
        @BeforeAll @JvmStatic fun connect() {
            up = try {
                orm = Orm {
                    synchronize = true
                    postgres("pg"); mysql("my", env("MYSQL_URL", "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false"), env("MYSQL_USER", "root"), env("MYSQL_PASSWORD", "kest"))
                    mongo("mongo", env("MONGO_URI", "mongodb://localhost:57017/?replicaSet=rs0"), database = "kest_qr")
                }
                true
            } catch (e: Exception) { println("databases not reachable, skipping: ${e.message}"); false }
        }
        private fun Orm.Builder.postgres(name: String) = add(SqlDatastore.create(name, PostgresDialect, env("PG_URL", "jdbc:postgresql://localhost:55432/kest"), env("PG_USER", "kest"), env("PG_PASSWORD", "kest")))
    }
    private fun need() = assumeTrue(up, "databases not reachable")

    private class Repos(val owners: CrudRepository<QrOwner, String>, val accounts: CrudRepository<QrAccount, String>)
    private fun repos(conn: String) = when (conn) {
        "pg" -> Repos(QrPgOwners_Impl(orm), QrPgAccounts_Impl(orm))
        "my" -> Repos(QrMyOwners_Impl(orm), QrMyAccounts_Impl(orm))
        else -> Repos(QrMongoOwners_Impl(orm), QrMongoAccounts_Impl(orm))
    }
    private fun clean(conn: String) {
        val s = orm.connection(conn)
        listOf<EntityMeta<*>>(QrAccount_Entity, QrOwner_Entity).forEach { s.register(it); s.delete(it, Query.ALL, emptyArray()) }
    }

    /** Two owners, four accounts: ann holds 100 and 20, bob 500, cy 5 (cy is owned by the second owner). */
    private fun seed(r: Repos): Pair<String, String> {
        val ann = r.owners.save(QrOwner(name = "ann")); val bob = r.owners.save(QrOwner(name = "bob"))
        r.accounts.save(QrAccount(ownerId = ann.id!!, holder = "ann", balance = 100))
        r.accounts.save(QrAccount(ownerId = ann.id!!, holder = "ann", balance = 20))
        r.accounts.save(QrAccount(ownerId = bob.id!!, holder = "bob", balance = 500))
        r.accounts.save(QrAccount(ownerId = bob.id!!, holder = "cy", balance = 5))
        return ann.id!! to bob.id!!
    }

    @Test fun `query runner - raw SQL, a transaction controlled step by step, rollback, rollback-only, and release`() {
        need()
        for (conn in listOf("pg", "my")) {
            val r = repos(conn); clean(conn)
            seed(r)
            val annAccount = r.accounts.query { where(QrAccount::holder eq "ann") }.first { it.balance == 100L }
            val runner = orm.queryRunner(conn)
            try {
                assertFalse(runner.isConnected, "[$conn] nothing taken yet")

                val rows = runner.query("select holder, balance from qr_accounts where balance >= ? order by balance", listOf(50L))
                assertEquals(listOf(100L, 500L), rows.map { (it["balance"] as Number).toLong() }, "[$conn] raw query with a parameter")
                assertTrue(runner.isConnected, "[$conn] the first query took the connection")

                // a transaction that is rolled back leaves nothing behind
                runner.startTransaction()
                assertTrue(runner.isTransactionActive)
                runner.onConnection { r.accounts.save(annAccount.copy(balance = 1)) }
                runner.rollbackTransaction()
                assertEquals(100L, r.accounts.findById(annAccount.id!!)!!.balance, "[$conn] rolled back")

                // a committed transaction keeps raw and repository writes together
                runner.startTransaction(Isolation.SERIALIZABLE)
                runner.onConnection { r.accounts.save(annAccount.copy(balance = 80)) }
                val changed = runner.execute("update qr_accounts set balance = balance + ? where holder = ?", listOf(5L, "cy"))
                assertEquals(1L, changed, "[$conn] execute returns the changed row count")
                runner.commitTransaction()
                assertFalse(runner.isTransactionActive)
                assertEquals(80L, r.accounts.findById(annAccount.id!!)!!.balance, "[$conn] committed")
                assertEquals(10L, r.accounts.query { where(QrAccount::holder eq "cy") }.single().balance, "[$conn] the raw update was committed too")

                // marked rollback-only: the commit rolls back and says so
                runner.startTransaction()
                runner.onConnection {
                    r.accounts.save(annAccount.copy(balance = 999))
                    orm.connection(conn).setRollbackOnly()
                }
                assertFailsWith<UnexpectedRollbackException>("[$conn] rollback-only") { runner.commitTransaction() }
                assertEquals(80L, r.accounts.findById(annAccount.id!!)!!.balance, "[$conn] the rollback-only transaction was undone")

                // misuse is reported, not silently ignored
                assertFailsWith<IllegalTransactionStateException>("[$conn] commit without a transaction") { runner.commitTransaction() }
                runner.startTransaction()
                assertFailsWith<IllegalTransactionStateException>("[$conn] a second start") { runner.startTransaction() }
                runner.rollbackTransaction()

                // release rolls back what is still open, and the runner cannot be used afterwards
                runner.startTransaction()
                runner.onConnection { r.accounts.save(annAccount.copy(balance = 7)) }
                runner.release()
                assertFalse(runner.isConnected)
                assertEquals(80L, r.accounts.findById(annAccount.id!!)!!.balance, "[$conn] release rolled back the open transaction")
                assertFails("[$conn] a released runner refuses calls") { runner.query("select 1") }
                runner.release()                                                  // releasing twice is harmless
            } finally { runner.release() }
        }
    }

    @Test fun `query runner - a repository call without a transaction still runs on the held connection`() {
        need()
        for (conn in listOf("pg", "my")) {
            val r = repos(conn); clean(conn)
            seed(r)
            val runner = orm.queryRunner(conn)
            try {
                val saved = runner.onConnection { r.owners.save(QrOwner(name = "dee")) }
                assertNotNull(r.owners.findById(saved.id!!), "[$conn] committed by its own transaction on the held connection")
                assertEquals(
                    listOf("dee"),
                    runner.query("select name from qr_owners where name = ?", listOf("dee")).map { it["name"] },
                    "[$conn] raw SQL sees it on the same connection",
                )
            } finally { runner.release() }
        }
    }

    @Test fun `query runner is not offered by MongoDB`() {
        need()
        assertFailsWith<OrmException> { orm.queryRunner("mongo") }
    }

    @Test fun `query builder - andWhere and orWhere, addOrderBy, take and skip, getManyAndCount, getOneOrFail and queryWith`() {
        need()
        for (conn in listOf("pg", "my", "mongo")) {
            val r = repos(conn); clean(conn)
            seed(r)

            assertEquals(
                listOf("ann", "ann", "bob"),
                r.accounts.query { where(QrAccount::holder eq "ann"); orWhere(QrAccount::balance gt 400L) }.map { it.holder }.sorted(),
                "[$conn] orWhere adds to the condition",
            )
            assertEquals(
                listOf(100L, 20L),
                r.accounts.query { where(QrAccount::balance gt 10L); andWhere(QrAccount::holder eq "ann") }.map { it.balance }.sorted().reversed(),
                "[$conn] andWhere narrows it",
            )
            assertEquals(
                listOf(100L, 20L, 500L, 5L),
                r.accounts.query { orderBy(QrAccount::holder.asc()); addOrderBy(QrAccount::balance.desc()) }.map { it.balance },
                "[$conn] addOrderBy orders by the second key within the first",
            )

            val (page, total) = r.accounts.queryManyAndCount { orderBy(QrAccount::balance.asc()); skip(1); take(2) }
            assertEquals(listOf(20L, 100L), page.map { it.balance }, "[$conn] skip and take page the rows")
            assertEquals(4L, total, "[$conn] the total ignores the paging")

            assertEquals("bob", r.accounts.queryOneOrFail { where(QrAccount::balance eq 500L) }.holder)
            assertFailsWith<EntityNotFoundException>("[$conn] no row matched") { r.accounts.queryOneOrFail { where(QrAccount::holder eq "zed") } }

            val owners = r.owners.queryWith("accounts") { orderBy(QrOwner::name.asc()) }
            assertEquals(
                listOf("ann" to 2, "bob" to 2),
                owners.map { it.name to it.accounts.size },
                "[$conn] queryWith loads the relation for the matching rows",
            )
        }
    }

    @Test fun `query builder joins - innerJoin filters on one related row, leftJoinAndSelect loads the relation, also when paged`() {
        need()
        for (conn in listOf("pg", "my", "mongo")) {
            val r = repos(conn); clean(conn)
            seed(r)

            // one related row must satisfy both conditions: nobody has an account over 50 that is also held by "cy" (two rows do, neither is both)
            assertEquals(
                emptyList<String>(),
                r.owners.query { innerJoin(QrOwner::accounts, (QrAccount::balance gt 50L) and (QrAccount::holder eq "cy")) }.map { it.name },
                "[$conn] one related row matches all of the condition",
            )
            assertEquals(
                listOf("ann", "bob"),
                r.owners.query { innerJoin(QrOwner::accounts, QrAccount::balance gt 50L); orderBy(QrOwner::name.asc()) }.map { it.name },
                "[$conn] innerJoin keeps the owners with a matching account",
            )
            assertEquals(
                listOf("bob"),
                r.owners.query { innerJoin(QrOwner::accounts, QrAccount::balance gt 400L) }.map { it.name },
                "[$conn] only bob has an account over 400",
            )

            val loaded = r.owners.query { innerJoin(QrOwner::accounts, QrAccount::balance gt 400L); leftJoinAndSelect(QrOwner::accounts) }
            assertEquals(listOf("bob" to 2), loaded.map { it.name to it.accounts.size }, "[$conn] the matched owner comes with all its accounts")

            val one = r.owners.queryOne { where(QrOwner::name eq "ann"); leftJoinAndSelect(QrOwner::accounts) }
            assertEquals(2, one!!.accounts.size, "[$conn] queryOne loads the relation")

            val (page, total) = r.owners.queryManyAndCount { orderBy(QrOwner::name.asc()); take(1); leftJoinAndSelect(QrOwner::accounts) }
            assertEquals(listOf("ann" to 2), page.map { it.name to it.accounts.size }, "[$conn] a paged query loads the relation")
            assertEquals(2L, total, "[$conn] the total ignores the paging")

            val paged = r.owners.queryPage(PageRequest(1, 1)) { orderBy(QrOwner::name.asc()); leftJoinAndSelect(QrOwner::accounts) }
            assertEquals(listOf(2), paged.items.map { it.accounts.size }, "[$conn] queryPage loads the relation into its items")
        }
    }

    @Test fun `query builder grouping - groupBy, aggregates, having and orderBy on the output names`() {
        need()
        for (conn in listOf("pg", "my")) {
            val r = repos(conn); clean(conn)
            seed(r)

            val byHolder = r.accounts.queryRaw {
                groupBy(QrAccount::holder); select("n", countAll()); select("total", QrAccount::balance.sum()); orderBy("holder")
            }
            assertEquals(
                listOf(Triple("ann", 2L, 120L), Triple("bob", 1L, 500L), Triple("cy", 1L, 5L)),
                byHolder.map { Triple(it["holder"] as String, (it["n"] as Number).toLong(), (it["total"] as Number).toLong()) },
                "[$conn] one row per group, with its count and its total",
            )

            // having keeps the groups whose total passes the bound (cy's 5 does not)
            assertEquals(
                listOf("ann", "bob"),
                r.accounts.queryRaw {
                    groupBy(QrAccount::holder); select("total", QrAccount::balance.sum()); having(QrAccount::balance.sum() gt 100L); orderBy("holder")
                }.map { it["holder"] as String },
                "[$conn] having on an aggregate",
            )

            // where runs before the grouping: cy's 5 is gone, so only ann has more than one row
            val busy = r.accounts.queryRaw {
                where(QrAccount::balance gt 10L); groupBy(QrAccount::holder); select("n", countAll()); having(countAll() gt 1L)
            }
            assertEquals(listOf("ann" to 2L), busy.map { (it["holder"] as String) to (it["n"] as Number).toLong() }, "[$conn] where, then groupBy and having")

            val top = r.accounts.queryRaw {
                groupBy(QrAccount::holder); select("total", QrAccount::balance.sum()); orderBy("total", desc = true); take(1)
            }
            assertEquals("bob", top.single()["holder"], "[$conn] the largest total first, limited")
        }

        // MongoDB has no grouped query yet: it says so instead of answering wrongly
        assertFailsWith<OrmException>("[mongo] grouped queries are refused") {
            repos("mongo").accounts.queryRaw { groupBy(QrAccount::holder); select("n", countAll()) }
        }
    }
}
