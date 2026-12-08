package store

import io.kest.orm.*
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

// A MongoDB base with two kinds in one collection: a cursor walk over the base reaches every row of every kind, once.
@Entity("mg_animals")
@TableInheritance(column = "kind")
sealed class MgAnimal {
    abstract val name: String
}

@ChildEntity("dog")
data class MgDog(@Id @Generated(IdStrategy.OBJECT_ID) val id: String? = null, override val name: String, val breed: String? = null) : MgAnimal()

@ChildEntity("cat")
data class MgCat(@Id @Generated(IdStrategy.OBJECT_ID) val id: String? = null, override val name: String, val lives: Int = 9) : MgAnimal()

interface MgAnimals : CrudRepository<MgAnimal, String>
@Repository("mongo") interface MongoAnimals : MgAnimals

class MongoInheritanceCursorTest {
    private val opened = mutableListOf<Orm>()
    @AfterEach fun closeAll() { opened.forEach { runCatching { it.close() } }; opened.clear() }

    private fun animals(): MgAnimals = try {
        val orm = Orm { synchronize = true; mongo("mongo", env("MONGO_URI", "mongodb://localhost:57017/?replicaSet=rs0"), database = "kest_inheritance") }
            .also { opened += it; it.connection("mongo").ping() }
        MongoAnimals_Impl(orm)
    } catch (e: Exception) { assumeTrue(false, "MongoDB is not reachable on 57017 (tools/test-infra.sh up mongo)"); throw e }

    @Test fun `a cursor walk over a MongoDB base pages every row of every kind once`() {
        val repo = animals()
        repo.deleteAll()
        val names = listOf("Rex", "Tom", "Ann", "Kit", "Bo")
        names.forEachIndexed { i, n -> if (i % 2 == 0) repo.insert(MgDog(name = n)) else repo.insert(MgCat(name = n)) }
        val seen = mutableListOf<String>()
        var cursor: String? = null
        var pages = 0
        do {
            val page = repo.findCursor(Query.ALL, "name", false, cursor, 2)
            seen += page.items.map { it.name }
            cursor = page.nextCursor
            pages++
        } while (cursor != null && pages < 10)
        assertEquals(names.sorted(), seen)
        assertEquals(3, pages)
    }
}
