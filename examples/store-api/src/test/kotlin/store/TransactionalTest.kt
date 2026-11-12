package store

import io.kest.core.*
import io.kest.orm.*
import io.kest.orm.mongo.mongo
import io.kest.orm.mysql.MySqlDialect
import io.kest.orm.postgres.PostgresDialect
import io.kest.orm.sql.SqlDatastore
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import kotlin.test.*

@Entity("tx_accounts") data class Acct(@Id val id: String, val balance: Long)
@Entity("tx_audit") data class AuditRow(@Id val id: String, val text: String)
@Repository("main") interface AcctRepo : CrudRepository<Acct, String>
@Repository("main") interface AuditRepo : CrudRepository<AuditRow, String>
@Repository("mongo") interface MongoAcctRepo : CrudRepository<Acct, String>

class BoomException(m: String) : RuntimeException(m)
class SoftException(m: String) : RuntimeException(m)

@Injectable
open class AuditService(private val audit: AuditRepo) {
    /** Always its own transaction: it survives the caller rolling back. */
    @Transactional("main", propagation = Propagation.REQUIRES_NEW) open fun record(id: String, text: String) { audit.save(AuditRow(id, text)) }
    @Transactional("main", propagation = Propagation.MANDATORY) open fun needsTx(id: String) { audit.save(AuditRow(id, "mandatory")) }
    @Transactional("main", propagation = Propagation.NEVER) open fun noTx(): String = "ran outside a transaction"
    @Transactional("main", propagation = Propagation.NESTED) open fun nestedFail(id: String) { audit.save(AuditRow(id, "nested")); throw BoomException("inner failed") }
    open fun count(): Long = audit.count()
}

@Injectable
open class BankService(private val accounts: AcctRepo, private val audit: AuditService, private val tx: TransactionManagers) {
    @Transactional("main") open fun transfer(from: String, to: String, amount: Long, failAfterDebit: Boolean = false) {
        accounts.save(accounts.findById(from)!!.let { it.copy(balance = it.balance - amount) })
        if (failAfterDebit) throw BoomException("crashed between debit and credit")
        accounts.save(accounts.findById(to)!!.let { it.copy(balance = it.balance + amount) })
    }
    @Transactional("main") open fun transferAndAudit(from: String, to: String) {
        audit.record("a1", "attempted transfer")                                  // REQUIRES_NEW: committed on its own
        transfer(from, to, 10, failAfterDebit = true)
    }
    @Transactional("main", noRollbackFor = [SoftException::class]) open fun commitDespite() { accounts.save(Acct("soft", 1)); throw SoftException("minor") }
    @Transactional("main", rollbackFor = [BoomException::class]) open fun onlyBoomRollsBack(fail: Exception) { accounts.save(Acct("rule", 1)); throw fail }
    @Transactional("main") open fun callsMandatory() { audit.needsTx("m1") }
    @Transactional("main") open fun callsNever(): String = audit.noTx()
    @Transactional("main") open fun savepoint() { audit.record("sp-outer", "kept"); try { audit.nestedFail("sp-inner") } catch (e: BoomException) { /* the savepoint rolled back; the outer carries on */ }; accounts.save(Acct("sp", 5)) }
    @Transactional("main") open fun rollbackOnly() { accounts.save(Acct("ro", 1)); tx.get("main").setRollbackOnly() }
    @Transactional("main", readOnly = true) open fun writeInReadOnly() { accounts.save(Acct("ro2", 1)) }
    @Transactional("main", timeout = 1) open fun slow() { accounts.save(Acct("slow", 1)); Thread.sleep(1300); accounts.count() }
    @Transactional("main", isolation = Isolation.SERIALIZABLE) open fun isolationLevel(store: SqlDatastore): String = store.nativeScalarText(if (store.dialectName == "postgresql") "show transaction_isolation" else "select @@transaction_isolation")!!
    open fun plain(): String = "not transactional"
}

@Injectable @Transactional("mongo")
open class MongoBank(private val accounts: MongoAcctRepo) {
    open fun failing() { accounts.save(Acct("m", 1)); throw BoomException("mongo failure") }
    open fun working() { accounts.save(Acct("m2", 2)) }
}

@Module(providers = [AuditService::class, BankService::class, MongoBank::class, AcctRepo::class, AuditRepo::class, MongoAcctRepo::class])
class TxModule

class TransactionalTest {
    private fun ormFor(dialect: String) = Orm {
        synchronize = true
        if (dialect == "pg") add(SqlDatastore.create("main", PostgresDialect, env("PG_URL", "jdbc:postgresql://localhost:55432/kest"), env("PG_USER", "kest"), env("PG_PASSWORD", "kest")))
        else add(SqlDatastore.create("main", MySqlDialect, env("MYSQL_URL", "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false"), env("MYSQL_USER", "root"), env("MYSQL_PASSWORD", "kest")))
        mongo("mongo", env("MONGO_URI", "mongodb://localhost:57017/?replicaSet=rs0"), database = "kest_tx")
    }

    @Test fun `Transactional wraps methods with propagation, rollback rules, savepoints, read-only, timeouts and isolation`() {
        val usable = try { listOf("pg", "my").map { ormFor(it).also { o -> (o.connection("main") as SqlDatastore).ping() } }; true } catch (e: Exception) { false }
        assumeTrue(usable, "databases not reachable")
        for (db in listOf("pg", "my")) {
            val orm = ormFor(db)
            val store = orm.connection("main") as SqlDatastore
            store.executeDdl(listOf("DROP TABLE IF EXISTS tx_accounts", "DROP TABLE IF EXISTS tx_audit"))
            val app = Kest.create<TxModule> { import(OrmModule.forRoot { synchronize = true; add(store); add(orm.connection("mongo")) }) }
            try {
                val bank = app.get(BankService::class); val audit = app.get(AuditService::class); val accounts = app.get(AcctRepo::class)
                assertTrue(bank.javaClass.simpleName == "BankService_Tx", "the container builds the generated subclass: ${bank.javaClass.simpleName}")
                assertEquals("not transactional", bank.plain())
                accounts.save(Acct("a", 100)); accounts.save(Acct("b", 0))

                // 1. all or nothing
                bank.transfer("a", "b", 30)
                assertEquals(70L to 30L, accounts.findById("a")!!.balance to accounts.findById("b")!!.balance, "[$db] committed")
                assertFailsWith<BoomException> { bank.transfer("a", "b", 50, failAfterDebit = true) }
                assertEquals(70L to 30L, accounts.findById("a")!!.balance to accounts.findById("b")!!.balance, "[$db] the debit was rolled back with the failure")

                // 2. REQUIRES_NEW commits even when the caller rolls back
                assertFailsWith<BoomException> { bank.transferAndAudit("a", "b") }
                assertEquals(70L, accounts.findById("a")!!.balance, "[$db] the transfer rolled back")
                assertEquals(1L, audit.count(), "[$db] but the audit row, written in its own transaction, stayed")

                // 3. rollback rules
                assertFailsWith<SoftException> { bank.commitDespite() }; assertNotNull(accounts.findById("soft"), "[$db] noRollbackFor: committed, still thrown")
                assertFailsWith<SoftException> { bank.onlyBoomRollsBack(SoftException("other")) }; assertNotNull(accounts.findById("rule"), "[$db] not in rollbackFor: committed")
                accounts.deleteById("rule")
                assertFailsWith<BoomException> { bank.onlyBoomRollsBack(BoomException("x")) }; assertNull(accounts.findById("rule"), "[$db] in rollbackFor: rolled back")

                // 4. propagation checks
                assertFailsWith<TransactionRequiredException> { audit.needsTx("m0") }
                bank.callsMandatory(); assertEquals("mandatory", app.get(AuditRepo::class).findById("m1")!!.text)
                assertEquals("ran outside a transaction", audit.noTx())
                assertFailsWith<IllegalTransactionStateException> { bank.callsNever() }

                // 5. NESTED: the inner failure rolls back to its savepoint, the outer commits the rest
                bank.savepoint()
                assertNotNull(accounts.findById("sp"), "[$db] outer work committed"); assertNotNull(app.get(AuditRepo::class).findById("sp-outer"))
                assertNull(app.get(AuditRepo::class).findById("sp-inner"), "[$db] the nested work was rolled back to its savepoint")

                // 6. rollback-only, read-only, timeout, isolation
                assertFailsWith<UnexpectedRollbackException> { bank.rollbackOnly() }; assertNull(accounts.findById("ro"), "[$db] setRollbackOnly rolled it back")
                assertFailsWith<OrmException>("[$db] a write in a read-only transaction is refused") { bank.writeInReadOnly() }; assertNull(accounts.findById("ro2"))
                assertFailsWith<TransactionTimedOutException> { bank.slow() }; assertNull(accounts.findById("slow"), "[$db] the timed-out transaction rolled back")
                assertEquals("serializable", bank.isolationLevel(store).lowercase().replace('-', ' ').replace(' ', ' ').trim().let { if (it.startsWith("serial")) "serializable" else it }, db)
                val after = app.get(TransactionManagers::class).get("main").run { store.nativeScalarText(if (db == "pg") "show transaction_isolation" else "select @@transaction_isolation")!! }
                assertTrue(after.lowercase().let { "read" in it || "repeatable" in it }, "[$db] the connection went back to its default isolation: $after")

                // 7. programmatic use
                val tm = app.get(TransactionManagers::class).get("main")
                assertFalse(tm.active)
                assertFailsWith<BoomException> { tm.run { assertTrue(tm.active); accounts.save(Acct("prog", 1)); throw BoomException("x") } }; assertNull(accounts.findById("prog"))
                tm.run(TransactionOptions(propagation = Propagation.REQUIRED)) { accounts.save(Acct("prog", 1)) }; assertNotNull(accounts.findById("prog"))
                assertFailsWith<OrmException> { app.get(TransactionManagers::class).get() }       // two connections (main, mongo) and no "default": name one
            } finally { app.close() }
        }
    }

    @Test fun `Transactional on a class covers its public methods, on MongoDB too`() {
        val ok = try { ormFor("pg").connection("mongo").ping(); true } catch (e: Exception) { false }
        assumeTrue(ok, "databases not reachable")
        val orm = ormFor("pg")
        val app = Kest.create<TxModule> { import(OrmModule.forRoot { synchronize = true; add(orm.connection("main")); add(orm.connection("mongo")) }) }
        try {
            val bank = app.get(MongoBank::class); val repo = app.get(MongoAcctRepo::class)
            repo.deleteAll()
            assertEquals("MongoBank_Tx", bank.javaClass.simpleName)
            assertFailsWith<BoomException> { bank.failing() }; assertNull(repo.findById("m"), "the Mongo write was rolled back")
            bank.working(); assertNotNull(repo.findById("m2"))
        } finally { app.close() }
    }
}
