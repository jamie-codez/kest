package store

import io.kest.orm.*
import io.kest.orm.migrations.*
import io.kest.orm.mysql.MySqlDialect
import io.kest.orm.mongo.MongoDatastore
import io.kest.orm.mongo.mongo
import io.kest.orm.postgres.PostgresDialect
import io.kest.orm.sql.SqlDatastore
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.io.File
import java.math.BigDecimal
import kotlin.test.*

@Entity("schema_widgets")
@Index("label")
@Index("sku", "colour", unique = true, name = "uq_widget_sku_colour")
data class Widget(
    @Id val id: String,
    @Column(length = 40, comment = "display name") val label: String,
    @Column(precision = 10, scale = 2, default = "0") val price: BigDecimal = BigDecimal.ZERO,
    @Column(type = "text") val notes: String? = null,
    @Column(default = "'draft'", index = true) val status: String = "draft",
    val sku: String = "", val colour: String = "",
)

class SchemaTest {
    companion object {
        lateinit var orm: Orm
        var up = false
        @BeforeAll @JvmStatic fun connect() {
            up = try {
                orm = Orm {
                    add(SqlDatastore.create("pg", PostgresDialect, env("PG_URL", "jdbc:postgresql://localhost:55432/kest"), env("PG_USER", "kest"), env("PG_PASSWORD", "kest")))
                    add(SqlDatastore.create("my", MySqlDialect, env("MYSQL_URL", "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false"), env("MYSQL_USER", "root"), env("MYSQL_PASSWORD", "kest")))
                }
                (orm.connection("pg") as SqlDatastore).ping(); (orm.connection("my") as SqlDatastore).ping(); true
            } catch (e: Exception) { println("databases not reachable, skipping: ${e.message}"); false }
        }
    }

    private fun migration(g: GeneratedMigration) = Migration.sql(g.version, g.name, g.up.readText(), g.down.readText())

    @Test fun `column options, indexes and generated migrations round-trip on PostgreSQL and MySQL`() {
        assumeTrue(up, "databases not reachable")
        for (conn in listOf("pg", "my")) {
            val store = orm.connection(conn) as SqlDatastore
            val d = store.sqlDialect
            store.executeDdl(listOf("DROP TABLE IF EXISTS schema_widgets", "DROP TABLE IF EXISTS kest_migrations"))
            store.register(Widget_Entity)                       // no synchronize: the table does not exist yet
            val dir = kotlin.io.path.createTempDirectory("kest-mig").toFile().also { it.deleteOnExit() }
            val gen = MigrationGenerator(orm, conn)
            val migrator = Migrator(orm, conn)
            val applied = ArrayList<Migration>()

            // 1. an empty database: the generated migration creates the table with every @Column option
            assertEquals(listOf("create table schema_widgets"), gen.preview(), conn)
            val first = gen.generate("create widgets", dir, version = 20260101000001)!!
            val upSql = first.up.readText()
            assertTrue("VARCHAR(40)" in upSql.uppercase(), "$conn: length is honoured: $upSql")
            assertTrue(Regex("(NUMERIC|DECIMAL)\\(10,2\\)").containsMatchIn(upSql.uppercase()), "$conn: precision and scale")
            assertTrue("DEFAULT 'draft'" in upSql && "DEFAULT 0" in upSql, "$conn: defaults: $upSql")
            assertTrue("CREATE UNIQUE INDEX" in upSql && "uq_widget_sku_colour" in upSql, "$conn: composite unique")
            assertEquals(listOf("V20260101000001__create_widgets.sql", "U20260101000001__create_widgets.sql"), File(dir, "migrations.txt").readLines().filter { it.isNotBlank() })
            applied += migration(first); migrator.migrate(applied)
            assertEquals(emptyList(), gen.preview(), "$conn: after applying it the database matches the code")
            if (conn == "pg") assertEquals("display name", store.nativeScalarText("select col_description('schema_widgets'::regclass, (select ordinal_position from information_schema.columns where table_name='schema_widgets' and column_name='label'))"), "comment is stored")

            // the table works with the entity
            store.insert(Widget_Entity, Widget("w1", "Gizmo", BigDecimal("12.50"), "n", sku = "A", colour = "red"))
            assertEquals(BigDecimal("12.50"), store.findById(Widget_Entity, "w1")!!.price.setScale(2))
            assertFailsWith<DuplicateKeyException>("$conn: the composite unique index holds") { store.insert(Widget_Entity, Widget("w2", "Other", sku = "A", colour = "red")) }
            store.insert(Widget_Entity, Widget("w3", "Other", sku = "A", colour = "blue"))

            // 2. drift: someone changed the database by hand
            val drift = listOf(
                "ALTER TABLE schema_widgets ADD COLUMN legacy VARCHAR(10)",
                "ALTER TABLE schema_widgets DROP COLUMN notes",
                if (conn == "pg") "ALTER TABLE schema_widgets ALTER COLUMN label TYPE VARCHAR(10)" else "ALTER TABLE schema_widgets MODIFY COLUMN label VARCHAR(10) NOT NULL",
                *d.dropIndex("schema_widgets", "idx_schema_widgets_label", false).toTypedArray(),
            )
            store.executeDdl(drift)
            val found = gen.preview().toSet()
            assertEquals(setOf("add column schema_widgets.notes", "drop column schema_widgets.legacy", "alter column schema_widgets.label (type)", "create index idx_schema_widgets_label on schema_widgets"), found, conn)

            val fix = gen.generate("fix drift", dir, version = 20260101000002)!!
            applied += migration(fix); migrator.migrate(applied)
            assertEquals(emptyList(), gen.preview(), "$conn: the generated migration repaired the drift")
            assertEquals("Gizmo", store.findById(Widget_Entity, "w1")!!.label, "existing rows survive")

            // 3. revert undoes it, using the generated down script
            assertEquals(listOf(20260101000002L), migrator.revert(applied).map { it.version })
            assertEquals(found, gen.preview().toSet(), "$conn: reverting put the drift back")
            migrator.migrate(applied)
            assertEquals(emptyList(), gen.preview())
            assertEquals(listOf(20260101000001L, 20260101000002L), migrator.pending(emptyList()).map { it.version } + applied.map { it.version }, "pending is empty once everything ran")

            // nothing to do now
            assertNull(gen.generate("nothing", dir))
            store.executeDdl(listOf("DROP TABLE IF EXISTS schema_widgets", "DROP TABLE IF EXISTS kest_migrations"))
        }
    }

    @Test fun `type names from both databases compare equal to the types the code wants`() {
        fun n(name: String, size: Int? = null, scale: Int? = null) = io.kest.orm.sql.TypeNorm.normalize(name, size, scale)
        assertEquals(n("int4"), n("INTEGER")); assertEquals(n("int8"), n("BIGINT")); assertEquals(n("bool"), n("BOOLEAN")); assertEquals(n("tinyint", 1), n("boolean"))
        assertEquals("varchar(40)", n("varchar", 40)); assertEquals("varchar(40)", n("VARCHAR(40)")); assertEquals("decimal(10,2)", n("numeric", 10, 2)); assertEquals(n("timestamptz"), n("TIMESTAMP WITH TIME ZONE"))
        assertEquals(n("datetime", 6), n("timestamp")); assertEquals("text", n("varchar", Int.MAX_VALUE)); assertEquals("text", n("longtext")); assertEquals("bytes", n("bytea")); assertEquals("bytes", n("LONGBLOB"))
        assertEquals(io.kest.orm.sql.TypeNorm.normalizeDefault("'draft'::text"), io.kest.orm.sql.TypeNorm.normalizeDefault("draft"))
        assertEquals(io.kest.orm.sql.TypeNorm.normalizeDefault("now()"), io.kest.orm.sql.TypeNorm.normalizeDefault("CURRENT_TIMESTAMP"))
    }

    @Test fun `MongoDB migrations are generated from the indexes the entities ask for, applied once, and reverted`() {
        val mongoOrm = try { Orm { mongo("mg", env("MONGO_URI", "mongodb://localhost:57017/?replicaSet=rs0"), database = "kest_mig") }.also { (it.connection("mg") as MongoDatastore).db.listCollectionNames().toList() } }
                       catch (e: Exception) { assumeTrue(false, "mongo not reachable"); return }
        val store = mongoOrm.connection("mg") as MongoDatastore
        store.db.drop()
        store.register(Widget_Entity)
        val dir = kotlin.io.path.createTempDirectory("kest-mongo-mig").toFile().also { it.deleteOnExit() }
        val gen = io.kest.orm.mongo.MongoMigrationGenerator(mongoOrm, "mg")
        assertEquals(setOf("create collection schema_widgets", "create index idx_schema_widgets_label on schema_widgets", "create unique index uq_widget_sku_colour on schema_widgets", "create index idx_schema_widgets_status on schema_widgets"), gen.preview().toSet())
        val file = gen.generate("create widgets", dir, 20260101000001)!!
        assertTrue(file.readText().contains("createIndex"))
        val migrations = listOf(io.kest.orm.mongo.MongoMigration.operations(20260101000001, "create widgets",
            @Suppress("UNCHECKED_CAST") (io.kest.core.Json.parseObject(file.readText())["up"] as List<Map<String, Any?>>),
            @Suppress("UNCHECKED_CAST") (io.kest.core.Json.parseObject(file.readText())["down"] as List<Map<String, Any?>>)))
        val migrator = io.kest.orm.mongo.MongoMigrator(mongoOrm, "mg")
        assertEquals(1, migrator.migrate(migrations).size); assertEquals(0, migrator.migrate(migrations).size, "applied once")
        assertEquals(emptyList(), gen.preview(), "the database now matches the code")
        store.insert(Widget_Entity, Widget("w1", "A", sku = "s", colour = "c"))
        assertFailsWith<DuplicateKeyException> { store.insert(Widget_Entity, Widget("w2", "B", sku = "s", colour = "c")) }
        // drift: drop an index by hand
        store.db.getCollection("schema_widgets").dropIndex("idx_schema_widgets_label")
        assertEquals(listOf("create index idx_schema_widgets_label on schema_widgets"), gen.preview())
        assertEquals(listOf(20260101000001L), migrator.revert(migrations).map { it.version })
        assertEquals(0, store.db.getCollection("schema_widgets").estimatedDocumentCount(), "reverting dropped the collection the migration created")
        assertEquals(emptyList(), migrator.revert(migrations), "nothing left to revert")
        store.db.drop()
    }
}
