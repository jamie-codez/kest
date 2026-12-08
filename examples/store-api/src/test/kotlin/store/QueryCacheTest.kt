package store

import io.kest.cache.CacheStore
import io.kest.cache.caffeine.CaffeineCacheStore
import io.kest.cache.redis.RedisCacheStore
import io.kest.core.*
import io.kest.orm.*
import io.kest.orm.postgres.PostgresDialect
import io.kest.orm.sql.SqlDatastore
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.net.InetSocketAddress
import java.net.Socket
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

@Entity("qc_items") data class QcItem(@Id @Generated val id: String? = null, val name: String, val status: String, val rank: Int)

@Entity("qc_wide") data class QcWide(
    @Id @Generated val id: String? = null,
    val label: String,
    val amount: BigDecimal,
    val at: Instant,
    val day: LocalDate,
    val flag: Boolean,
    val big: Long,
    val code: UUID,
)

interface QcItems : CrudRepository<QcItem, String> {
    @QueryCache(seconds = 60) fun findByStatus(status: String): List<QcItem>
    @QueryCache(seconds = 60, id = "open-count") fun countByStatus(status: String): Long
    @QueryCache(seconds = 60, id = "ranked") fun findByStatusOrderByRankAsc(status: String): List<QcItem>
    @QueryCache(seconds = 1) fun findByRank(rank: Int): List<QcItem>
    fun findByName(name: String): List<QcItem>   // not marked: always read from the database
}
@Repository("qc") interface QcRepo : QcItems

interface QcWides : CrudRepository<QcWide, String> {
    @QueryCache(seconds = 60) fun findByFlag(flag: Boolean): List<QcWide>
}
@Repository("qc") interface QcWideRepo : QcWides

/** Counts the reads that reach the database, so the tests can tell a hit from a miss. */
class CountingDatastore(private val inner: Datastore) : Datastore by inner {
    val finds = AtomicInteger()
    val counts = AtomicInteger()
    override fun <T : Any> find(meta: EntityMeta<T>, query: Query, args: Array<Any?>): List<T> { finds.incrementAndGet(); return inner.find(meta, query, args) }
    override fun <T : Any> findById(meta: EntityMeta<T>, id: Any): T? { finds.incrementAndGet(); return inner.findById(meta, id) }
    override fun count(meta: EntityMeta<*>, query: Query, args: Array<Any?>): Long { counts.incrementAndGet(); return inner.count(meta, query, args) }
}

/** A provider whose reads fail, as a Redis that dropped its connection for reads would. Writes still work, so invalidation can run. */
class FailingReads(private val inner: CacheStore = io.kest.cache.InMemoryCacheStore()) : CacheStore by inner {
    override fun get(key: String): ByteArray? { error("cache unreachable") }
}

class QueryCacheTest {
    private val opened = mutableListOf<Orm>()
    @AfterEach fun closeAll() { opened.forEach { runCatching { it.close() } }; opened.clear() }

    private val pgUrl = env("PG_URL", "jdbc:postgresql://localhost:55432/kest")
    private val pgUser = env("PG_USER", "kest")
    private val pgPassword = env("PG_PASSWORD", "kest")

    /** A Postgres connection "qc" counted by [CountingDatastore], with a query cache configured by [cache]. Skips when Postgres is down. */
    private fun open(prefix: String = "kest:orm:", cache: QueryCacheOptions.() -> Unit = {}): Pair<Orm, CountingDatastore> {
        // the connection pool starts inside SqlDatastore.create, so the whole setup is under the skip, not only the ping
        return try {
            val db = CountingDatastore(SqlDatastore.create("qc", PostgresDialect, pgUrl, pgUser, pgPassword))
            val orm = Orm { synchronize = true; add(db); queryCache("qc") { this.prefix = prefix; cache() } }.also { opened += it; it.connection("qc").ping() }
            orm to db
        } catch (e: Exception) {
            assumeTrue(false, "Postgres is not reachable on 55432 (tools/test-infra.sh up db)"); throw e
        }
    }

    private fun repoOf(orm: Orm): QcRepo = QcRepo_Impl(orm).also { it.deleteAll() }

    @Test fun `a marked query is read from the database once, then served from the cache`() {
        val (orm, db) = open()
        val repo = repoOf(orm)
        repo.save(QcItem(name = "a", status = "open", rank = 1))
        db.finds.set(0)
        assertEquals(1, repo.findByStatus("open").size)
        assertEquals(1, repo.findByStatus("open").size)
        assertEquals(1, db.finds.get(), "the second read came from the cache")
    }

    @Test fun `a write through the repository drops the cached results of its connection`() {
        val (orm, db) = open()
        val repo = repoOf(orm)
        repo.save(QcItem(name = "a", status = "open", rank = 1))
        assertEquals(1, repo.findByStatus("open").size)
        repo.save(QcItem(name = "b", status = "open", rank = 2))
        db.finds.set(0)
        assertEquals(2, repo.findByStatus("open").size, "the new row is visible at once")
        assertEquals(1, db.finds.get(), "the read after the write went to the database")
    }

    @Test fun `remove drops only the queries with that id, and clear drops them all`() {
        val (orm, db) = open()
        val repo = repoOf(orm)
        repo.save(QcItem(name = "a", status = "open", rank = 1))
        assertEquals(1L, repo.countByStatus("open"))
        assertEquals(1, repo.findByStatusOrderByRankAsc("open").size)
        db.counts.set(0); db.finds.set(0)
        repo.countByStatus("open"); repo.findByStatusOrderByRankAsc("open")
        assertEquals(0, db.counts.get() + db.finds.get(), "both were cached")

        orm.queryResultCache("qc").remove(listOf("open-count"))
        repo.countByStatus("open")
        repo.findByStatusOrderByRankAsc("open")
        assertEquals(1, db.counts.get(), "the id-tagged count was dropped")
        assertEquals(0, db.finds.get(), "the other id kept its result")

        orm.queryResultCache("qc").clear()
        repo.findByStatus("open")
        assertEquals(1, db.finds.get(), "clear dropped the untagged result too")
    }

    @Test fun `a query without the annotation always reads the database`() {
        val (orm, db) = open()
        val repo = repoOf(orm)
        repo.save(QcItem(name = "same", status = "open", rank = 1))
        db.finds.set(0)
        repo.findByName("same"); repo.findByName("same")
        assertEquals(2, db.finds.get())
    }

    @Test fun `results expire after the query's own lifetime`() {
        val (orm, db) = open()
        val repo = repoOf(orm)
        repo.save(QcItem(name = "a", status = "open", rank = 7))
        repo.findByRank(7)
        db.finds.set(0)
        repo.findByRank(7)
        assertEquals(0, db.finds.get(), "still fresh")
        Thread.sleep(1_300)
        repo.findByRank(7)
        assertEquals(1, db.finds.get(), "expired after one second")
    }

    @Test fun `reads inside a transaction are never cached`() {
        val (orm, db) = open()
        val repo = repoOf(orm)
        repo.save(QcItem(name = "a", status = "open", rank = 1))
        db.finds.set(0)
        orm.transaction("qc") { repo.findByStatus("open"); repo.findByStatus("open") }
        assertEquals(2, db.finds.get(), "uncommitted rows must not be stored")
    }

    @Test fun `a failing cache is bypassed when ignoreErrors is set, and reported when it is not`() {
        val (orm, _) = open { store = FailingReads() }
        val repo = repoOf(orm)
        repo.save(QcItem(name = "a", status = "open", rank = 1))
        assertEquals(1, repo.findByStatus("open").size, "the read still works without the cache")

        val (strict, _) = open(prefix = "kest:strict:") { store = FailingReads(); ignoreErrors = false }
        val strictRepo = repoOf(strict)
        assertFailsWith<Exception> { strictRepo.findByStatus("open") }
    }

    @Test fun `with invalidateOnWrite off, results stay until clear or their lifetime ends`() {
        val (orm, _) = open(prefix = "kest:keep:") { invalidateOnWrite = false }
        val repo = repoOf(orm)
        repo.save(QcItem(name = "a", status = "open", rank = 1))
        assertEquals(1, repo.findByStatus("open").size)
        repo.save(QcItem(name = "b", status = "open", rank = 2))
        assertEquals(1, repo.findByStatus("open").size, "served from the cache: the write did not drop it")
        orm.queryResultCache("qc").clear()
        assertEquals(2, repo.findByStatus("open").size)
    }

    @Test fun `a cursor page served from the cache keeps the cursor it was read with, after a row it reached is deleted`() {
        val (orm, _) = open(prefix = "kest:cursor:") { invalidateOnWrite = false; alwaysEnabled = true }
        val repo = repoOf(orm)
        repo.save(QcItem(name = "a", status = "open", rank = 1))
        val b = repo.save(QcItem(name = "b", status = "open", rank = 2))
        repo.save(QcItem(name = "c", status = "open", rank = 3))
        val first = repo.findCursor(Query.ALL, "rank", false, null, 2)
        assertEquals(listOf("a", "b"), first.items.map { it.name })
        assertTrue(repo.deleteById(b.id!!))
        // the write did not drop the cached page, and the boundary row is gone: the page must still come back whole, with its cursor
        val again = repo.findCursor(Query.ALL, "rank", false, null, 2)
        assertEquals(first.items, again.items)
        assertEquals(first.nextCursor, again.nextCursor)
        assertEquals(listOf("c"), repo.findCursor(Query.ALL, "rank", false, again.nextCursor, 2).items.map { it.name })
    }

    @Test fun `alwaysEnabled caches every find, count and findById, not only the marked ones`() {
        val (orm, db) = open(prefix = "kest:always:") { alwaysEnabled = true }
        val repo = repoOf(orm)
        val saved = repo.save(QcItem(name = "a", status = "open", rank = 1))
        db.finds.set(0); db.counts.set(0)
        repo.findAll(); repo.findAll()
        repo.count(); repo.count()
        repo.findById(saved.id!!); repo.findById(saved.id!!)
        assertEquals(2, db.finds.get(), "findAll once and findById once")
        assertEquals(1, db.counts.get(), "count once")
    }

    @Test fun `every column type survives the cache unchanged`() {
        val (orm, db) = open(prefix = "kest:wide:") {}
        val wide = QcWideRepo_Impl(orm)
        wide.deleteAll()
        val row = wide.save(QcWide(label = "x", amount = BigDecimal("12.3400"), at = Instant.parse("2026-01-02T03:04:05.123456Z"),
            day = LocalDate.of(2026, 2, 3), flag = true, big = 9_007_199_254_740_993L, code = UUID.randomUUID()))
        val fromDb = wide.findByFlag(true)
        db.finds.set(0)
        val fromCache = wide.findByFlag(true)
        assertEquals(0, db.finds.get(), "served from the cache")
        assertEquals(fromDb, fromCache)
        assertEquals(row.code, fromCache.single().code)
        assertEquals(fromDb.single().amount, fromCache.single().amount, "the scale of the decimal survives too")
        assertEquals(fromDb.single().at, fromCache.single().at)
    }

    @Test fun `the provider is a choice, and memory and Caffeine give the same behaviour`() {
        val stores = linkedMapOf<String, () -> CacheStore>(
            "in-memory" to { io.kest.cache.InMemoryCacheStore(1_000) },
            "caffeine" to { CaffeineCacheStore(maxEntries = 1_000) },
        )
        for ((name, store) in stores) {
            val (orm, db) = open(prefix = "kest:provider-$name:") { this.store = store() }
            val repo = repoOf(orm)
            repo.save(QcItem(name = "a", status = "open", rank = 1))
            repo.findByStatus("open")
            db.finds.set(0)
            assertEquals(1, repo.findByStatus("open").size, name)
            assertEquals(0, db.finds.get(), "$name: cached")
            repo.save(QcItem(name = "b", status = "open", rank = 2))
            assertEquals(2, repo.findByStatus("open").size, "$name: write invalidates")
        }
    }

    private fun up(port: Int) = try { Socket().use { it.connect(InetSocketAddress("localhost", port), 400); true } } catch (e: Exception) { false }

    @Test fun `on a shared Redis, a write on one instance is seen by another instance`() {
        val port = 56379
        assumeTrue(up(port), "Redis is not running on $port (tools/test-infra.sh up)")
        val prefix = "kest:shared-${System.nanoTime()}:"
        val (writer, _) = open(prefix = prefix) { store = RedisCacheStore("localhost", port, "$prefix:store:") }
        val (reader, readerDb) = open(prefix = prefix) { store = RedisCacheStore("localhost", port, "$prefix:store:") }
        val writing = repoOf(writer)
        writing.save(QcItem(name = "a", status = "open", rank = 1))
        assertEquals(1, QcRepo_Impl(reader).findByStatus("open").size)
        readerDb.finds.set(0)
        assertEquals(1, QcRepo_Impl(reader).findByStatus("open").size)
        assertEquals(0, readerDb.finds.get(), "the second instance reads the shared cache")
        writing.save(QcItem(name = "b", status = "open", rank = 2))
        assertEquals(2, QcRepo_Impl(reader).findByStatus("open").size, "the other instance sees the write")
    }
}
