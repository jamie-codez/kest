package io.kest.orm.mongo

import io.kest.core.Json
import io.kest.orm.*
import org.bson.Document
import java.io.File
import java.security.MessageDigest
import java.time.Instant

/**
 * A MongoDB migration: code that receives the database (`up`, and optionally `down`), or the operations of a generated migration file.
 * MongoDB has no schema to alter, so a migration is for what does change: indexes, collections, and rewriting stored documents.
 */
class MongoMigration private constructor(val version: Long, val name: String, val checksum: String, internal val up: (MongoDatastore) -> Unit, internal val down: ((MongoDatastore) -> Unit)?) {
    val reversible: Boolean get() = down != null

    companion object {
        /** Code. [revision] stands in for the text code does not have: bump it when you change the migration. */
        @JvmStatic @JvmOverloads fun code(version: Long, name: String, revision: String = "1", down: ((MongoDatastore) -> Unit)? = null, up: (MongoDatastore) -> Unit) =
            MongoMigration(version, name, sha("code:$name:$revision"), up, down)

        /** The operations in a generated file (`createCollection`, `createIndex`, `dropIndex`, `dropCollection`). */
        @JvmStatic fun operations(version: Long, name: String, up: List<Map<String, Any?>>, down: List<Map<String, Any?>>?) =
            MongoMigration(version, name, sha(Json.stringify(up)), { it.applyOps(up) }, down?.let { d -> { s: MongoDatastore -> s.applyOps(d) } })

        /** Reads `V<version>__<name>.json` files listed in `<dir>/migrations.txt`, as [MongoMigrationGenerator] writes them. */
        @JvmStatic fun fromClasspath(dir: String, loader: ClassLoader = Thread.currentThread().contextClassLoader): List<MongoMigration> {
            val index = loader.getResourceAsStream("${dir.trim('/')}/migrations.txt")?.bufferedReader()?.readLines() ?: throw OrmException("No ${dir.trim('/')}/migrations.txt on the classpath")
            return index.map { it.trim() }.filter { it.endsWith(".json") && it.startsWith("V") }.map { file ->
                val m = Regex("^V(\\d+)__(.+)\\.json$").matchEntire(file) ?: throw OrmException("Migration file '$file' must be named V<number>__<name>.json")
                val doc = Json.parseObject(loader.getResourceAsStream("${dir.trim('/')}/$file")!!.bufferedReader().readText())
                @Suppress("UNCHECKED_CAST") operations(m.groupValues[1].toLong(), m.groupValues[2].replace('_', ' '), doc["up"] as List<Map<String, Any?>>, doc["down"] as? List<Map<String, Any?>>)
            }
        }
        private fun sha(t: String) = MessageDigest.getInstance("SHA-256").digest(t.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

/**
 * Applies pending MongoDB migrations once each, in version order, with a checksum guard and a lock so several instances can start together.
 * The history lives in the collection `kest_migrations`.
 */
class MongoMigrator(orm: Orm, connection: String = Orm.DEFAULT) {
    private val store = orm.connection(connection) as? MongoDatastore ?: throw OrmException("Connection '$connection' is not a MongoDB database")
    private val history get() = store.db.getCollection("kest_migrations")
    private val log = io.kest.core.Logger("MongoMigrator")

    fun pending(migrations: List<MongoMigration>): List<MongoMigration> {
        val done = history.find().map { it.getLong("_id") }.toList().toSet()
        return migrations.sortedBy { it.version }.filter { it.version !in done }
    }

    fun migrate(migrations: List<MongoMigration>): List<MongoMigration> = locked {
        val sorted = migrations.sortedBy { it.version }
        sorted.groupBy { it.version }.filterValues { it.size > 1 }.keys.firstOrNull()?.let { throw OrmException("Two migrations have version $it") }
        val done = history.find().toList().associateBy { it.getLong("_id") }
        for (m in sorted) done[m.version]?.let { if (it.getString("checksum") != m.checksum) throw OrmException("Migration ${m.version} '${m.name}' was changed after it was applied (checksum differs). Add a new migration instead.") }
        val missing = done.keys.filter { v -> sorted.none { it.version == v } }
        if (missing.isNotEmpty()) throw OrmException("The database has migrations that are not in the code: $missing")
        val newest = done.keys.maxOrNull() ?: Long.MIN_VALUE
        val applied = ArrayList<MongoMigration>()
        for (m in sorted) {
            if (m.version in done) continue
            if (m.version < newest) throw OrmException("Migration ${m.version} '${m.name}' is older than the newest applied one ($newest); versions must only grow")
            log.log("Applying ${m.version} '${m.name}'")
            m.up(store)
            history.insertOne(Document("_id", m.version).append("name", m.name).append("checksum", m.checksum).append("appliedAt", Instant.now().toString()))
            applied += m
        }
        applied
    }

    @JvmOverloads fun revert(migrations: List<MongoMigration>, steps: Int = 1): List<MongoMigration> = locked {
        val byVersion = migrations.associateBy { it.version }
        val undone = ArrayList<MongoMigration>()
        for (rec in history.find().sort(Document("_id", -1)).limit(steps).toList()) {
            val m = byVersion[rec.getLong("_id")] ?: throw OrmException("Migration ${rec.getLong("_id")} is applied but not in the code, so it cannot be reverted")
            val down = m.down ?: throw OrmException("Migration ${m.version} '${m.name}' has no down step, so it cannot be reverted")
            log.log("Reverting ${m.version} '${m.name}'")
            down(store); history.deleteOne(Document("_id", m.version)); undone += m
        }
        undone
    }

    /** One migrator at a time: a lock document that expires after five minutes, so a crashed instance cannot block the rest for ever. */
    private fun <R> locked(body: () -> R): R {
        val coll = store.db.getCollection("kest_migration_lock")
        val deadline = System.currentTimeMillis() + 60_000
        while (true) {
            coll.deleteMany(Document("_id", "lock").append("expiresAt", Document("\$lt", System.currentTimeMillis())))
            try { coll.insertOne(Document("_id", "lock").append("expiresAt", System.currentTimeMillis() + 300_000)); break }
            catch (e: com.mongodb.MongoWriteException) { if (System.currentTimeMillis() > deadline) throw OrmException("Could not get the migration lock within 60 seconds"); Thread.sleep(100) }
        }
        try { return body() } finally { coll.deleteOne(Document("_id", "lock")) }
    }
}

/** Writes `V<timestamp>__<name>.json` (and the index `migrations.txt`) for the difference between the entities and the database, like [io.kest.orm.migrations.MigrationGenerator] does for SQL. */
class MongoMigrationGenerator(orm: Orm, connection: String = Orm.DEFAULT) {
    private val store = orm.connection(connection) as? MongoDatastore ?: throw OrmException("Connection '$connection' is not a MongoDB database")

    fun preview(): List<String> = store.schemaChanges().map { it.description }

    @JvmOverloads fun generate(name: String, dir: File, version: Long = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss")).toLong()): File? {
        val changes = store.schemaChanges()
        if (changes.isEmpty()) return null
        val safe = name.trim().replace(Regex("[^A-Za-z0-9]+"), "_").trim('_').ifEmpty { "migration" }
        dir.mkdirs()
        val file = File(dir, "V${version}__$safe.json")
        file.writeText(Json.stringify(mapOf("description" to changes.map { it.description }, "up" to changes.map { it.up }, "down" to changes.asReversed().map { it.down })))
        val index = File(dir, "migrations.txt")
        index.writeText(((if (index.isFile) index.readLines().filter { it.isNotBlank() } else emptyList()) + file.name).joinToString("\n", postfix = "\n"))
        return file
    }

    /** Applies the differences straight away, without a file (development). */
    fun synchronize(): List<String> { val c = store.schemaChanges(); store.applyOps(c.map { it.up }); return c.map { it.description } }
}
