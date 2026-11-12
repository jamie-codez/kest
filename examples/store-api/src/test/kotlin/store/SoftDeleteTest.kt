package store

import io.kest.orm.*
import io.kest.orm.mongo.mongo
import io.kest.orm.mysql.mysql
import io.kest.orm.postgres.postgres
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.*

@Entity("sd_notes") data class Note(
    @Id @Generated val id: String? = null, val text: String,
    @CreateDate val createdAt: Instant? = null, @UpdateDate val updatedAt: Instant? = null, @DeleteDate val deletedAt: Instant? = null,
    @OneToMany(Tag::class, "noteId") val tags: List<Tag> = emptyList(),
)
@Entity("sd_tags") data class Tag(@Id @Generated val id: String? = null, val noteId: String, val label: String, @DeleteDate val deletedAt: Instant? = null)
interface NoteFinders : CrudRepository<Note, String> { fun findByText(text: String): List<Note>; fun countByText(text: String): Long }
@Repository("pg") interface SdPgNotes : NoteFinders
@Repository("my") interface SdMyNotes : NoteFinders
@Repository("mongo") interface SdMongoNotes : NoteFinders
@Repository("pg") interface SdPgTags : CrudRepository<Tag, String>
@Repository("my") interface SdMyTags : CrudRepository<Tag, String>
@Repository("mongo") interface SdMongoTags : CrudRepository<Tag, String>

class SoftDeleteTest {
    @Test fun `created and updated stamps are set, and soft delete hides rows everywhere until restored`() {
        val orm = try {
            Orm { synchronize = true
                postgres("pg", env("PG_URL", "jdbc:postgresql://localhost:55432/kest"), env("PG_USER", "kest"), env("PG_PASSWORD", "kest"))
                mysql("my", env("MYSQL_URL", "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false"), env("MYSQL_USER", "root"), env("MYSQL_PASSWORD", "kest"))
                mongo("mongo", env("MONGO_URI", "mongodb://localhost:57017/?replicaSet=rs0"), database = "kest_sd") }.also { it.connection("pg").ping() }
        } catch (e: Exception) { assumeTrue(false, "databases not reachable"); return }
        for (c in listOf("pg", "my", "mongo")) {
            val notes: NoteFinders; val tags: CrudRepository<Tag, String>
            when (c) { "pg" -> { notes = SdPgNotes_Impl(orm); tags = SdPgTags_Impl(orm) }; "my" -> { notes = SdMyNotes_Impl(orm); tags = SdMyTags_Impl(orm) }; else -> { notes = SdMongoNotes_Impl(orm); tags = SdMongoTags_Impl(orm) } }
            orm.connection(c).let { s -> s.register(Note_Entity); s.register(Tag_Entity); s.delete(Note_Entity, Query.ALL, emptyArray()); s.delete(Tag_Entity, Query.ALL, emptyArray()) }

            val a = notes.save(Note(text = "a")); val b = notes.save(Note(text = "b"))
            assertNotNull(a.createdAt, "[$c] created stamp"); assertNotNull(a.updatedAt, "[$c] updated stamp"); assertNull(a.deletedAt)
            Thread.sleep(20)
            val a2 = notes.save(notes.findById(a.id!!)!!.copy(text = "a2"))
            assertEquals(a.createdAt, notes.findById(a.id!!)!!.createdAt, "[$c] the created stamp survives an update")
            assertTrue(a2.updatedAt!! > a.updatedAt!!, "[$c] the updated stamp moves: ${a.updatedAt} -> ${a2.updatedAt}")

            val t = tags.save(Tag(noteId = b.id!!, label = "x")); tags.save(Tag(noteId = b.id!!, label = "y"))
            assertEquals(2, notes.findWith(b.id!!, "tags")!!.tags.size)

            // soft delete
            assertTrue(notes.deleteById(a.id!!)); assertFalse(notes.deleteById(a.id!!), "[$c] already gone")
            assertNull(notes.findById(a.id!!), "[$c] hidden from findById"); assertFalse(notes.existsById(a.id!!))
            assertEquals(listOf("b"), notes.findAll().map { it.text }, "[$c] hidden from findAll"); assertEquals(1L, notes.count())
            assertEquals(emptyList(), notes.findByText("a2"), "[$c] hidden from derived queries"); assertEquals(0L, notes.countByText("a2"))
            assertNotNull(notes.findByIdIncludingDeleted(a.id!!)!!.deletedAt, "[$c] still stored, with the stamp"); assertEquals(2, notes.findAllIncludingDeleted().size)
            tags.deleteById(t.id!!); assertEquals(1, notes.findWith(b.id!!, "tags")!!.tags.size, "[$c] soft-deleted children are not loaded")

            // restore and hard delete
            assertTrue(notes.restore(a.id!!)); assertEquals("a2", notes.findById(a.id!!)!!.text); assertNull(notes.findById(a.id!!)!!.deletedAt)
            assertTrue(notes.hardDelete(a.id!!)); assertNull(notes.findByIdIncludingDeleted(a.id!!), "[$c] really gone")
            assertEquals(1L, notes.deleteAll().coerceAtMost(1)); assertEquals(0L, notes.count(), "[$c] deleteAll soft-deletes"); assertEquals(1, notes.findAllIncludingDeleted().size)
        }
    }
}
