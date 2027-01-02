package store

import io.kest.core.Injectable
import io.kest.core.SortDirection
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.orm.*
import io.kest.orm.mongo.MongoRepository
import io.kest.orm.sql.Repository
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import kotlin.test.*

@Entity("ir_gadgets", connection = "main") data class Gadget(@Id @Generated val id: String? = null, val name: String, val price: Int = 0, val colour: String? = null)

@Injectable
class GadgetService(
    @InjectRepository(Gadget::class) val bound: Repository<Gadget>,                       // the entity's own data source: "main"
    @InjectRepository(Gadget::class, "reports") val reports: Repository<Gadget>,          // the same entity on MySQL
    @InjectRepository(Gadget::class, "events") val events: MongoRepository<Gadget>,       // and on MongoDB
)
@Module(providers = [GadgetService::class]) class GadgetModule

@Injectable class WrongKind(@InjectRepository(Gadget::class, "events") val bad: Repository<Gadget>)
@Module(providers = [WrongKind::class]) class WrongKindModule

class InjectRepositoryTest {
    private fun orm(): Orm = Orm {
        synchronize = true
        postgres("main", env("PG_URL", "jdbc:postgresql://localhost:55432/kest"), env("PG_USER", "kest"), env("PG_PASSWORD", "kest"))
        mysql("reports", env("MYSQL_URL", "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false"), env("MYSQL_USER", "root"), env("MYSQL_PASSWORD", "kest"))
        mongo("events", env("MONGO_URI", "mongodb://localhost:57017/?replicaSet=rs0"), database = "kest_ir")
    }

    @Test fun `EntityRepository reads take a column list, and return projections of those columns`() {
        val o = try { orm().also { it.connection("main").ping() } } catch (e: Exception) { assumeTrue(false, "databases not reachable"); return }
        val app = Kest.create<GadgetModule> { import(OrmModule.forRoot { synchronize = true; o.connections.forEach { add(o.connection(it)) } }) }
        try {
            val svc = app.get(GadgetService::class)
            listOf<Pair<String, EntityRepository<Gadget>>>("main" to svc.bound, "events" to svc.events).forEach { (c, repo) ->
                repo.deleteAll()
                val a = repo.save(Gadget(name = "a", price = 10, colour = "red")); val b = repo.save(Gadget(name = "b", price = 20, colour = "red")); repo.save(Gadget(name = "c", price = 30))
                assertEquals("b", repo.findById(b.id!!, listOf("name"))?.get(Gadget::name), "[$c] findById with columns")
                assertEquals(listOf("a", "b"), repo.findBy("colour", "red", listOf("name")).map { it[Gadget::name] }.sorted(), "[$c] findBy with columns")
                assertEquals(listOf("c"), repo.findBy(mapOf("colour" to IsNull()), listOf("name")).map { it[Gadget::name] }, "[$c] IsNull matches missing")
                assertFailsWith<OrmException>("[$c] a plain null is refused") { repo.findBy(mapOf("colour" to null), listOf("name")) }
                assertEquals("b", repo.findOneBy(mapOf("colour" to "red", "price" to 20), listOf("name"))?.get(Gadget::name), "[$c] findOneBy with columns")
                assertNull(repo.findOneBy("name", "zzz", listOf("name")))
                assertEquals(2, repo.findByIds(listOf(a.id!!, b.id!!), listOf("name")).size, "[$c] findByIds with columns")
                assertEquals(emptyList(), repo.findByIds(emptyList(), listOf("name")))
                assertEquals(listOf("c", "b"), repo.findPage(FindOptions(order = mapOf("price" to SortDirection.DESC), take = 2), columns = listOf("name")).map { it[Gadget::name] }, "[$c] findPage with columns")
                assertEquals(listOf("b"), repo.findPage(FindOptions(order = mapOf("price" to SortDirection.ASC), take = 1, skip = 1), columns = listOf("name")).map { it[Gadget::name] })
                val (rows, total) = repo.findAndCount(FindOptions(where = mapOf("colour" to "red"), order = mapOf("name" to SortDirection.ASC), take = 1), columns = listOf("name"))
                assertEquals(listOf("a"), rows.map { it[Gadget::name] }, "[$c] findAndCount with columns"); assertEquals(2L, total)
                val (skipped, skippedTotal) = repo.findAndCount(FindOptions(where = mapOf("colour" to "red"), order = mapOf("price" to SortDirection.DESC), take = 1, skip = 1), columns = listOf("name"))
                assertEquals(listOf("a"), skipped.map { it[Gadget::name] }, "[$c] findAndCount skips after the order"); assertEquals(2L, skippedTotal, "[$c] the total ignores take and skip")
                assertFailsWith<OrmException> { repo.findBy("nope", 1, listOf("name")) }
            }
        } finally { app.close() }
    }

    @Test fun `an injected repository takes a column list on its finders, called as in a service`() {
        val o = try { orm().also { it.connection("main").ping() } } catch (e: Exception) { assumeTrue(false, "databases not reachable"); return }
        val app = Kest.create<GadgetModule> { import(OrmModule.forRoot { synchronize = true; o.connections.forEach { add(o.connection(it)) } }) }
        try {
            val svc = app.get(GadgetService::class)
            // the injected fields, called directly: the SQL repository, then the MongoDB one
            svc.bound.deleteAll()
            svc.bound.save(Gadget(name = "a", price = 10, colour = "red")); svc.bound.save(Gadget(name = "b", price = 20, colour = "red")); svc.bound.save(Gadget(name = "c", price = 30))
            assertEquals(listOf("a", "b"), svc.bound.findBy("colour", "red", listOf("name")).map { it[Gadget::name] }.sorted(), "[main] findBy(property, value, columns)")
            assertEquals("b", svc.bound.findOneBy(mapOf("colour" to "red", "price" to 20), listOf("name"))?.get(Gadget::name), "[main] findOneBy(map, columns)")
            assertEquals(listOf("a", "b"), svc.bound.findPage(FindOptions(where = mapOf("colour" to "red"), order = mapOf("name" to SortDirection.ASC)), columns = listOf("name")).map { it[Gadget::name] }, "[main] findPage(where, orderBy, columns)")
            val (rows, total) = svc.bound.findAndCount(FindOptions(where = mapOf("colour" to "red"), order = mapOf("name" to SortDirection.ASC), take = 1), columns = listOf("name"))
            assertEquals(listOf("a"), rows.map { it[Gadget::name] }, "[main] findAndCount(where, order, take, columns)"); assertEquals(2L, total)
            assertEquals(2L, svc.bound.countBy(mapOf("colour" to "red")), "[main] countBy, unchanged")

            svc.events.deleteAll()
            svc.events.save(Gadget(name = "a", price = 10, colour = "red")); svc.events.save(Gadget(name = "c", price = 30))
            assertEquals(listOf("a"), svc.events.findBy(mapOf("colour" to "red"), listOf("name")).map { it[Gadget::name] }, "[events] findBy(where, columns)")
            assertEquals(listOf("c"), svc.events.findByIds(listOf(svc.events.findOneBy("name", "c")!!.id!!), listOf("name")).map { it[Gadget::name] }, "[events] findByIds(ids, columns)")
        } finally { app.close() }
    }

    @Test fun `InjectRepository gives Repository for SQL and MongoRepository for MongoDB, bound to their data sources`() {
        val o = try { orm().also { it.connection("main").ping() } } catch (e: Exception) { assumeTrue(false, "databases not reachable"); return }
        val app = Kest.create<GadgetModule> { import(OrmModule.forRoot { synchronize = true; o.connections.forEach { add(o.connection(it)) } }) }
        try {
            val svc = app.get(GadgetService::class)
            listOf<Pair<String, EntityRepository<Gadget>>>("main" to svc.bound, "reports" to svc.reports, "events" to svc.events).forEach { (c, repo) ->
                repo.deleteAll(); if (c != "events") repo.hardDelete("none")
                val a = repo.save(Gadget(name = "a", price = 10, colour = "red")); val b = repo.save(Gadget(name = "b", price = 20, colour = "red")); repo.save(Gadget(name = "c", price = 30))
                assertNotNull(a.id, "[$c] save"); assertEquals("b", repo.findById(b.id!!)!!.name)
                assertEquals(listOf("a", "b"), repo.findBy("colour", "red").map { it.name }.sorted(), "[$c] findBy")
                assertEquals(listOf("c"), repo.findBy(mapOf("colour" to IsNull())).map { it.name }, "[$c] IsNull matches missing")
                assertFailsWith<OrmException>("[$c] a plain null is refused") { repo.findBy(mapOf("colour" to null)) }
                assertEquals("b", repo.findOneBy(mapOf("colour" to "red", "price" to 20))!!.name, "[$c] several properties")
                assertNull(repo.findOneBy("name", "zzz"))
                assertEquals(2, repo.findByIds(listOf(a.id!!, b.id!!)).size, "[$c] findByIds"); assertEquals(emptyList(), repo.findByIds(emptyList()))
                assertEquals(2L, repo.countBy(mapOf("colour" to "red"))); assertTrue(repo.existsBy(mapOf("name" to "c"))); assertFalse(repo.existsBy(mapOf("name" to "d")))
                assertEquals(listOf("c", "b"), repo.findPage(FindOptions(order = mapOf("price" to SortDirection.DESC), take = 2)).map { it.name }, "[$c] page")
                assertEquals(listOf("b"), repo.findPage(FindOptions(order = mapOf("price" to SortDirection.ASC), take = 1, skip = 1)).map { it.name })
                val (rows, total) = repo.findAndCount(FindOptions(where = mapOf("colour" to "red"), order = mapOf("name" to SortDirection.ASC), take = 1)); assertEquals(listOf("a"), rows.map { it.name }); assertEquals(2L, total, "[$c] findAndCount")
                val (pageOr, totalOr) = repo.findAndCount(FindOptions(where = listOf(mapOf("name" to "a"), mapOf("name" to "c")), order = mapOf("name" to SortDirection.DESC), take = 1))
                assertEquals(listOf("c"), pageOr.map { it.name }, "[$c] findAndCount over an OR of where maps"); assertEquals(2L, totalOr, "[$c] the OR's total")
                assertEquals(3L, repo.findAndCount().second, "[$c] findAndCount() with no arguments counts every row")
                assertFailsWith<OrmException> { repo.findBy("nope", 1) }
                assertEquals(1L, repo.deleteBy(mapOf("name" to "c")), "[$c] deleteBy"); assertEquals(2L, repo.count())
            }
            // each data source holds its own rows
            assertEquals(2, svc.bound.count().toInt()); svc.reports.save(Gadget(name = "only-mysql")); assertEquals(2L, svc.bound.count()); assertEquals(3L, svc.reports.count())

            // SQL extras and MongoDB extras
            assertEquals(listOf("a", "b"), svc.bound.query("select * from ir_gadgets where price >= ? order by price", 10).map { it.name })
            assertEquals(1L, svc.bound.execute("update ir_gadgets set price = price + 1 where name = ?", "a")); assertEquals(11, svc.bound.findOneBy("name", "a")!!.price)
            val agg = svc.events.aggregate(listOf(mapOf("\$group" to mapOf("_id" to "\$colour", "n" to mapOf("\$sum" to 1)))))
            assertEquals(1, agg.size, agg.toString()); assertEquals(2, (agg.single()["n"] as Number).toInt())
            assertEquals(listOf("b"), svc.events.findRaw(mapOf("price" to mapOf("\$gt" to 10))).map { it.name })
            assertNotNull(svc.events.collection.countDocuments())
        } finally { app.close() }
    }

    @Test fun `the wrong repository type for a data source is a clear error`() {
        val o = try { orm().also { it.connection("main").ping() } } catch (e: Exception) { assumeTrue(false, "databases not reachable"); return }
        val e = assertFailsWith<OrmException> { Kest.create<WrongKindModule> { import(OrmModule.forRoot { o.connections.forEach { add(o.connection(it)) } }) } }
        assertTrue("not a SQL database" in e.message!! && "events" in e.message!! && "MongoRepository" in e.message!!, e.message)
    }
}
