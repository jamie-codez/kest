package store

import io.kest.orm.*
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import kotlin.test.*

// Single-table inheritance: the base and its children share one table, and a `kind` column tells the rows apart.
@Entity("ti_animals")
@TableInheritance(column = "kind")
sealed class TiAnimal {
    abstract val name: String
}

@ChildEntity("dog")
data class TiDog(@Id @Generated val id: Long? = null, override val name: String, val breed: String? = null) : TiAnimal()

@ChildEntity("cat")
data class TiCat(@Id @Generated val id: Long? = null, override val name: String, val lives: Int = 9) : TiAnimal()

interface TiAnimals : CrudRepository<TiAnimal, Long> { fun findByName(name: String): List<TiAnimal> }
interface TiDogs : CrudRepository<TiDog, Long> { fun findByName(name: String): List<TiDog> }
interface TiCats : CrudRepository<TiCat, Long> { fun findByName(name: String): List<TiCat> }
@Repository("pg") interface PgAnimals : TiAnimals
@Repository("my") interface MyAnimals : TiAnimals
@Repository("pg") interface PgDogs : TiDogs
@Repository("my") interface MyDogs : TiDogs
@Repository("pg") interface PgCats : TiCats
@Repository("my") interface MyCats : TiCats

// The same, with a key the application supplies: saving a child then upserts, so it must not overwrite another kind's row.
@Entity("ti_plants")
@TableInheritance(column = "kind")
sealed class TiPlant {
    abstract val label: String
}

@ChildEntity("tree")
data class TiTree(@Id val code: String, override val label: String, val height: Int? = null) : TiPlant()

@ChildEntity("herb")
data class TiHerb(@Id val code: String, override val label: String) : TiPlant()

interface TiTrees : CrudRepository<TiTree, String>
interface TiHerbs : CrudRepository<TiHerb, String>
@Repository("pg") interface PgTrees : TiTrees
@Repository("pg") interface PgHerbs : TiHerbs

class TableInheritanceTest {
    private val opened = mutableListOf<Orm>()
    @AfterEach fun closePools() { opened.forEach { runCatching { it.close() } }; opened.clear() }

    private fun orm(cached: Boolean = false): Orm = try {
        Orm { synchronize = true
            postgres("pg", env("PG_URL", "jdbc:postgresql://localhost:55432/kest"), env("PG_USER", "kest"), env("PG_PASSWORD", "kest"))
            mysql("my", env("MYSQL_URL", "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false"), env("MYSQL_USER", "root"), env("MYSQL_PASSWORD", "kest"))
            if (cached) queryCache("pg") { alwaysEnabled = true } }
            .also { opened += it; it.connection("pg").ping(); it.connection("my").ping() }
    } catch (e: Exception) { assumeTrue(false, "databases not reachable"); error("unreachable") }

    private class Repos(val animals: TiAnimals, val dogs: TiDogs, val cats: TiCats)

    private fun repos(orm: Orm, connection: String): Repos = when (connection) {
        "pg" -> Repos(PgAnimals_Impl(orm), PgDogs_Impl(orm), PgCats_Impl(orm))
        else -> Repos(MyAnimals_Impl(orm), MyDogs_Impl(orm), MyCats_Impl(orm))
    }

    /** Runs [block] once on PostgreSQL and once on MySQL, each with an empty table. */
    private fun bothDatabases(block: (connection: String, r: Repos) -> Unit) = listOf("pg", "my").forEach { c ->
        val r = repos(orm(), c)
        r.animals.deleteAll()
        block(c, r)
    }

    @Test fun `the base returns each row as its own class, and a child only its own rows`() = bothDatabases { c, r ->
        val rex = r.dogs.insert(TiDog(name = "Rex", breed = "lab"))
        val tom = r.cats.insert(TiCat(name = "Tom", lives = 7))
        assertEquals(setOf<TiAnimal>(rex, tom), r.animals.findAll().toSet(), c)
        assertEquals(listOf(rex), r.dogs.findAll(), c)
        assertEquals(listOf(tom), r.cats.findAll(), c)
        assertEquals(2L, r.animals.count(), c)
        assertEquals(1L, r.dogs.count(), c)
        assertEquals(1L, r.cats.count(), c)
    }

    @Test fun `inserting through the base stores the row under the kind of its class`() = bothDatabases { c, r ->
        val kit = r.animals.insert(TiCat(name = "Kit")) as TiCat
        assertEquals(listOf(kit), r.cats.findAll(), c)
        assertEquals(emptyList(), r.dogs.findAll(), c)
        assertEquals(kit, r.animals.findById(kit.id!!), c)
    }

    @Test fun `a child cannot see, update or delete a row of another kind`() = bothDatabases { c, r ->
        val tom = r.cats.insert(TiCat(name = "Tom", lives = 7))
        val id = tom.id!!
        assertNull(r.dogs.findById(id), c)
        assertFalse(r.dogs.deleteById(id), c)
        assertFails(c) { r.dogs.update(TiDog(id = id, name = "Not a dog", breed = "x")) }
        assertEquals(tom, r.cats.findById(id), c)
    }

    @Test fun `a child updates its own rows, and the other kinds' columns stay empty`() = bothDatabases { c, r ->
        val rex = r.dogs.insert(TiDog(name = "Rex", breed = "lab"))
        r.dogs.update(rex.copy(breed = "poodle"))
        assertEquals(TiDog(rex.id, "Rex", "poodle"), r.dogs.findById(rex.id!!), c)
        assertEquals(TiDog(rex.id, "Rex", "poodle"), r.animals.findById(rex.id!!), c)
    }

    @Test fun `derived methods are scoped to the child, and the base finds every kind`() = bothDatabases { c, r ->
        r.dogs.insert(TiDog(name = "Sam"))
        r.cats.insert(TiCat(name = "Sam"))
        assertEquals(1, r.dogs.findByName("Sam").size, c)
        assertEquals(1, r.cats.findByName("Sam").size, c)
        assertEquals(2, r.animals.findByName("Sam").size, c)
    }

    @Test fun `deleting a child row removes only that row`() = bothDatabases { c, r ->
        val rex = r.dogs.insert(TiDog(name = "Rex"))
        val tom = r.cats.insert(TiCat(name = "Tom"))
        assertTrue(r.dogs.delete(rex), c)
        assertEquals(listOf(tom), r.animals.findAll(), c)
    }

    @Test fun `cached reads keep each class apart, and a write shows at once`() {
        val orm = orm(cached = true)
        val r = repos(orm, "pg")
        r.animals.deleteAll()
        val rex = r.dogs.insert(TiDog(name = "Rex"))
        assertEquals(listOf(rex), r.dogs.findAll())            // the dog list is cached now
        val tom = r.cats.insert(TiCat(name = "Tom"))           // a write drops the cached results
        assertEquals(setOf<TiAnimal>(rex, tom), r.animals.findAll().toSet(), "the base list is not the dog list")
        assertEquals(listOf(tom), r.cats.findAll())
        assertEquals(listOf(rex), r.dogs.findAll())
        assertEquals(2L, r.animals.count())
        assertEquals(1L, r.dogs.count())
    }

    @Test fun `saving a child with a key another kind holds is refused, not an overwrite`() {
        val orm = orm()
        val trees = PgTrees_Impl(orm)
        val herbs = PgHerbs_Impl(orm)
        trees.deleteAll()
        trees.save(TiTree("oak1", "Oak", 20))
        assertFails { herbs.save(TiHerb("oak1", "Mint")) }
        assertEquals(TiTree("oak1", "Oak", 20), trees.findById("oak1"))
        trees.save(TiTree("oak1", "Oak, pruned", 21))            // the same kind: an update
        assertEquals(TiTree("oak1", "Oak, pruned", 21), trees.findById("oak1"))
    }

    @Test fun `a projection of the base reads each row's own subtype, and a property only another subtype stores is null`() = bothDatabases { c, r ->
        r.dogs.save(TiDog(name = "rex", breed = "lab")); r.cats.save(TiCat(name = "tom", lives = 7))
        val byName = r.animals.findAll(listOf("name", "breed")).associate { it.toMap()["name"] to it.toMap()["breed"] }
        assertEquals(mapOf<Any?, Any?>("rex" to "lab", "tom" to null), byName, "[$c] the dog's breed, and null for the cat")
        assertEquals("tom", r.animals.findById(r.cats.findByName("tom").single().id!!, listOf("name"))?.toMap()?.get("name"), "[$c] by id, on the base")
    }

    @Test fun `a projection of the base can select the kind of each row`() = bothDatabases { c, r ->
        r.dogs.save(TiDog(name = "rex", breed = "lab")); r.cats.save(TiCat(name = "tom", lives = 7))
        val kinds = r.animals.findAll(listOf("name", "kind")).associate { it.toMap()["name"] to it.toMap()["kind"] }
        assertEquals(mapOf<Any?, Any?>("rex" to "dog", "tom" to "cat"), kinds, "[$c] the kind of each row, and its name")
    }
}
