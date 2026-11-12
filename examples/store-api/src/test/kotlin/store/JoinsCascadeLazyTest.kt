package store

import io.kest.orm.*
import io.kest.orm.mongo.mongo
import io.kest.orm.mysql.mysql
import io.kest.orm.postgres.PostgresDialect
import io.kest.orm.sql.SqlDatastore
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// ---- queries across relations (Team / Player / Skill come from AnnotatedRelationsTest) ----
interface TeamFinders : CrudRepository<Team, String> { fun findByPlayersName(name: String): List<Team>; fun countByPlayersName(name: String): Long }
interface PlayerFinders : CrudRepository<Player, String> {
    fun findByTeamName(name: String): List<Player>
    fun findBySkillsName(name: String): List<Player>
    fun findByTeamNameAndName(team: String, name: String): List<Player>
}
@Repository("pg") interface PgTeamFinders : TeamFinders
@Repository("my") interface MyTeamFinders : TeamFinders
@Repository("mongo") interface MongoTeamFinders : TeamFinders
@Repository("pg") interface PgPlayerFinders : PlayerFinders
@Repository("my") interface MyPlayerFinders : PlayerFinders

// ---- cascade ----
@Entity("shelves") data class Shelf(
    @Id @Generated val id: String? = null, val name: String,
    @OneToMany(Box::class, "shelfId", cascade = [Cascade.PERSIST, Cascade.REMOVE]) val boxes: List<Box> = emptyList(),
)
@Entity("boxes") data class Box(
    @Id @Generated val id: String? = null, val shelfId: String = "", @Unique val label: String,
    @OneToMany(Thing::class, "boxId", cascade = [Cascade.REMOVE]) val things: List<Thing> = emptyList(),
)
@Entity("things") data class Thing(@Id @Generated val id: String? = null, val boxId: String = "", val name: String)
@Repository("pg") interface PgShelves : CrudRepository<Shelf, String>
@Repository("my") interface MyShelves : CrudRepository<Shelf, String>
@Repository("mongo") interface MongoShelves : CrudRepository<Shelf, String>

// ---- lazy ----
@Entity("authors") data class Author(
    @Id @Generated val id: String? = null, val name: String,
    @OneToMany(Novel::class, "authorId") val novels: Lazy<List<Novel>> = lazyOf(emptyList()),
)
@Entity("novels") data class Novel(@Id @Generated val id: String? = null, val authorId: String, val title: String)
@Repository("pg") interface PgAuthors : CrudRepository<Author, String>
@Repository("my") interface MyAuthors : CrudRepository<Author, String>
@Repository("mongo") interface MongoAuthors : CrudRepository<Author, String>

private class Tally(private val inner: Datastore, val finds: AtomicInteger, val joined: AtomicInteger) : Datastore by inner {
    override fun <T : Any> find(meta: EntityMeta<T>, query: Query, args: Array<Any?>): List<T> { finds.incrementAndGet(); return inner.find(meta, query, args) }
    override fun <T : Any> findJoined(meta: EntityMeta<T>, query: Query, args: Array<Any?>, relation: Relation<T>): List<T>? { joined.incrementAndGet(); return inner.findJoined(meta, query, args, relation) }
}

class JoinsCascadeLazyTest {
    companion object {
        lateinit var orm: Orm
        val finds = AtomicInteger(); val joined = AtomicInteger()
        var up = false
        @BeforeAll @JvmStatic fun connect() {
            up = try {
                orm = Orm {
                    synchronize = true
                    add(Tally(SqlDatastore.create("pg", PostgresDialect, env("PG_URL", "jdbc:postgresql://localhost:55432/kest"), env("PG_USER", "kest"), env("PG_PASSWORD", "kest")), finds, joined))
                    mysql("my", env("MYSQL_URL", "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false"), env("MYSQL_USER", "root"), env("MYSQL_PASSWORD", "kest"))
                    mongo("mongo", env("MONGO_URI", "mongodb://localhost:57017/?replicaSet=rs0"), database = "kest_rel3")
                }
                true
            } catch (e: Exception) { println("databases not reachable, skipping: ${e.message}"); false }
        }
    }
    private fun need() = assumeTrue(up, "databases not reachable")
    private fun Datastore.clear(vararg metas: EntityMeta<*>) = metas.forEach { register(it); delete(it, Query.ALL, emptyArray()) }

    private fun seed(conn: String, teams: CrudRepository<Team, String>, players: CrudRepository<Player, String>): Triple<Team, Team, List<Player>> {
        val store = orm.connection(conn)
        store.clear(Team_Entity, Player_Entity, Skill_Entity, PlayerSkill_Entity)
        val reds = teams.save(Team(name = "Reds")); val blues = teams.save(Team(name = "Blues")); teams.save(Team(name = "Empty"))
        val ann = players.save(Player(teamId = reds.id!!, name = "Ann")); val bob = players.save(Player(teamId = reds.id!!, name = "Bob")); val cy = players.save(Player(teamId = blues.id!!, name = "Cy"))
        val kick = store.insert(Skill_Entity, Skill(name = "kick")); val pass = store.insert(Skill_Entity, Skill(name = "pass"))
        store.insert(PlayerSkill_Entity, PlayerSkill(playerId = ann.id!!, skillId = kick.id!!)); store.insert(PlayerSkill_Entity, PlayerSkill(playerId = bob.id!!, skillId = pass.id!!)); store.insert(PlayerSkill_Entity, PlayerSkill(playerId = ann.id!!, skillId = pass.id!!))
        return Triple(reds, blues, listOf(ann, bob, cy))
    }

    // ================= joins =================
    @Test fun `derived queries filter on related entities with a semi-join, once per parent, on SQL`() {
        need()
        for ((conn, t, p) in listOf(Triple("pg", PgTeams_Impl(orm) to PgTeamFinders_Impl(orm), PgPlayers_Impl(orm) to PgPlayerFinders_Impl(orm)), Triple("my", MyTeams_Impl(orm) to MyTeamFinders_Impl(orm), MyPlayers_Impl(orm) to MyPlayerFinders_Impl(orm)))) {
            seed(conn, t.first, p.first)
            assertEquals(listOf("Reds"), t.second.findByPlayersName("Ann").map { it.name }, "[$conn] one-to-many filter")
            assertEquals(listOf("Reds"), t.second.findByPlayersName("Bob").map { it.name })
            assertEquals(1L, t.second.countByPlayersName("Ann"), "[$conn] count over a relation")
            assertEquals(emptyList(), t.second.findByPlayersName("Nobody"))
            assertEquals(listOf("Ann", "Bob"), p.second.findByTeamName("Reds").map { it.name }.sorted(), "[$conn] many-to-one filter")
            assertEquals(listOf("Ann", "Bob"), p.second.findBySkillsName("pass").map { it.name }.sorted(), "[$conn] many-to-many filter (a player with two matching skills is still returned once)")
            assertEquals(listOf("Ann"), p.second.findBySkillsName("kick").map { it.name })
            assertEquals(listOf("Bob"), p.second.findByTeamNameAndName("Reds", "Bob").map { it.name }, "[$conn] a relation filter combined with a plain one")
        }
    }

    @Test fun `MongoDB filters on a relation by looking the related ids up first`() {
        need()
        val teams = MongoTeams_Impl(orm); val players = MongoPlayers_Impl(orm)
        seed("mongo", teams, players)
        assertEquals(listOf("Reds"), MongoTeamFinders_Impl(orm).findByPlayersName("Ann").map { it.name })
    }

    @Test fun `join fetch loads parents with their children in one query, and falls back where a join is impossible`() {
        need()
        val teams = PgTeams_Impl(orm); val players = PgPlayers_Impl(orm)
        val (reds, _, _) = seed("pg", teams, players)
        finds.set(0); joined.set(0)
        val all = teams.findAllJoined("players")
        assertEquals(0, finds.get(), "no second query"); assertEquals(1, joined.get(), "ONE joined query")
        assertEquals(mapOf("Reds" to listOf("Ann", "Bob"), "Blues" to listOf("Cy"), "Empty" to emptyList()), all.associate { it.name to it.players.map { p -> p.name }.sorted() }, "a parent without children survives the LEFT JOIN")
        val one = teams.findJoined(reds.id!!, "players")!!
        assertEquals(listOf("Ann", "Bob"), one.players.map { it.name }.sorted())
        val toOne = players.findAllJoined("team")
        assertEquals(setOf("Ann" to "Reds", "Bob" to "Reds", "Cy" to "Blues"), toOne.map { it.name to it.team!!.name }.toSet(), "many-to-one by join")
        finds.set(0); joined.set(0); val viaJoin = players.findAllJoined("skills")                          // many-to-many through a join entity: two LEFT JOINs, still one query
        assertEquals(setOf("Ann" to 2, "Bob" to 1, "Cy" to 0), viaJoin.map { it.name to it.skills.size }.toSet()); assertEquals(0, finds.get(), "no second query"); assertEquals(1, joined.get())
        val mongo = MongoTeams_Impl(orm); val mongoPlayers = MongoPlayers_Impl(orm)
        val (mReds, _, _) = seed("mongo", mongo, mongoPlayers)
        assertEquals(listOf("Ann", "Bob"), mongo.findJoined(mReds.id!!, "players")!!.players.map { it.name }.sorted(), "MongoDB falls back to batched loading")
        assertFailsWith<OrmException> { teams.findAllJoined("nope") }
    }

    // ================= cascade =================
    @Test fun `cascade persist saves children with their foreign key in one transaction, remove deletes the tree`() {
        need()
        for ((conn, shelves) in listOf("pg" to PgShelves_Impl(orm), "my" to MyShelves_Impl(orm), "mongo" to MongoShelves_Impl(orm))) {
            val store = orm.connection(conn)
            store.clear(Shelf_Entity, Box_Entity, Thing_Entity)
            val run = UUID.randomUUID().toString().take(6)

            val saved = shelves.save(Shelf(name = "Top", boxes = listOf(Box(label = "a-$run"), Box(label = "b-$run"))))
            assertNotNull(saved.id); assertTrue(saved.boxes.all { it.id != null && it.shelfId == saved.id }, "[$conn] children were saved, their foreign key set to the new parent's id")
            assertEquals(2L, store.count(Box_Entity, Query(Cmp("shelfId", Op.EQ, 0)), arrayOf(saved.id)), "[$conn] rows exist in the database")
            assertEquals(listOf("a-$run", "b-$run"), shelves.fetch(saved.copy(boxes = emptyList()), "boxes").boxes.map { it.label }.sorted())

            val box = saved.boxes.first()
            store.insert(Thing_Entity, Thing(boxId = box.id!!, name = "spanner")); store.insert(Thing_Entity, Thing(boxId = box.id!!, name = "hammer"))
            assertEquals(2L, store.count(Thing_Entity, Query.ALL, emptyArray()))

            assertTrue(shelves.deleteById(saved.id!!), conn)
            assertEquals(0L, store.count(Shelf_Entity, Query.ALL, emptyArray()), "[$conn] parent removed"); assertEquals(0L, store.count(Box_Entity, Query.ALL, emptyArray()), "[$conn] children removed")
            assertEquals(0L, store.count(Thing_Entity, Query.ALL, emptyArray()), "[$conn] grandchildren removed through the nested cascade")

            // a failure while saving a child undoes the parent and the children saved before it
            val dup = "dup-$run"
            assertFailsWith<DuplicateKeyException> { shelves.save(Shelf(name = "Doomed", boxes = listOf(Box(label = dup), Box(label = "ok-$run"), Box(label = dup)))) }
            assertEquals(0L, store.count(Shelf_Entity, Query.ALL, emptyArray()), "[$conn] the parent was rolled back")
            assertEquals(0L, store.count(Box_Entity, Query.ALL, emptyArray()), "[$conn] and so were the children saved before the failure")

            // an unloaded relation is not touched: saving the parent alone leaves existing children alone
            val keep = shelves.save(Shelf(name = "Keep", boxes = listOf(Box(label = "k-$run"))))
            shelves.save(keep.copy(name = "Renamed", boxes = emptyList()))
            assertEquals(1L, store.count(Box_Entity, Query.ALL, emptyArray()), "[$conn] an empty list persists nothing and removes nothing (no orphan removal)")
        }
    }

    // ================= lazy =================
    @Test fun `a Lazy relation runs its query on first access, once, and fetch() loads it eagerly`() {
        need()
        for ((conn, authors) in listOf("pg" to PgAuthors_Impl(orm), "my" to MyAuthors_Impl(orm), "mongo" to MongoAuthors_Impl(orm))) {
            val store = orm.connection(conn)
            store.clear(Author_Entity, Novel_Entity)
            val a = authors.save(Author(name = "Ada")); authors.save(Author(name = "Bo"))
            store.insert(Novel_Entity, Novel(authorId = a.id!!, title = "One")); store.insert(Novel_Entity, Novel(authorId = a.id!!, title = "Two"))

            finds.set(0)
            val read = authors.findById(a.id!!)!!
            assertFalse(read.novels.isInitialized(), "[$conn] reading the author did not load the novels")
            val reads = finds.get()
            assertEquals(listOf("One", "Two"), read.novels.value.map { it.title }.sorted(), "[$conn] first access loads")
            assertTrue(read.novels.isInitialized())
            if (conn == "pg") assertEquals(reads + 1, finds.get(), "exactly ONE query for the first access")
            read.novels.value; if (conn == "pg") assertEquals(reads + 1, finds.get(), "the second access is free")

            val everyone = authors.findAll()
            assertTrue(everyone.all { !it.novels.isInitialized() }, "[$conn] every entity read gets its own lazy loader")
            assertEquals(mapOf("Ada" to 2, "Bo" to 0), everyone.associate { it.name to it.novels.value.size }, conn)

            val eager = authors.fetch(authors.findById(a.id!!)!!, "novels")
            assertTrue(eager.novels.isInitialized(), "[$conn] fetch() loads a Lazy property now")
            assertEquals(2, eager.novels.value.size)
            assertEquals("Renamed", authors.save(authors.findById(a.id!!)!!.copy(name = "Renamed")).name, "saving an entity with an unloaded Lazy touches nothing else")
            assertNull(authors.findById("missing"))
        }
    }
}
