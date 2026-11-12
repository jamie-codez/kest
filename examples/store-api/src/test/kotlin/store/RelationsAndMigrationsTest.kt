package store

import io.kest.orm.*
import io.kest.orm.migrations.*
import io.kest.orm.mongo.mongo
import io.kest.orm.mysql.mysql
import io.kest.orm.postgres.postgres
import io.kest.orm.sql.SqlDatastore
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Entity("owners") data class Owner(@Id @Generated val id: String? = null, val name: String)
@Entity("pets") data class Pet(@Id @Generated val id: String? = null, val ownerId: String, val name: String)

interface OwnerQueries : CrudRepository<Owner, String> { fun findByIdIn(ids: List<String>): List<Owner> }
interface PetQueries : CrudRepository<Pet, String> { fun findByOwnerIdIn(ids: List<String>): List<Pet> }

@Repository("pg") interface PgOwners : OwnerQueries
@Repository("my") interface MyOwners : OwnerQueries
@Repository("mongo") interface MongoOwners : OwnerQueries
@Repository("pg") interface PgPets : PetQueries
@Repository("my") interface MyPets : PetQueries
@Repository("mongo") interface MongoPets : PetQueries

class RelationsAndMigrationsTest {
    companion object {
        lateinit var orm: Orm
        var up = false

        @BeforeAll @JvmStatic fun connect() {
            up = try {
                orm = Orm {
                    synchronize = true
                    postgres("pg", env("PG_URL", "jdbc:postgresql://localhost:55432/kest"), env("PG_USER", "kest"), env("PG_PASSWORD", "kest"))
                    mysql("my", env("MYSQL_URL", "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false"), env("MYSQL_USER", "root"), env("MYSQL_PASSWORD", "kest"))
                    mongo("mongo", env("MONGO_URI", "mongodb://localhost:57017/?replicaSet=rs0"), database = "kest_rel")
                }
                true
            } catch (e: Exception) { println("databases not reachable, skipping: ${e.message}"); false }
        }
    }

    private fun needDb() = assumeTrue(up, "databases not reachable (tools/test-infra.sh up db)")

    // ---------------- relations ----------------
    private class Combo(val name: String, val owners: OwnerQueries, val pets: PetQueries)

    @Test fun `one-to-many and many-to-one load many parents with one query each, on any database and across databases`() {
        needDb()
        val combos = listOf(
            Combo("postgres", PgOwners_Impl(orm), PgPets_Impl(orm)),
            Combo("mysql", MyOwners_Impl(orm), MyPets_Impl(orm)),
            Combo("mongodb", MongoOwners_Impl(orm), MongoPets_Impl(orm)),
            Combo("owners in postgres, pets in mongodb", PgOwners_Impl(orm), MongoPets_Impl(orm)),
            Combo("owners in mongodb, pets in mysql", MongoOwners_Impl(orm), MyPets_Impl(orm)),
        )
        for (c in combos) {
            c.owners.deleteAll(); c.pets.deleteAll()
            val ann = c.owners.save(Owner(name = "Ann")); val bob = c.owners.save(Owner(name = "Bob")); val cy = c.owners.save(Owner(name = "Cy"))
            c.pets.saveAll(listOf(Pet(ownerId = ann.id!!, name = "Rex"), Pet(ownerId = ann.id!!, name = "Tom"), Pet(ownerId = bob.id!!, name = "Kit")))

            var petQueries = 0
            val petsByOwner = Relations.oneToMany(listOf(ann, bob, cy), { it.id!! }, { ids -> petQueries++; c.pets.findByOwnerIdIn(ids) }, { it.ownerId })
            assertEquals(1, petQueries, "[${c.name}] one query for all owners")
            assertEquals(listOf("Rex", "Tom"), petsByOwner[ann]!!.map { it.name }.sorted(), c.name)
            assertEquals(listOf("Kit"), petsByOwner[bob]!!.map { it.name }, c.name)
            assertEquals(emptyList(), petsByOwner[cy], "[${c.name}] an owner without pets maps to an empty list")

            val allPets = c.pets.findAll()
            var ownerQueries = 0
            val ownerOfPet = Relations.manyToOne(allPets, { it.ownerId }, { ids -> ownerQueries++; c.owners.findByIdIn(ids) }, { it.id!! })
            assertEquals(1, ownerQueries, "[${c.name}] one query for all pets")
            assertEquals(setOf("Rex" to "Ann", "Tom" to "Ann", "Kit" to "Bob"), allPets.map { it.name to ownerOfPet[it]!!.name }.toSet(), c.name)
            assertEquals(emptyMap(), Relations.oneToMany(emptyList<Owner>(), { it.id!! }, { c.pets.findByOwnerIdIn(it) }, { it.ownerId }), "no parents, no query")
        }
    }

    @Test fun `many-to-many goes through a join entity in two queries`() {
        class Student(val id: Int, val name: String); class Course(val id: Int, val title: String); class Enrol(val studentId: Int, val courseId: Int)
        var joinQueries = 0; var courseQueries = 0
        val enrol = listOf(Enrol(1, 10), Enrol(1, 11), Enrol(2, 11))
        val courses = listOf(Course(10, "Math"), Course(11, "Art"))
        val students = listOf(Student(1, "Ann"), Student(2, "Bob"), Student(3, "Cy"))
        val result = Relations.manyToMany(students, { it.id }, { ids -> joinQueries++; enrol.filter { it.studentId in ids } }, { it.studentId }, { it.courseId },
            { ids -> courseQueries++; courses.filter { it.id in ids } }, { it.id })
        assertEquals(1 to 1, joinQueries to courseQueries)
        assertEquals(mapOf("Ann" to listOf("Math", "Art"), "Bob" to listOf("Art"), "Cy" to emptyList()), result.entries.associate { (s, cs) -> s.name to cs.map { it.title } })
    }

    // ---------------- migrations ----------------
    private val v1 = Migration.sql(1, "create users", "create table mig_users (id int primary key, name varchar(60) not null);")
    private val v2 = Migration.sql(2, "seed users", """
        -- a comment with a ; semicolon inside
        insert into mig_users (id, name) values (1, 'ann');
        insert into mig_users (id, name) values (2, 'o''brien; the second');
    """)
    private val v3 = Migration.code(3, "rename ann") { store -> store.nativeUpdate("update mig_users set name = 'Ann' where id = 1", emptyArray()) }

    private fun reset(conn: String) {
        val s = orm.connection(conn) as SqlDatastore
        s.nativeUpdate("drop table if exists mig_users", emptyArray()); s.nativeUpdate("drop table if exists kest_migrations", emptyArray())
    }

    @Test fun `migrations apply once in order, split statements safely, detect edits and gaps`() {
        needDb()
        for (conn in listOf("pg", "my")) {
            reset(conn); val store = orm.connection(conn) as SqlDatastore; val migrator = Migrator(orm, conn)
            val first = migrator.migrate(listOf(v3, v1, v2))                                            // order of the list does not matter
            assertEquals(listOf(1L, 2L, 3L), first.applied.map { it.version }, conn)
            assertEquals(2L, store.nativeScalar("select count(*) from mig_users"), "[$conn] the ; inside quotes and comments did not split statements")
            assertEquals(1L, store.nativeScalar("select count(*) from mig_users where name = 'Ann'"), "[$conn] the code migration ran")
            assertEquals(1L, store.nativeScalar("select count(*) from mig_users where name = 'o''brien; the second'"), conn)

            val again = migrator.migrate(listOf(v1, v2, v3))
            assertTrue(again.applied.isEmpty() && again.alreadyApplied == 3, "[$conn] re-running is a no-op")

            val edited = Migration.sql(1, "create users", "create table mig_users (id bigint primary key);")
            assertTrue("changed after it was applied" in assertFailsWith<MigrationException> { migrator.migrate(listOf(edited, v2, v3)) }.message!!, conn)
            assertTrue("not in the code" in assertFailsWith<MigrationException> { migrator.migrate(listOf(v1, v2)) }.message!!, conn)
            val v4 = Migration.sql(4, "add column", "alter table mig_users add column age int;")
            assertEquals(listOf(4L), migrator.migrate(listOf(v1, v2, v3, v4)).applied.map { it.version }, "[$conn] a new migration is applied on top")
            val late = Migration.sql(3, "late one", "select 1")
            assertTrue(assertFailsWith<MigrationException> { migrator.migrate(listOf(v1, v2, late, v4)) }.message!!.isNotEmpty(), conn)
            reset(conn)
        }
    }

    @Test fun `several instances migrating at the same time apply each migration exactly once`() {
        needDb()
        for (conn in listOf("pg", "my")) {
            reset(conn); val store = orm.connection(conn) as SqlDatastore
            val migrations = listOf(v1, Migration.code(2, "slow seed") { s -> Thread.sleep(150); s.nativeUpdate("insert into mig_users (id, name) values (1, 'only once')", emptyArray()) })
            val pool = Executors.newFixedThreadPool(4); val gate = CountDownLatch(1)
            val results = (1..4).map { pool.submit<MigrationResult> { gate.await(); Migrator(orm, conn).migrate(migrations) } }
            gate.countDown()
            val all = results.map { it.get() }; pool.shutdown()
            assertEquals(2, all.sumOf { it.applied.size }, "[$conn] across all instances each migration ran once")
            assertEquals(1L, store.nativeScalar("select count(*) from mig_users"), "[$conn] the seed row exists once (a second run would have hit the primary key)")
            assertEquals(2L, store.nativeScalar("select count(*) from kest_migrations"), conn)
            reset(conn)
        }
    }

    @Test fun `migrations can be read from the classpath`() {
        val ms = Migration.fromClasspath("db/migration")
        assertEquals(listOf(1L to "create things", 2L to "add things"), ms.map { it.version to it.name })
        assertNull(runCatching { Migration.fromClasspath("db/nothing") }.getOrNull())
    }
}
