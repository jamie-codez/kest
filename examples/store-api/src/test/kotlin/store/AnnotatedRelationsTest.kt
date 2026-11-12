package store

import io.kest.orm.*
import io.kest.orm.mongo.MongoDatastore
import io.kest.orm.mongo.mongo
import io.kest.orm.mysql.mysql
import io.kest.orm.postgres.postgres
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@Entity("teams") data class Team(
    @Id @Generated val id: String? = null, val name: String,
    @OneToMany(Player::class, "teamId") val players: List<Player> = emptyList(),
)
@Entity("players") data class Player(
    @Id @Generated val id: String? = null, val teamId: String, val name: String,
    @ManyToOne(Team::class, "teamId") val team: Team? = null,
    @ManyToMany(Skill::class, through = PlayerSkill::class, joinParent = "playerId", joinChild = "skillId") val skills: List<Skill> = emptyList(),
)
@Entity("skills") data class Skill(@Id @Generated val id: String? = null, val name: String)
@Entity("player_skills") data class PlayerSkill(@Id @Generated val id: String? = null, val playerId: String, val skillId: String)

/** Parent in PostgreSQL, children in MongoDB: a relation can name another connection. */
@Entity("customers") data class Customer(
    @Id @Generated val id: String? = null, val name: String,
    @OneToMany(Purchase::class, "customerId", connection = "mongo") val purchases: List<Purchase> = emptyList(),
)
@Entity("purchases") data class Purchase(
    @Id @Generated val id: String? = null, val customerId: String, val amount: Int,
    @ManyToOne(Customer::class, "customerId", connection = "pg") val customer: Customer? = null,
)

@Repository("pg") interface PgTeams : CrudRepository<Team, String>
@Repository("my") interface MyTeams : CrudRepository<Team, String>
@Repository("mongo") interface MongoTeams : CrudRepository<Team, String>
@Repository("pg") interface PgPlayers : CrudRepository<Player, String>
@Repository("my") interface MyPlayers : CrudRepository<Player, String>
@Repository("mongo") interface MongoPlayers : CrudRepository<Player, String>
@Repository("pg") interface Customers : CrudRepository<Customer, String>
@Repository("mongo") interface Purchases : CrudRepository<Purchase, String>

/** Wraps a datastore and counts the queries the relation loader runs. */
private fun Datastore.deleteAll(meta: EntityMeta<*>) = delete(meta, Query.ALL, emptyArray())

private class Counting(private val inner: Datastore, val finds: AtomicInteger) : Datastore by inner {
    override fun <T : Any> find(meta: EntityMeta<T>, query: Query, args: Array<Any?>): List<T> { finds.incrementAndGet(); return inner.find(meta, query, args) }
}

class AnnotatedRelationsTest {
    companion object {
        lateinit var orm: Orm
        val finds = AtomicInteger()
        var up = false

        @BeforeAll @JvmStatic fun connect() {
            up = try {
                orm = Orm {
                    synchronize = true
                    val pg = io.kest.orm.sql.SqlDatastore.create("pg", io.kest.orm.postgres.PostgresDialect, env("PG_URL", "jdbc:postgresql://localhost:55432/kest"), env("PG_USER", "kest"), env("PG_PASSWORD", "kest"))
                    add(Counting(pg, finds))
                    mysql("my", env("MYSQL_URL", "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false"), env("MYSQL_USER", "root"), env("MYSQL_PASSWORD", "kest"))
                    mongo("mongo", env("MONGO_URI", "mongodb://localhost:57017/?replicaSet=rs0"), database = "kest_rel2")
                }
                true
            } catch (e: Exception) { println("databases not reachable, skipping: ${e.message}"); false }
        }
    }

    private class Db(val name: String, val teams: CrudRepository<Team, String>, val players: CrudRepository<Player, String>, val conn: String)

    @Test fun `relations are loaded only when asked, in one batched query per level, on every database`() {
        assumeTrue(up, "databases not reachable")
        val dbs = listOf(Db("postgres", PgTeams_Impl(orm), PgPlayers_Impl(orm), "pg"), Db("mysql", MyTeams_Impl(orm), MyPlayers_Impl(orm), "my"), Db("mongodb", MongoTeams_Impl(orm), MongoPlayers_Impl(orm), "mongo"))
        for (db in dbs) {
            val store = orm.connection(db.conn)
            db.teams.deleteAll(); db.players.deleteAll()
            val reds = db.teams.save(Team(name = "Reds")); val blues = db.teams.save(Team(name = "Blues")); val empty = db.teams.save(Team(name = "Empty"))
            val ann = db.players.save(Player(teamId = reds.id!!, name = "Ann")); val bob = db.players.save(Player(teamId = reds.id!!, name = "Bob")); val cy = db.players.save(Player(teamId = blues.id!!, name = "Cy"))
            store.register(Skill_Entity); store.register(PlayerSkill_Entity); store.deleteAll(Skill_Entity); store.deleteAll(PlayerSkill_Entity)   // entities without a repository need registering for their tables
            val kick = store.insert(Skill_Entity, Skill(name = "kick")); val pass = store.insert(Skill_Entity, Skill(name = "pass"))
            store.insert(PlayerSkill_Entity, PlayerSkill(playerId = ann.id!!, skillId = kick.id!!)); store.insert(PlayerSkill_Entity, PlayerSkill(playerId = ann.id!!, skillId = pass.id!!)); store.insert(PlayerSkill_Entity, PlayerSkill(playerId = bob.id!!, skillId = pass.id!!))

            assertEquals(emptyList(), db.teams.findById(reds.id!!)!!.players, "[${db.name}] nothing is loaded unless you ask")

            finds.set(0)
            val withPlayers = db.teams.fetch(listOf(reds, blues, empty), "players")
            assertEquals(if (db.conn == "pg") 1 else 0, finds.get() , "[${db.name}] one query for all three teams (counted on the PostgreSQL connection)")
            assertEquals(listOf("Ann", "Bob"), withPlayers[0].players.map { it.name }.sorted(), db.name)
            assertEquals(listOf("Cy"), withPlayers[1].players.map { it.name }, db.name); assertEquals(emptyList(), withPlayers[2].players, "[${db.name}] a team without players")

            val teamOf = db.players.fetch(listOf(ann, bob, cy), "team")
            assertEquals(listOf("Reds", "Reds", "Blues"), teamOf.map { it.team!!.name }, "[${db.name}] many-to-one")

            val skilled = db.players.fetch(listOf(ann, bob, cy), "skills")
            assertEquals(listOf(listOf("kick", "pass"), listOf("pass"), emptyList()), skilled.map { p -> p.skills.map { it.name }.sorted() }, "[${db.name}] many-to-many through the join entity")

            val nested = db.teams.fetch(listOf(reds, blues), "players.skills", "players.team")
            val redsAnn = nested[0].players.first { it.name == "Ann" }
            assertEquals(listOf("kick", "pass"), redsAnn.skills.map { it.name }.sorted(), "[${db.name}] nested path players.skills")
            assertEquals("Reds", redsAnn.team!!.name, "[${db.name}] two nested paths under one relation")

            val one = db.teams.findWith(blues.id!!, "players")!!
            assertEquals(listOf("Cy"), one.players.map { it.name }, db.name)
            assertEquals(null, db.teams.findWith("no-such-id", "players"))
            val ex = assertFailsWith<OrmException> { db.teams.fetch(reds, "nope") }
            assertTrue("players" in ex.message!!, "the error lists the declared relations: ${ex.message}")
            assertEquals("Reds", db.teams.findById(reds.id!!)!!.name, "[${db.name}] saving and reading ignore the relation property")
        }
    }

    @Test fun `a relation can cross databases, and loading counts the queries per level`() {
        assumeTrue(up, "databases not reachable")
        val customers = Customers_Impl(orm); val purchases = Purchases_Impl(orm)
        customers.deleteAll(); purchases.deleteAll()
        val a = customers.save(Customer(name = "Acme")); val b = customers.save(Customer(name = "Beta"))
        purchases.saveAll(listOf(Purchase(customerId = a.id!!, amount = 10), Purchase(customerId = a.id!!, amount = 25), Purchase(customerId = b.id!!, amount = 5)))

        val loaded = customers.fetch(customers.findAll(), "purchases")
        assertEquals(mapOf("Acme" to listOf(10, 25), "Beta" to listOf(5)), loaded.associate { it.name to it.purchases.map { p -> p.amount }.sorted() }, "PostgreSQL parents, MongoDB children")
        val back = purchases.fetch(purchases.findAll(), "customer")
        assertEquals(setOf("Acme", "Beta"), back.map { it.customer!!.name }.toSet(), "MongoDB children, PostgreSQL parents")

        finds.set(0); customers.fetch(listOf(a, b), "purchases"); assertEquals(0, finds.get(), "the children were queried on MongoDB, not PostgreSQL")
        finds.set(0); purchases.fetch(purchases.findAll(), "customer"); assertEquals(1, finds.get(), "all purchases' customers were loaded with ONE PostgreSQL query")
    }
}
