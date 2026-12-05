package store

import io.kest.orm.*
import io.kest.orm.mongo.MongoDatastore
import io.kest.orm.mongo.mongo
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import kotlin.test.*

// Bulk update and delete on MongoDB, and the refusal of row locks, which MongoDB does not have.

@Entity("mb_items") data class MongoItem(@Id @Generated val id: String? = null, val category: String, val price: Long)

@Repository("mongo-bulk") interface BulkMongoItems : CrudRepository<MongoItem, String>

class MongoBulkWriteTest {
    @Test fun `bulk update and delete run as one Mongo command, and a row lock is refused`() {
        // The driver connects lazily, so ping inside the try: an unreachable server skips rather than failing at drop().
        val orm = try { Orm { mongo("mongo-bulk", env("MONGO_URI", "mongodb://localhost:57017/?replicaSet=rs0"), database = "kest_bulk") }
                            .also { it.connection("mongo-bulk").ping() } }
                  catch (e: Exception) { assumeTrue(false, "mongo not reachable: $e"); return }
        val store = orm.connection("mongo-bulk") as MongoDatastore
        store.db.drop()
        store.register(MongoItem_Entity)
        val items = BulkMongoItems_Impl(orm)
        items.saveAll(listOf(MongoItem(category = "tools", price = 10), MongoItem(category = "tools", price = 20), MongoItem(category = "food", price = 5)))

        assertEquals(2L, items.updateWhere { set(MongoItem::price, 99L); where(MongoItem::category eq "tools") })
        assertEquals(listOf(5L, 99L, 99L), items.findAll().map { it.price }.sorted())
        assertEquals(1L, items.deleteWhere { where(MongoItem::price eq 5L) })
        assertEquals(2, items.count().toInt())
        assertFailsWith<OrmException> { items.query { where(MongoItem::category eq "tools"); lock() } }
    }
}
