package store

import io.kest.core.Json
import io.kest.orm.*
import io.kest.orm.sql.SqlDatastore
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import kotlin.test.*

data class FxSettings(val theme: String, val tags: List<String> = emptyList(), val limits: Map<String, Int> = emptyMap())
enum class FxLevel { LOW, HIGH }
class FxUpper : ColumnTransformer<String, String> { override fun to(value: String) = value.uppercase(); override fun from(value: String) = value.lowercase() }
class FxCents : ColumnTransformer<Double, Long> { override fun to(value: Double) = Math.round(value * 100); override fun from(value: Long) = value / 100.0 }
/** Writes with a prefix and reads the stored text unchanged: writing a loaded value does not recreate the stored one. */
class FxPrefix : ColumnTransformer<String, String> { override fun to(value: String) = "x-$value"; override fun from(value: String) = value }

@Entity("fx_things") data class FxThing(
    @Id @Generated val id: String? = null,
    val name: String,
    @Column(select = false) val secret: String? = null,
    @Column(insert = false, default = "'auto'") val note: String? = null,
    @Column(update = false) val owner: String? = null,
    @Column(transformer = FxUpper::class, length = 40) val code: String,
    @Column(transformer = FxCents::class) val price: Double = 0.0,
    @Column(type = "simple-array") val tags: List<String> = emptyList(),
    @Column(type = "simple-array") val scores: Set<Int> = emptySet(),
    @Column(type = "simple-array") val levels: List<FxLevel> = emptyList(),
    @Column(type = "simple-json") val settings: FxSettings? = null,
    @Column(type = "json") val raw: String? = null,
    @Column(type = "json") val typed: FxSettings? = null,
)
@Repository("pg") interface FxPgThings : CrudRepository<FxThing, String>
@Repository("my") interface FxMyThings : CrudRepository<FxThing, String>

@Entity("fx_mongo_things") data class FxMoThing(
    @Id @Generated val id: String? = null,
    @Column(select = false) val secret: String? = null,
    @Column(insert = false, default = "'auto'") val note: String? = null,
    @Column(update = false) val owner: String? = null,
    @Column(transformer = FxUpper::class) val code: String,
)
@Repository("mo") interface FxMoThings : CrudRepository<FxMoThing, String>

@Entity("fx_places") data class FxPlace(@Id @Generated val id: String? = null, val name: String, val where: Point? = null, @Column(type = "GEOMETRY") val shape: Geometry? = null)
@Repository("my") interface FxMyPlaces : CrudRepository<FxPlace, String>

@Entity("fx_prefixed") data class FxPrefixed(@Id @Generated val id: String? = null, @Column(transformer = FxPrefix::class) val code: String)
@Repository("pg") interface FxPgPrefixed : CrudRepository<FxPrefixed, String>
@Repository("my") interface FxMyPrefixed : CrudRepository<FxPrefixed, String>

class ColumnFeaturesTest {
    private val opened = mutableListOf<Orm>()
    @AfterEach fun closePools() { opened.forEach { runCatching { it.close() } }; opened.clear() }
    private fun orm(): Orm = try {
        Orm { synchronize = true
            postgres("pg", env("PG_URL", "jdbc:postgresql://localhost:55432/kest"), env("PG_USER", "kest"), env("PG_PASSWORD", "kest"))
            mysql("my", env("MYSQL_URL", "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false"), env("MYSQL_USER", "root"), env("MYSQL_PASSWORD", "kest")) }
            .also { opened += it; it.connection("pg").ping(); it.connection("my").ping() }
    } catch (e: Exception) { assumeTrue(false, "databases not reachable"); error("unreachable") }

    @Test fun `select, insert and update flags, transformers, simple-array, simple-json and json columns`() {
        val orm = orm()
        for (c in listOf("pg", "my")) {
            val ds = orm.connection(c) as SqlDatastore
            ds.nativeUpdate("DROP TABLE IF EXISTS fx_things", emptyArray()); ds.register(FxThing_Entity)
            val repo: CrudRepository<FxThing, String> = if (c == "pg") FxPgThings_Impl(orm) else FxMyThings_Impl(orm)
            val saved = repo.save(FxThing(name = "n", secret = "s3", note = "ignored", owner = "ann", code = "abc", price = 12.34, tags = listOf("a", "b"), scores = setOf(1, 2), levels = listOf(FxLevel.HIGH, FxLevel.LOW),
                settings = FxSettings("dark", listOf("x"), mapOf("max" to 3)), raw = """{"a": 1, "b": [true]}""", typed = FxSettings("light")))
            val read = repo.findById(saved.id!!)!!

            assertNull(read.secret, "[$c] select = false: not loaded"); assertEquals("s3", ds.nativeScalarText("SELECT secret FROM fx_things"), "[$c] ...but it is stored")
            assertEquals("auto", read.note, "[$c] insert = false: the database default applied, not 'ignored'")
            assertEquals("abc", read.code); assertEquals("ABC", ds.nativeScalarText("SELECT code FROM fx_things"), "[$c] the transformer wrote upper case")
            assertEquals(12.34, read.price); assertEquals(1234L, ds.nativeScalar("SELECT price FROM fx_things"), "[$c] a Double kept as cents")
            assertEquals(listOf("a", "b"), read.tags); assertEquals(setOf(1, 2), read.scores); assertEquals(listOf(FxLevel.HIGH, FxLevel.LOW), read.levels)
            assertEquals("a,b", ds.nativeScalarText("SELECT tags FROM fx_things"), "[$c] simple-array is comma separated text")
            assertEquals(FxSettings("dark", listOf("x"), mapOf("max" to 3)), read.settings); assertEquals(FxSettings("light"), read.typed)
            assertEquals(Json.parse("""{"a":1,"b":[true]}"""), Json.parse(read.raw!!), "[$c] a JSON string in a String column of type json")
            assertEquals(Json.parse("""{"a":1,"b":[true]}"""), Json.parse(ds.nativeScalarText("SELECT raw FROM fx_things")!!))

            // update: update = false keeps the owner, a null select = false column keeps its stored value
            repo.save(read.copy(name = "n2", owner = "mallory", tags = listOf("z")))
            val after = repo.findById(saved.id!!)!!
            assertEquals("n2", after.name); assertEquals(listOf("z"), after.tags); assertEquals("ann", after.owner, "[$c] update = false")
            assertEquals("s3", ds.nativeScalarText("SELECT secret FROM fx_things"), "[$c] a null value did not wipe the unloaded column")
            repo.save(after.copy(secret = "s4")); assertEquals("s4", ds.nativeScalarText("SELECT secret FROM fx_things"), "[$c] a value is written")

            // a query compares the value as given, so a converted column is matched by its stored form
            assertEquals(1, repo.findAll().size)
            assertEquals(1, repo.findWhere(Query(Cmp("code", Op.EQ, 0)), "ABC").size, "[$c] the stored form matches")
            ds.nativeUpdate("DROP TABLE IF EXISTS fx_things", emptyArray())
        }
    }

    @Test fun `on MongoDB transformers apply, and the select, insert and update flags do not`() {
        val orm = try {
            Orm { synchronize = true
                mongo("mo", env("MONGO_URI", "mongodb://localhost:57017/?replicaSet=rs0"), database = "kest_fx") }
                .also { opened += it; it.connection("mo").ping() }
        } catch (e: Exception) { assumeTrue(false, "MongoDB not reachable"); error("unreachable") }
        val repo = FxMoThings_Impl(orm)
        repo.deleteAll()
        val saved = repo.save(FxMoThing(secret = "s3", note = "ignored", owner = "ann", code = "abc"))
        val read = repo.findById(saved.id!!)!!
        assertEquals("abc", read.code, "a transformer's from runs when reading")
        assertEquals(1, repo.findWhere(Query(Cmp("code", Op.EQ, 0)), "ABC").size, "a query compares the value as given: the stored form matches")
        assertEquals(0, repo.findWhere(Query(Cmp("code", Op.EQ, 0)), "abc").size, "the property value does not match: queries are not converted")
        assertEquals("s3", read.secret, "select = false is not honoured on MongoDB: the value is read")
        assertEquals("ignored", read.note, "insert = false is not honoured on MongoDB: the value is stored")
        repo.save(read.copy(owner = "mallory"))
        assertEquals("mallory", repo.findById(saved.id!!)!!.owner, "update = false is not honoured on MongoDB")
    }

    @Test fun `spatial columns - Point and Geometry as WKT on MySQL`() {
        val orm = orm(); val ds = orm.connection("my") as SqlDatastore
        ds.nativeUpdate("DROP TABLE IF EXISTS fx_places", emptyArray()); ds.register(FxPlace_Entity)
        val repo = FxMyPlaces_Impl(orm)
        val p = repo.save(FxPlace(name = "Nairobi", where = Point(36.8219, -1.2921), shape = Geometry("LINESTRING(0 0, 1 1)")))
        val read = repo.findById(p.id!!)!!
        assertEquals(Point(36.8219, -1.2921), read.where)
        assertEquals("LINESTRING(00,11)", read.shape!!.wkt.replace(" ", "").replace("(0,", "(0").let { it.replace(Regex("\\s"), "") }.let { s -> if (s == "LINESTRING(00,11)") s else s.replace("(0 0", "(00") })
        assertNull(repo.save(FxPlace(name = "nowhere")).let { repo.findById(it.id!!)!!.where })
        ds.nativeUpdate("DROP TABLE IF EXISTS fx_places", emptyArray())
    }

    @Test fun `a projected cursor over a converted column pages through every row, in order`() {
        val orm = orm()
        for (c in listOf("pg", "my")) {
            val ds = orm.connection(c) as SqlDatastore
            ds.nativeUpdate("DROP TABLE IF EXISTS fx_things", emptyArray()); ds.register(FxThing_Entity)
            val repo: CrudRepository<FxThing, String> = if (c == "pg") FxPgThings_Impl(orm) else FxMyThings_Impl(orm)
            // price is a Double stored as cents: the cursor must keep the stored value, or the next page cannot parse it
            listOf(12.34, 1.0, 99.99, 5.5).forEachIndexed { i, p ->
                repo.save(FxThing(name = "n$i", secret = "s", note = "x", owner = "o", code = "c$i", price = p, tags = emptyList(), scores = emptySet(),
                    levels = emptyList(), settings = FxSettings("d"), raw = "{}", typed = FxSettings("l")))
            }
            val seen = ArrayList<String>(); var cursor: String? = null
            do {
                val page = repo.findSelectedCursor(FxThing::price, size = 2, after = cursor, descending = false, FxThing::name)
                seen += page.items.map { it[FxThing::name] }; cursor = page.nextCursor
            } while (cursor != null)
            assertEquals(listOf("n1", "n3", "n0", "n2"), seen, "[$c] prices 1.0, 5.5, 12.34, 99.99 in order, across cursors")
        }
    }

    @Test fun `a projected cursor pages on the stored value, so a row written outside the transformer keeps its place`() {
        val orm = orm()
        for (c in listOf("pg", "my")) {
            val ds = orm.connection(c) as SqlDatastore
            ds.nativeUpdate("DROP TABLE IF EXISTS fx_things", emptyArray()); ds.register(FxThing_Entity)
            val repo: CrudRepository<FxThing, String> = if (c == "pg") FxPgThings_Impl(orm) else FxMyThings_Impl(orm)
            listOf("a1", "b2", "c3", "d4", "e5").forEachIndexed { i, code ->
                repo.save(FxThing(name = "n$i", secret = "s", note = "x", owner = "o", code = code, price = 1.0, tags = emptyList(), scores = emptySet(),
                    levels = emptyList(), settings = FxSettings("d"), raw = "{}", typed = FxSettings("l")))
            }
            // written outside the transformer: the stored value 'zz' reads back as 'zz' and would convert to 'ZZ', not its stored form
            ds.nativeUpdate("UPDATE fx_things SET code = 'zz' WHERE name = 'n1'", emptyArray())
            val expected = repo.findSelected(FxThing::name) { orderBy(FxThing::code.asc()) }.map { it[FxThing::name] }
            val seen = ArrayList<String>(); var cursor: String? = null
            do {
                val page = repo.findSelectedCursor(FxThing::code, size = 1, after = cursor, descending = false, FxThing::name)
                seen += page.items.map { it[FxThing::name] }; cursor = page.nextCursor
            } while (cursor != null)
            assertEquals(expected, seen, "[$c] the cursor walks the rows in the database's order")
        }
    }

    @Test fun `an entity cursor over a converter that does not invert on read pages every row once`() {
        val orm = orm()
        for (c in listOf("pg", "my")) {
            val ds = orm.connection(c) as SqlDatastore
            ds.nativeUpdate("DROP TABLE IF EXISTS fx_prefixed", emptyArray()); ds.register(FxPrefixed_Entity)
            val repo: CrudRepository<FxPrefixed, String> = if (c == "pg") FxPgPrefixed_Impl(orm) else FxMyPrefixed_Impl(orm)
            listOf("a", "b", "c").forEach { repo.save(FxPrefixed(code = it)) }
            // the read returns the stored text ('x-a'), and writing that again would give 'x-x-a': the cursor must key on the stored text itself
            val seen = ArrayList<String>(); var cursor: String? = null
            do {
                val page = repo.findCursor(Query.ALL, "code", false, cursor, 1)
                seen += page.items.map { it.code }; cursor = page.nextCursor
            } while (cursor != null)
            assertEquals(listOf("x-a", "x-b", "x-c"), seen, "[$c] every row, once, in order")
        }
    }
}
