package store

import io.kest.orm.*
import io.kest.orm.mongo.mongo
import io.kest.orm.mysql.mysql
import io.kest.orm.postgres.PostgresDialect
import io.kest.orm.sql.SqlDatastore
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import kotlin.test.*

// ---- one to one with a foreign key: the user holds the key (unique), the profile reads its user back
@Entity("rk_profiles") data class RkProfile(
    @Id @Generated val id: String? = null, val bio: String,
    @OneToOne(RkUser::class, mappedBy = "profileId") val user: RkUser? = null,
)
@Entity("rk_users") data class RkUser(
    @Id @Generated val id: String? = null, val name: String,
    @Unique val profileId: String = "",
    @OneToOne(RkProfile::class, joinColumn = "profileId", cascade = [Cascade.PERSIST]) val profile: RkProfile? = null,
)

// ---- one to one through a junction table Kest manages: each husband has one wife and each wife one husband
@Entity("rk_husbands") data class RkHusband(
    @Id @Generated val id: String? = null, val name: String,
    @OneToOne(RkWife::class, cascade = [Cascade.PERSIST]) @JoinTable(name = "rk_marriages", joinColumn = "husband_id", inverseJoinColumn = "wife_id")
    val wife: RkWife? = null,
)
@Entity("rk_wives") data class RkWife(
    @Id @Generated val id: String? = null, val name: String,
    @OneToOne(RkHusband::class) @JoinTable(name = "rk_marriages", joinColumn = "wife_id", inverseJoinColumn = "husband_id")
    val husband: RkHusband? = null,
)

interface RkUserFinders : CrudRepository<RkUser, String> { fun findByProfileBio(bio: String): List<RkUser> }
interface RkProfileFinders : CrudRepository<RkProfile, String> { fun findByUserName(name: String): List<RkProfile> }
interface RkHusbandFinders : CrudRepository<RkHusband, String> { fun findByWifeName(name: String): List<RkHusband> }
@Repository("pg") interface RkPgUsers : RkUserFinders
@Repository("my") interface RkMyUsers : RkUserFinders
@Repository("mongo") interface RkMongoUsers : RkUserFinders
@Repository("pg") interface RkPgProfiles : RkProfileFinders
@Repository("my") interface RkMyProfiles : RkProfileFinders
@Repository("mongo") interface RkMongoProfiles : RkProfileFinders
@Repository("pg") interface RkPgHusbands : RkHusbandFinders
@Repository("my") interface RkMyHusbands : RkHusbandFinders
@Repository("mongo") interface RkMongoHusbands : RkHusbandFinders
@Repository("pg") interface RkPgWives : CrudRepository<RkWife, String>
@Repository("my") interface RkMyWives : CrudRepository<RkWife, String>
@Repository("mongo") interface RkMongoWives : CrudRepository<RkWife, String>

class OneToOneTest {
    companion object {
        lateinit var orm: Orm
        var up = false
        @BeforeAll @JvmStatic fun connect() {
            up = try {
                orm = Orm {
                    synchronize = true
                    postgres("pg"); mysql("my", env("MYSQL_URL", "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false"), env("MYSQL_USER", "root"), env("MYSQL_PASSWORD", "kest"))
                    mongo("mongo", env("MONGO_URI", "mongodb://localhost:57017/?replicaSet=rs0"), database = "kest_rk")
                }
                true
            } catch (e: Exception) { println("databases not reachable, skipping: ${e.message}"); false }
        }
        private fun Orm.Builder.postgres(name: String) = add(SqlDatastore.create(name, PostgresDialect, env("PG_URL", "jdbc:postgresql://localhost:55432/kest"), env("PG_USER", "kest"), env("PG_PASSWORD", "kest")))
    }
    private fun need() = assumeTrue(up, "databases not reachable")

    private class Repos(val users: RkUserFinders, val profiles: RkProfileFinders, val husbands: RkHusbandFinders, val wives: CrudRepository<RkWife, String>)
    private fun repos(conn: String) = when (conn) {
        "pg" -> Repos(RkPgUsers_Impl(orm), RkPgProfiles_Impl(orm), RkPgHusbands_Impl(orm), RkPgWives_Impl(orm))
        "my" -> Repos(RkMyUsers_Impl(orm), RkMyProfiles_Impl(orm), RkMyHusbands_Impl(orm), RkMyWives_Impl(orm))
        else -> Repos(RkMongoUsers_Impl(orm), RkMongoProfiles_Impl(orm), RkMongoHusbands_Impl(orm), RkMongoWives_Impl(orm))
    }
    private fun clean(conn: String) {
        val s = orm.connection(conn)
        listOf<EntityMeta<*>>(RkUser_Entity, RkProfile_Entity, RkHusband_Entity, RkWife_Entity).forEach { s.register(it); s.delete(it, Query.ALL, emptyArray()) }
        @Suppress("UNCHECKED_CAST") val lm = RkHusband_Entity.relations["wife"]!!.junction!!.meta(RkHusband_Entity, RkWife_Entity) as EntityMeta<Any>
        s.register(lm); s.delete(lm, Query.ALL, emptyArray())
    }

    @Test fun `one to one with a foreign key - the user holds the key, both sides load, filters and joins reach across, and the key is unique`() {
        need()
        for (conn in listOf("pg", "my", "mongo")) {
            val r = repos(conn); clean(conn)
            val ann = r.users.save(RkUser(name = "Ann", profile = RkProfile(bio = "Hi")))
            r.users.save(RkUser(name = "Bob", profile = RkProfile(bio = "Yo")))
            assertEquals("Hi", r.users.findWith(ann.id!!, "profile")!!.profile!!.bio, "[$conn] user -> profile")
            assertEquals("Ann", r.profiles.findWith(ann.profileId, "user")!!.user!!.name, "[$conn] profile -> user, through the same key")

            assertEquals(listOf("Ann"), r.users.findByProfileBio("Hi").map { it.name }, "[$conn] filter on the other entity's property")
            assertEquals(listOf("Yo"), r.profiles.findByUserName("Bob").map { it.bio }, "[$conn] filter from the other side")
            assertEquals(mapOf("Ann" to "Hi", "Bob" to "Yo"), r.users.findAllJoined("profile").associate { it.name to it.profile?.bio }, "[$conn] join fetch")

            val lonely = r.profiles.save(RkProfile(bio = "Alone"))
            assertNull(r.profiles.findWith(lonely.id!!, "user")!!.user, "[$conn] no user holds that profile")
            assertFails("[$conn] a second user cannot hold the same profile") { r.users.save(RkUser(name = "Cy", profileId = ann.profileId)) }
        }
    }

    @Test fun `one to one through a junction table - linking takes a row from its old partner, cascade PERSIST saves the other row, unlink removes the link`() {
        need()
        for (conn in listOf("pg", "my", "mongo")) {
            val r = repos(conn); clean(conn)
            val ann = r.husbands.save(RkHusband(name = "Ann")); val bea = r.wives.save(RkWife(name = "Bea")); val cat = r.wives.save(RkWife(name = "Cat"))
            r.husbands.link(ann.id!!, "wife", bea.id!!)
            assertEquals("Bea", r.husbands.findWith(ann.id!!, "wife")!!.wife!!.name, "[$conn] husband -> wife")
            assertEquals("Ann", r.wives.findWith(bea.id!!, "husband")!!.husband!!.name, "[$conn] wife -> husband, the same link")

            // Bea moves to Bob: her one husband is now Bob, and Ann has none
            val bob = r.husbands.save(RkHusband(name = "Bob"))
            r.husbands.link(bob.id!!, "wife", bea.id!!)
            assertNull(r.husbands.findWith(ann.id!!, "wife")!!.wife, "[$conn] Ann lost Bea")
            assertEquals("Bob", r.wives.findWith(bea.id!!, "husband")!!.husband!!.name, "[$conn] Bea's husband is Bob")

            // Bob has one wife: linking him to Cat replaces Bea
            r.husbands.link(bob.id!!, "wife", cat.id!!)
            assertEquals("Cat", r.husbands.findWith(bob.id!!, "wife")!!.wife!!.name, "[$conn] Bob's wife is Cat")
            assertNull(r.wives.findWith(bea.id!!, "husband")!!.husband, "[$conn] Bea is free again")
            assertEquals(listOf("Bob"), r.husbands.findByWifeName("Cat").map { it.name }, "[$conn] filter through the junction table")
            assertFailsWith<OrmException>("[$conn] one to one links one id") { r.husbands.link(ann.id!!, "wife", bea.id!!, cat.id!!) }

            assertEquals(1L, r.husbands.unlink(bob.id!!, "wife", cat.id!!))
            assertNull(r.wives.findWith(cat.id!!, "husband")!!.husband, "[$conn] unlinked")

            // cascade PERSIST: the wife is saved with the husband and linked to him
            val dan = r.husbands.save(RkHusband(name = "Dan", wife = RkWife(name = "Dee")))
            assertEquals("Dee", r.husbands.findWith(dan.id!!, "wife")!!.wife!!.name, "[$conn] cascade saved the wife and linked her")
        }
    }
}
