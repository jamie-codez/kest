package bench

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import io.kest.orm.*
import io.kest.orm.postgres.postgres
import java.sql.Connection
import java.sql.ResultSet
import java.util.concurrent.atomic.AtomicLong

@Entity("bench_user")
data class BUser(@Id @Generated val id: Long = 0, @Unique val email: String, val name: String, val age: Int, val active: Boolean, @Version val version: Long = 0)

@Repository("main")
interface BUsers : CrudRepository<BUser, Long> {
    fun findByEmail(email: String): BUser?
    fun findByIdBetween(from: Long, to: Long): List<BUser>
}

private const val COLS = "id, email, name, age, active, version"
private fun ResultSet.user() = BUser(getLong(1), getString(2), getString(3), getInt(4), getBoolean(5), getLong(6))

/** The same operations written by hand with JDBC and the same pool settings: the ceiling Kest is measured against. */
private class HandWritten(val ds: HikariDataSource) {
    fun findById(id: Long): BUser? = ds.connection.use { c -> c.prepareStatement("select $COLS from \"bench_user\" where id = ?").use { ps -> ps.setLong(1, id); ps.executeQuery().use { if (it.next()) it.user() else null } } }
    fun findByEmail(email: String): BUser? = ds.connection.use { c -> c.prepareStatement("select $COLS from \"bench_user\" where email = ? limit 1").use { ps -> ps.setString(1, email); ps.executeQuery().use { if (it.next()) it.user() else null } } }
    fun between(a: Long, b: Long): List<BUser> = ds.connection.use { c -> c.prepareStatement("select $COLS from \"bench_user\" where id between ? and ?").use { ps -> ps.setLong(1, a); ps.setLong(2, b); ps.executeQuery().use { rs -> ArrayList<BUser>().also { while (rs.next()) it += rs.user() } } } }
    fun insert(u: BUser): BUser = ds.connection.use { c -> c.prepareStatement("insert into \"bench_user\" (email, name, age, active, version) values (?, ?, ?, ?, ?)", arrayOf("id")).use { ps ->
        ps.setString(1, u.email); ps.setString(2, u.name); ps.setInt(3, u.age); ps.setBoolean(4, u.active); ps.setLong(5, u.version); ps.executeUpdate()
        ps.generatedKeys.use { it.next(); u.copy(id = it.getLong(1)) } } }
    fun update(u: BUser): BUser { val next = u.copy(version = u.version + 1)
        ds.connection.use { c -> c.prepareStatement("update \"bench_user\" set email = ?, name = ?, age = ?, active = ?, version = ? where id = ? and version = ?").use { ps ->
            ps.setString(1, next.email); ps.setString(2, next.name); ps.setInt(3, next.age); ps.setBoolean(4, next.active); ps.setLong(5, next.version); ps.setLong(6, u.id); ps.setLong(7, u.version)
            check(ps.executeUpdate() == 1) } }
        return next }
    fun insertAll(us: List<BUser>): List<BUser> = ds.connection.use { c -> c.autoCommit = false; try {
        val out = c.prepareStatement("insert into \"bench_user\" (email, name, age, active, version) values (?, ?, ?, ?, ?)", arrayOf("id")).use { ps ->
            for (u in us) { ps.setString(1, u.email); ps.setString(2, u.name); ps.setInt(3, u.age); ps.setBoolean(4, u.active); ps.setLong(5, u.version); ps.addBatch() }
            ps.executeBatch()
            ps.generatedKeys.use { k -> us.map { u -> k.next(); u.copy(id = k.getLong(1)) } } }       // same work as Kest: keys come back
        c.commit(); out } catch (e: Throwable) { c.rollback(); throw e } finally { c.autoCommit = true } }
}

private fun measure(threads: Int, warmupMs: Long, measureMs: Long, op: (Int, Long) -> Unit): Double {
    fun phase(ms: Long): Long {
        val count = AtomicLong(); val end = System.nanoTime() + ms * 1_000_000
        val ts = (0 until threads).map { id -> Thread.ofPlatform().start { var i = 0L; var n = 0L; while (System.nanoTime() < end) { op(id, i++); n++ }; count.addAndGet(n) } }
        ts.forEach { it.join() }; return count.get()
    }
    phase(warmupMs); val t0 = System.nanoTime(); val n = phase(measureMs)
    return n / ((System.nanoTime() - t0) / 1e9)
}

fun main() {
    val url = System.getenv("PG_URL") ?: "jdbc:postgresql://localhost:55432/kest"; val user = System.getenv("PG_USER") ?: "kest"; val pw = System.getenv("PG_PASSWORD") ?: "kest"
    val pool = 16
    val orm = Orm { synchronize = true; postgres("main", url, user, pw, pool) }
    val kest = BUsers_Impl(orm)
    val ds = HikariDataSource(HikariConfig().apply { jdbcUrl = url; username = user; password = pw; maximumPoolSize = pool })
    val jdbc = HandWritten(ds)

    ds.connection.use { c -> c.createStatement().use { it.execute("truncate table \"bench_user\" restart identity") } }
    kest.saveAll((1..1000).map { BUser(email = "seed$it@x.dev", name = "User $it", age = 20 + it % 50, active = it % 2 == 0) })
    val warm = 2000L; val run = 4000L; val rnd = java.util.concurrent.ThreadLocalRandom::current

    data class Row(val op: String, val threads: Int, val jdbc: Double, val kest: Double)
    val rows = ArrayList<Row>()
    fun both(op: String, threads: Int, hand: (Int, Long) -> Unit, k: (Int, Long) -> Unit) {
        // J K K J: whichever runs first (cold caches, a smaller table) does not win by position. Each figure is the mean of two phases.
        val j1 = measure(threads, warm, run, hand); val x1 = measure(threads, warm, run, k)
        val x2 = measure(threads, warm, run, k); val j2 = measure(threads, warm, run, hand)
        val j = (j1 + j2) / 2; val x = (x1 + x2) / 2
        rows += Row(op, threads, j, x); println("%-26s threads=%-3d jdbc=%9.0f ops/s   kest=%9.0f ops/s   kest/jdbc=%5.1f%%".format(op, threads, j, x, x / j * 100))
    }

    for (t in listOf(1, 16)) {
        both("findById", t, { _, _ -> jdbc.findById(rnd().nextLong(1, 1001)) }, { _, _ -> kest.findById(rnd().nextLong(1, 1001)) })
        both("findByEmail (derived)", t, { _, _ -> jdbc.findByEmail("seed${rnd().nextInt(1, 1001)}@x.dev") }, { _, _ -> kest.findByEmail("seed${rnd().nextInt(1, 1001)}@x.dev") })
        both("list 100 rows", t, { _, _ -> jdbc.between(1, 100) }, { _, _ -> kest.findByIdBetween(1, 100) })
        val mine = Array<BUser?>(t) { null }; val mine2 = Array<BUser?>(t) { null }
        for (i in 0 until t) { mine[i] = jdbc.findById(1L + i); mine2[i] = jdbc.findById(501L + i) }      // different rows: the two implementations never touch each other's versions
        both("update (version check)", t, { id, _ -> mine[id] = jdbc.update(mine[id]!!) }, { id, _ -> mine2[id] = kest.update(mine2[id]!!) })
        val seq = AtomicLong(System.nanoTime())
        both("insert (generated key)", t, { _, _ -> jdbc.insert(BUser(email = "j${seq.incrementAndGet()}@x.dev", name = "n", age = 30, active = true)) }, { _, _ -> kest.insert(BUser(email = "k${seq.incrementAndGet()}@x.dev", name = "n", age = 30, active = true)) })
        both("batch insert 100 (1 tx)", t, { _, _ -> jdbc.insertAll((1..100).map { BUser(email = "bj${seq.incrementAndGet()}@x.dev", name = "n", age = 30, active = true) }) },
            { _, _ -> kest.saveAll((1..100).map { BUser(email = "bk${seq.incrementAndGet()}@x.dev", name = "n", age = 30, active = true) }) })
    }
    println("\n| operation | threads | hand-written JDBC (ops/s) | Kest (ops/s) | Kest / JDBC |\n|---|---|---|---|---|")
    rows.forEach { println("| ${it.op} | ${it.threads} | ${"%,.0f".format(it.jdbc)} | ${"%,.0f".format(it.kest)} | ${"%.1f".format(it.kest / it.jdbc * 100)}% |") }
    orm.close(); ds.close()
}
