package store

import io.kest.orm.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.*

/** The fields every entity in this test shares. The entities inherit them: nothing is declared twice. */
@MappedSuperclass
abstract class MsBase {
    @Id @Generated var id: String? = null
    @Column(name = "slug", unique = true) var slug: String? = null
    @CreateDate @Column(name = "created_at") var createdAt: Instant? = null
    @UpdateDate @Column(name = "updated_at") var updatedAt: Instant? = null
    @DeleteDate @Column(name = "deleted_at") var deletedAt: Instant? = null
}

@Entity("ms_users") data class MsUser(
    val name: String,
    @Column(unique = true) val email: String,
    @Column(length = 40) val team: String? = null,
) : MsBase()

@Repository("pg") interface MsPgUsers : CrudRepository<MsUser, String>

/** A relation on a base-entity parent: loading it copies the parent, which must keep its inherited fields. */
@Entity("ms_teams") data class MsTeam(
    val name: String,
    @OneToMany(MsMember::class, "teamId") val members: List<MsMember> = emptyList(),
) : MsBase()
@Entity("ms_members") data class MsMember(val teamId: String, val label: String) : MsBase()
@Repository("pg") interface MsPgTeams : CrudRepository<MsTeam, String>
@Repository("pg") interface MsPgMembers : CrudRepository<MsMember, String>

/** Cascades and orphan removal: saving a crew must not delete children that differ only by their inherited id. */
@Entity("ms_crews") data class MsCrew(
    val name: String,
    @OneToMany(MsCrewMember::class, "crewId", cascade = arrayOf(Cascade.PERSIST), orphanRemoval = true) val members: List<MsCrewMember>? = null,
) : MsBase()
@Entity("ms_crew_members") data class MsCrewMember(val crewId: String, val label: String) : MsBase()
/** A base whose delete stamp is a primary-constructor parameter: the annotation sits on the parameter, not the property. */
@MappedSuperclass abstract class MsCtorBase(@param:DeleteDate var deletedAt: Instant? = null)
@Entity("ms_archives") data class MsArchive(@Id @Generated val id: String? = null, val title: String) : MsCtorBase()
@Repository("pg") interface MsPgArchives : CrudRepository<MsArchive, String>

@Repository("pg") interface MsPgCrews : CrudRepository<MsCrew, String>
@Repository("pg") interface MsPgCrewMembers : CrudRepository<MsCrewMember, String>

class MappedSuperclassTest {
    private fun open(): Orm {
        try {
            return Orm { synchronize = true
                postgres("pg", env("PG_URL", "jdbc:postgresql://localhost:55432/kest"), env("PG_USER", "kest"), env("PG_PASSWORD", "kest")) }
                .also { it.connection("pg").ping() }
        } catch (e: Exception) { assumeTrue(false, "database not reachable"); error("unreachable") }
    }

    @Test fun `inherited fields are columns with their declared names and roles`() {
        open().connection("pg").register(MsUser_Entity)
        val byProperty = MsUser_Entity.columns.associateBy { it.property }
        assertEquals(setOf("name", "email", "team", "id", "slug", "createdAt", "updatedAt", "deletedAt"), byProperty.keys)
        assertEquals("created_at", byProperty.getValue("createdAt").name)
        assertEquals("updated_at", byProperty.getValue("updatedAt").name)
        assertEquals("deleted_at", MsUser_Entity.deleteColumn?.name)
        assertEquals("id", MsUser_Entity.idColumn.property)
        assertTrue(byProperty.getValue("id").id)
    }

    @Test fun `saving fills the inherited id and stamps, and a load reads them back`() {
        val orm = open()
        val repo = MsPgUsers_Impl(orm)
        val saved = repo.save(MsUser(name = "Ada", email = "ada-${System.nanoTime()}@x.io", team = "core").apply { slug = "ada-${System.nanoTime()}" })
        val id = assertNotNull(saved.id, "the generated id is set on the entity")
        assertNotNull(saved.createdAt, "created stamp")
        assertNotNull(saved.updatedAt, "updated stamp")
        assertNull(saved.deletedAt)

        val loaded = assertNotNull(repo.findById(id))
        assertEquals(saved.slug, loaded.slug, "the slug round-trips")
        assertEquals(saved.createdAt, loaded.createdAt, "the created stamp round-trips")
        assertEquals("core", loaded.team)
    }

    @Test fun `an update keeps the inherited fields and moves updated_at`() {
        val orm = open()
        val repo = MsPgUsers_Impl(orm)
        val saved = repo.save(MsUser(name = "Grace", email = "grace-${System.nanoTime()}@x.io").apply { slug = "grace-${System.nanoTime()}" })
        val loaded = assertNotNull(repo.findById(saved.id!!))
        Thread.sleep(20)
        // copy() only carries constructor properties, so the inherited fields are set explicitly on the new instance.
        val renamed = MsUser(name = "Grace Hopper", email = loaded.email).also {
            it.id = loaded.id; it.slug = loaded.slug; it.createdAt = loaded.createdAt; it.updatedAt = loaded.updatedAt
        }
        repo.update(renamed)
        val after = assertNotNull(repo.findById(saved.id!!))
        assertEquals("Grace Hopper", after.name)
        assertEquals(saved.slug, after.slug, "the slug is kept")
        assertEquals(saved.createdAt, after.createdAt, "created_at is kept")
        assertTrue(after.updatedAt!! > saved.updatedAt!!, "updated_at moves forward")
    }

    @Test fun `loading a relation keeps the inherited fields of the parent`() {
        val orm = open()
        val teams = MsPgTeams_Impl(orm)
        val members = MsPgMembers_Impl(orm)
        val team = teams.save(MsTeam(name = "core").apply { slug = "core-${System.nanoTime()}" })
        members.save(MsMember(teamId = team.id!!, label = "a"))
        members.save(MsMember(teamId = team.id!!, label = "b"))

        val loaded = assertNotNull(teams.findWith(team.id!!, "members"))
        assertEquals(2, loaded.members.size, "the relation is loaded")
        assertEquals(team.id, loaded.id, "the id survives the copy that attaches the relation")
        assertEquals(team.slug, loaded.slug, "the slug survives it")
        assertEquals(team.createdAt, loaded.createdAt, "the created stamp survives it")
    }

    @Test fun `children that differ only by their inherited id all survive saving the parent`() {
        val orm = open()
        val crews = MsPgCrews_Impl(orm)
        val children = MsPgCrewMembers_Impl(orm)
        val crew = crews.save(MsCrew(name = "night").apply { slug = "night-${System.nanoTime()}" })
        children.save(MsCrewMember(crewId = crew.id!!, label = "same"))
        children.save(MsCrewMember(crewId = crew.id!!, label = "same"))

        val loaded = assertNotNull(crews.findWith(crew.id!!, "members"))
        assertEquals(2, loaded.members?.size, "both children load")
        crews.save(loaded)
        assertEquals(2, children.findAll().count { it.crewId == crew.id }, "saving the parent deletes nothing")
    }

    @Test fun `a delete stamp declared as a base constructor parameter soft-deletes`() {
        val orm = open()
        val repo = MsPgArchives_Impl(orm)
        assertNotNull(MsArchive_Entity.deleteColumn, "the @param:DeleteDate is found")
        val id = repo.save(MsArchive(title = "old")).id!!
        assertTrue(repo.deleteById(id))
        assertNull(repo.findById(id), "hidden after delete")
        assertNotNull(repo.findByIdIncludingDeleted(id), "the row is kept, not removed")
        assertTrue(repo.restore(id), "restore finds the row")
        assertNotNull(repo.findById(id))
    }

    @Test fun `deleted_at soft-deletes and restore clears it`() {
        val orm = open()
        val repo = MsPgUsers_Impl(orm)
        val saved = repo.save(MsUser(name = "Linus", email = "linus-${System.nanoTime()}@x.io").apply { slug = "linus-${System.nanoTime()}" })
        val id = saved.id!!
        assertTrue(repo.deleteById(id))
        assertNull(repo.findById(id), "a soft-deleted row is hidden")
        assertNotNull(repo.findByIdIncludingDeleted(id)?.deletedAt, "deleted_at is stamped")
        assertTrue(repo.restore(id))
        assertNull(repo.findById(id)?.deletedAt, "restore clears deleted_at")
    }
}
