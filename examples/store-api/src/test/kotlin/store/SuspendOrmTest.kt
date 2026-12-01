package store

import io.kest.core.*
import io.kest.orm.*
import io.kest.orm.postgres.PostgresDialect
import io.kest.orm.sql.SqlDatastore
import kotlinx.coroutines.delay
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import kotlin.test.*

@Entity("co_accounts") data class CoAcct(@Id val id: String, val owner: String, val balance: Long)

@Repository("main")
interface CoAccounts : CrudRepository<CoAcct, String> {
    suspend fun findByOwner(owner: String): List<CoAcct>
    suspend fun countByOwner(owner: String): Long
}

class CoBoom(message: String) : RuntimeException(message)

@Injectable
open class CoLedger(private val accounts: CoAccounts) {
    /** A suspend transaction: the coroutine suspends inside it, and must still be on the transaction's thread when it fails. */
    @Transactional("main")
    open suspend fun move(from: String, to: String, amount: Long, failAfterDebit: Boolean = false) {
        val a = accounts.findById(from)!!
        accounts.save(a.copy(balance = a.balance - amount))
        delay(1)
        if (failAfterDebit) throw CoBoom("crashed between debit and credit")
        val b = accounts.findById(to)!!
        accounts.save(b.copy(balance = b.balance + amount))
    }

    open suspend fun total(owner: String): Long = accounts.findByOwner(owner).sumOf { it.balance }
}

@Module(providers = [CoLedger::class, CoAccounts::class])
class CoLedgerModule

class SuspendOrmTest {
    private val url = env("PG_URL", "jdbc:postgresql://localhost:55432/kest")
    private val user = env("PG_USER", "kest")
    private val password = env("PG_PASSWORD", "kest")

    @Test fun `suspend repositories and suspend transactions commit, roll back, and see each other`() {
        val probe = try { Orm { add(SqlDatastore.create("main", PostgresDialect, url, user, password)) }.also { (it.connection("main") as SqlDatastore).ping() }; true } catch (e: Exception) { false }
        assumeTrue(probe, "postgres is not reachable")
        val orm = Orm { synchronize = true; add(SqlDatastore.create("main", PostgresDialect, url, user, password)) }
        val store = orm.connection("main") as SqlDatastore
        store.executeDdl(listOf("DROP TABLE IF EXISTS co_accounts"))
        val app = Kest.create<CoLedgerModule> { import(OrmModule.forRoot { synchronize = true; add(store) }) }
        try {
            val ledger = app.get(CoLedger::class); val accounts = app.get(CoAccounts::class)
            assertEquals("CoLedger_Tx", ledger.javaClass.simpleName, "the container builds the generated subclass")
            accounts.save(CoAcct("a", "ann", 100)); accounts.save(CoAcct("b", "ann", 0))

            runSuspend { ledger.move("a", "b", 30) }
            assertEquals(70L to 30L, accounts.findById("a")!!.balance to accounts.findById("b")!!.balance)

            assertFailsWith<CoBoom> { runSuspend { ledger.move("a", "b", 50, failAfterDebit = true) } }
            assertEquals(70L, accounts.findById("a")!!.balance, "the debit rolled back: the coroutine kept its transaction across the delay")

            assertEquals(100L, runSuspend { ledger.total("ann") })
            assertEquals(2L, runSuspend { accounts.countByOwner("ann") })
        } finally {
            store.executeDdl(listOf("DROP TABLE IF EXISTS co_accounts"))
            app.close()
        }
    }
}
