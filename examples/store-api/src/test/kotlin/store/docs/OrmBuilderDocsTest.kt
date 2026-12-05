package store.docs

import io.kest.orm.*
import store.env
import io.kest.orm.postgres.PostgresDialect
import io.kest.orm.sql.SqlDatastore
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import kotlin.test.*

// The query builder and query runner examples in website/content/data/orm.mdx, run as tests. The connection is named "main" as on the page.

@Entity("doc_orders") data class Order(@Id @Generated val id: String? = null, val customerId: String = "", val status: String, val total: Long, val createdAt: Long = 0)
@Entity("doc_owners") data class Owner(@Id @Generated val id: String? = null, val name: String, @OneToMany(Account::class, "ownerId") val accounts: List<Account> = emptyList())
@Entity("doc_accounts") data class Account(@Id @Generated val id: String? = null, val ownerId: String = "", val holder: String, val balance: Long)

@Repository("main") interface Orders : CrudRepository<Order, String>
@Repository("main") interface Owners : CrudRepository<Owner, String>
@Repository("main") interface Accounts : CrudRepository<Account, String>

class OrmBuilderDocsTest {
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

    /** Empties the tables and writes the same rows every test starts from. */
    private fun seed(): Triple<Orders, Owners, Accounts> {
        val orders = Orders_Impl(orm); val owners = Owners_Impl(orm); val accounts = Accounts_Impl(orm)
        listOf<EntityMeta<*>>(Account_Entity, Owner_Entity, Order_Entity).forEach { orm.connection("main").register(it); orm.connection("main").delete(it, Query.ALL, emptyArray()) }
        orders.save(Order(customerId = "c1", status = "open", total = 150, createdAt = 1))
        orders.save(Order(customerId = "c1", status = "open", total = 50, createdAt = 2))
        orders.save(Order(customerId = "c2", status = "open", total = 300, createdAt = 3))
        orders.save(Order(customerId = "c2", status = "shipped", total = 500, createdAt = 4))
        val ann = owners.save(Owner(name = "ann")); val bob = owners.save(Owner(name = "bob"))
        accounts.save(Account(ownerId = ann.id!!, holder = "ann", balance = 100))
        accounts.save(Account(ownerId = ann.id!!, holder = "ann", balance = 20))
        accounts.save(Account(ownerId = bob.id!!, holder = "bob", balance = 500))
        accounts.save(Account(ownerId = bob.id!!, holder = "cy", balance = 5))
        return Triple(orders, owners, accounts)
    }

    @Test fun `builder - where, andWhere, addOrderBy, take, skip, queryOneOrFail, queryManyAndCount and queryWith`() {
        need()
        val (orders, owners, _) = seed()

        val open = orders.query {
            where(Order::status eq "open")
            andWhere(Order::total gt 100L)                // or orWhere(...)
            addOrderBy(Order::createdAt.desc())
            take(20); skip(40)
        }
        assertTrue(open.isEmpty(), "skip(40) is past the rows")
        val firstOpen = orders.query {
            where(Order::status eq "open")
            andWhere(Order::total gt 100L)
            addOrderBy(Order::createdAt.desc())
            take(2)
        }
        assertEquals(listOf(300L, 150L), firstOpen.map { it.total })

        val id = firstOpen.first().id!!
        val one = orders.queryOneOrFail { where(Order::id eq id) }                     // throws EntityNotFoundException
        assertEquals(300L, one.total)
        val (rows, total) = orders.queryManyAndCount { where(Order::status eq "open"); take(2) }   // total ignores the paging
        assertEquals(2, rows.size); assertEquals(3L, total)

        val withAccounts = owners.queryWith("accounts") { orderBy(Owner::name.asc()) }   // the relation, loaded in one batch per level
        assertEquals(listOf("ann" to 2, "bob" to 2), withAccounts.map { it.name to it.accounts.size })
    }

    @Test fun `joins - innerJoin with a condition and leftJoinAndSelect`() {
        need()
        val (_, owners, _) = seed()

        // owners with at least one account over 400; each owner comes with all of its accounts
        val rich = owners.query {
            innerJoin(Owner::accounts, Account::balance gt 400L)
            leftJoinAndSelect(Owner::accounts)
        }
        assertEquals(listOf("bob" to 2), rich.map { it.name to it.accounts.size })

        // one related row must satisfy every condition: an account that is both over 50 and held by "cy"
        val cy = owners.query { innerJoin(Owner::accounts, (Account::balance gt 50L) and (Account::holder eq "cy")) }
        assertTrue(cy.isEmpty(), "cy's account is 5, and no other account is held by cy")
    }

    @Test fun `grouped queries - groupBy, aggregates, where, having and the raw rows`() {
        need()
        val (_, _, accounts) = seed()

        // rows are filtered before they are grouped, then kept when the group has more than one row
        val totals = accounts.queryRaw {
            where(Account::balance gt 10L)                       // rows are filtered before they are grouped
            groupBy(Account::holder)                             // each holder comes back under "holder"
            select("n", countAll())                              // COUNT(*)
            select("total", Account::balance.sum())              // SUM(balance)
            having(countAll() gt 1L)                             // keep the holders with more than one row
            orderBy("total", desc = true)                        // output names: a grouped property or an alias
            take(10)
        }
        val holder = totals.first()["holder"] as String
        assertEquals("ann", holder)
        assertEquals(2L, (totals.first()["n"] as Number).toLong())
    }

    @Test fun `query runner - a transaction in steps, with repositories and raw SQL on one connection`() {
        need()
        val (_, _, accounts) = seed()

        val a = accounts.query { where(Account::holder eq "ann") }.first()
        val runner = orm.queryRunner("main")
        try {
            runner.startTransaction(Isolation.SERIALIZABLE)
            runner.onConnection { accounts.save(a.copy(balance = a.balance - 10)) }     // repositories join the transaction
            runner.execute("update doc_accounts set balance = balance + ? where holder = ?", listOf(10L, "cy"))
            runner.commitTransaction()
        } catch (e: Exception) {
            if (runner.isTransactionActive) runner.rollbackTransaction()
            throw e
        } finally {
            runner.release()
        }

        // a released runner refuses calls, so the read takes its own: each row maps column label to value
        val rows = orm.queryRunner("main").use { it.query("select holder, balance from doc_accounts where balance >= ?", listOf(50L)) }
        assertEquals(listOf(500L, 90L).sorted(), rows.map { (it["balance"] as Number).toLong() }.sorted())
        assertEquals(15L, accounts.query { where(Account::holder eq "cy") }.single().balance)
    }

    @Test fun `bulk update, bulk delete and row locks`() {
        need()
        val (_, owners, accounts) = seed()

        // one UPDATE: returns the rows changed; the values are parameters
        val renamed = accounts.updateWhere { set(Account::holder, "anna"); where(Account::holder eq "ann") }
        assertEquals(2L, renamed)

        // one DELETE (a soft delete when the entity has @DeleteDate): returns the rows removed
        val removed = accounts.deleteWhere { where(Account::balance lt 10L) }
        assertEquals(1L, removed)
        assertEquals(listOf("anna", "anna", "bob"), accounts.findAll().map { it.holder }.sorted())

        // a row lock lasts until the transaction ends: FOR UPDATE, or FOR SHARE with RowLock.SHARE
        val locked = orm.connection("main").transaction {
            accounts.query { where(Account::holder eq "anna"); lock() }
        }
        assertEquals(2, locked.size)
        // a locked read with a relation is locked too, not served by the single joined statement
        val lockedOwners = orm.connection("main").transaction { owners.findWhereJoined("accounts", Query(lock = RowLock.UPDATE)) }
        assertEquals(listOf(1, 2), lockedOwners.map { it.accounts.size }.sorted())   // bob lost cy in the delete above
        assertFailsWith<OrmException> { accounts.query { where(Account::holder eq "anna"); lock(RowLock.SHARE) } }   // outside a transaction
    }
}
