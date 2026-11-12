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

// ---- many to many through a junction table Kest manages (no join entity), seen from both sides
@Entity("jt_courses") data class Course(
    @Id @Generated val id: String? = null, val title: String,
    @ManyToMany(Student::class, cascade = [Cascade.PERSIST]) @JoinTable(name = "jt_enrolments", joinColumn = "course_id", inverseJoinColumn = "student_id")
    val students: List<Student>? = null,
)
@Entity("jt_students") data class Student(
    @Id @Generated val id: String? = null, val name: String,
    @ManyToMany(Course::class) @JoinTable(name = "jt_enrolments", joinColumn = "student_id", inverseJoinColumn = "course_id")
    val courses: List<Course>? = null,
)
// ---- one to many and many to one through a junction table
@Entity("jt_authors") data class Author2(
    @Id @Generated val id: String? = null, val name: String,
    @OneToMany(Book::class) @JoinTable(name = "jt_author_books") val books: List<Book>? = null,
)
@Entity("jt_publishers") data class Publisher(@Id @Generated val id: String? = null, val name: String)
@Entity("jt_books") data class Book(
    @Id @Generated val id: String? = null, val title: String,
    @ManyToOne(Publisher::class, cascade = [Cascade.PERSIST]) @JoinTable(name = "jt_book_publisher") val publisher: Publisher? = null,
)
// ---- orphan removal, many to one cascade, and filters across two hops
@Entity("jt_customers") data class Customer2(@Id @Generated val id: String? = null, val name: String)
@Entity("jt_orders") data class Order2(
    @Id @Generated val id: String? = null, val customerId: String = "", val ref: String,
    @ManyToOne(Customer2::class, "customerId", cascade = [Cascade.PERSIST]) val customer: Customer2? = null,
    @OneToMany(Line::class, "orderId", cascade = [Cascade.PERSIST, Cascade.REMOVE], orphanRemoval = true) val lines: List<Line>? = null,
)
@Entity("jt_lines") data class Line(
    @Id @Generated val id: String? = null, val orderId: String = "", val sku: String,
    @ManyToOne(Order2::class, "orderId") val order: Order2? = null,
)

interface CourseFinders : CrudRepository<Course, String> { fun findByStudentsName(name: String): List<Course> }
interface LineFinders : CrudRepository<Line, String> { fun findByOrderCustomerName(name: String): List<Line>; fun findByOrderRef(ref: String): List<Line> }
@Repository("pg") interface JtPgCourses : CourseFinders
@Repository("my") interface JtMyCourses : CourseFinders
@Repository("mongo") interface JtMongoCourses : CourseFinders
@Repository("pg") interface JtPgStudents : CrudRepository<Student, String>
@Repository("my") interface JtMyStudents : CrudRepository<Student, String>
@Repository("mongo") interface JtMongoStudents : CrudRepository<Student, String>
@Repository("pg") interface JtPgAuthors : CrudRepository<Author2, String>
@Repository("my") interface JtMyAuthors : CrudRepository<Author2, String>
@Repository("mongo") interface JtMongoAuthors : CrudRepository<Author2, String>
@Repository("pg") interface JtPgBooks : CrudRepository<Book, String>
@Repository("my") interface JtMyBooks : CrudRepository<Book, String>
@Repository("mongo") interface JtMongoBooks : CrudRepository<Book, String>
@Repository("pg") interface JtPgOrders : CrudRepository<Order2, String>
@Repository("my") interface JtMyOrders : CrudRepository<Order2, String>
@Repository("mongo") interface JtMongoOrders : CrudRepository<Order2, String>
@Repository("pg") interface JtPgLines : LineFinders
@Repository("my") interface JtMyLines : LineFinders
@Repository("mongo") interface JtMongoLines : LineFinders
@Repository("pg") interface JtPgCustomers : CrudRepository<Customer2, String>
@Repository("my") interface JtMyCustomers : CrudRepository<Customer2, String>
@Repository("mongo") interface JtMongoCustomers : CrudRepository<Customer2, String>

class JunctionTest {
    companion object {
        lateinit var orm: Orm
        var up = false
        @BeforeAll @JvmStatic fun connect() {
            up = try {
                orm = Orm {
                    synchronize = true
                    postgres("pg"); mysql("my", env("MYSQL_URL", "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false"), env("MYSQL_USER", "root"), env("MYSQL_PASSWORD", "kest"))
                    mongo("mongo", env("MONGO_URI", "mongodb://localhost:57017/?replicaSet=rs0"), database = "kest_jt")
                }
                true
            } catch (e: Exception) { println("databases not reachable, skipping: ${e.message}"); false }
        }
        private fun Orm.Builder.postgres(name: String) = add(SqlDatastore.create(name, PostgresDialect, env("PG_URL", "jdbc:postgresql://localhost:55432/kest"), env("PG_USER", "kest"), env("PG_PASSWORD", "kest")))
    }
    private fun need() = assumeTrue(up, "databases not reachable")

    private class Repos(val courses: CourseFinders, val students: CrudRepository<Student, String>, val authors: CrudRepository<Author2, String>, val books: CrudRepository<Book, String>,
                        val orders: CrudRepository<Order2, String>, val lines: LineFinders, val customers: CrudRepository<Customer2, String>)
    private fun repos(conn: String) = when (conn) {
        "pg" -> Repos(JtPgCourses_Impl(orm), JtPgStudents_Impl(orm), JtPgAuthors_Impl(orm), JtPgBooks_Impl(orm), JtPgOrders_Impl(orm), JtPgLines_Impl(orm), JtPgCustomers_Impl(orm))
        "my" -> Repos(JtMyCourses_Impl(orm), JtMyStudents_Impl(orm), JtMyAuthors_Impl(orm), JtMyBooks_Impl(orm), JtMyOrders_Impl(orm), JtMyLines_Impl(orm), JtMyCustomers_Impl(orm))
        else -> Repos(JtMongoCourses_Impl(orm), JtMongoStudents_Impl(orm), JtMongoAuthors_Impl(orm), JtMongoBooks_Impl(orm), JtMongoOrders_Impl(orm), JtMongoLines_Impl(orm), JtMongoCustomers_Impl(orm))
    }
    private fun clean(conn: String, r: Repos) {
        val s = orm.connection(conn)
        listOf<EntityMeta<*>>(Course_Entity, Student_Entity, Author2_Entity, Publisher_Entity, Book_Entity, Customer2_Entity, Order2_Entity, Line_Entity).forEach { s.register(it); s.delete(it, Query.ALL, emptyArray()) }
        listOf(Course_Entity.relations["students"]!!, Author2_Entity.relations["books"]!!, Book_Entity.relations["publisher"]!!).forEach { rel ->
            val owner: EntityMeta<*> = if (rel.name == "students") Course_Entity else if (rel.name == "books") Author2_Entity else Book_Entity
            @Suppress("UNCHECKED_CAST") val lm = rel.junction!!.meta(owner, rel.target) as EntityMeta<Any>
            s.register(lm); s.delete(lm, Query.ALL, emptyArray())
        }
    }

    @Test fun `many to many through a junction table - link, load from both sides, unlink, delete`() {
        need()
        for (conn in listOf("pg", "my", "mongo")) {
            val r = repos(conn); clean(conn, r)
            val math = r.courses.save(Course(title = "Math")); val art = r.courses.save(Course(title = "Art"))
            val ann = r.students.save(Student(name = "Ann")); val bob = r.students.save(Student(name = "Bob"))
            r.courses.link(math.id!!, "students", ann.id!!, bob.id!!)
            r.courses.link(math.id!!, "students", ann.id!!)                                                // already linked: no duplicate
            r.students.link(ann.id!!, "courses", art.id!!)                                                 // the other side writes to the same table
            assertEquals(listOf("Ann", "Bob"), r.courses.findWith(math.id!!, "students")!!.students!!.map { it.name }.sorted(), "[$conn] course -> students")
            assertEquals(listOf("Art", "Math"), r.students.findWith(ann.id!!, "courses")!!.courses!!.map { it.title }.sorted(), "[$conn] student -> courses, same table, other direction")
            assertEquals(listOf("Math"), r.students.findWith(bob.id!!, "courses")!!.courses!!.map { it.title })
            assertEquals(2, r.courses.findAllWith("students").first { it.title == "Math" }.students!!.size)

            // join fetch gives the same answer in one query on SQL, and falls back on Mongo
            val joined = r.courses.findAllJoined("students").associate { it.title to it.students!!.map { s -> s.name }.sorted() }
            assertEquals(mapOf("Math" to listOf("Ann", "Bob"), "Art" to listOf("Ann")), joined, "[$conn] join fetch gives the same answer as the batched loader (Art got Ann from the student side)")

            // filter across the junction: EXISTS on SQL, looked up first on Mongo
            assertEquals(listOf("Math"), r.courses.findByStudentsName("Bob").map { it.title }, "[$conn] filter through a junction table")
            assertEquals(listOf("Art", "Math"), r.courses.findByStudentsName("Ann").map { it.title }.sorted())
            assertEquals(emptyList(), r.courses.findByStudentsName("Nobody"))

            assertEquals(1L, r.courses.unlink(math.id!!, "students", bob.id!!))
            assertEquals(listOf("Ann"), r.courses.findWith(math.id!!, "students")!!.students!!.map { it.name })
            assertEquals(1L, r.courses.unlink(math.id!!, "students"), "no ids: all links of this course"); assertEquals(emptyList(), r.courses.findWith(math.id!!, "students")!!.students)

            // deleting an entity removes its links
            r.courses.link(art.id!!, "students", bob.id!!)
            assertTrue(r.courses.deleteById(art.id!!)); assertEquals(emptyList(), r.students.findWith(bob.id!!, "courses")!!.courses, "[$conn] links of the deleted course are gone")
            assertFailsWith<OrmException> { r.courses.link(math.id!!, "nope", "x") }
        }
    }

    @Test fun `cascade PERSIST saves the children and keeps the links in step, a null list leaves them alone`() {
        need()
        for (conn in listOf("pg", "my", "mongo")) {
            val r = repos(conn); clean(conn, r)
            val saved = r.courses.save(Course(title = "Physics", students = listOf(Student(name = "Cy"), Student(name = "Di"))))
            assertTrue(saved.students!!.all { it.id != null }, "[$conn] new students got their ids")
            assertEquals(listOf("Cy", "Di"), r.courses.findWith(saved.id!!, "students")!!.students!!.map { it.name }.sorted())
            assertEquals(2L, r.students.count())

            // saving with a shorter list removes the missing link (the student itself stays)
            r.courses.save(saved.copy(students = saved.students!!.filter { it.name == "Cy" }))
            assertEquals(listOf("Cy"), r.courses.findWith(saved.id!!, "students")!!.students!!.map { it.name }, "[$conn] the link to Di is gone")
            assertEquals(2L, r.students.count(), "[$conn] Di still exists")
            // null means not loaded: nothing is touched
            r.courses.save(saved.copy(title = "Physics II", students = null))
            assertEquals(listOf("Cy"), r.courses.findWith(saved.id!!, "students")!!.students!!.map { it.name }, "[$conn] saving an entity whose relation is not loaded keeps the links")
            // an empty list removes every link
            r.courses.save(saved.copy(students = emptyList()))
            assertEquals(emptyList(), r.courses.findWith(saved.id!!, "students")!!.students, "[$conn] an empty list unlinks all")
        }
    }

    @Test fun `one to many and many to one junctions allow one link on their single side`() {
        need()
        for (conn in listOf("pg", "my", "mongo")) {
            val r = repos(conn); clean(conn, r)
            val tolkien = r.authors.save(Author2(name = "Tolkien")); val orwell = r.authors.save(Author2(name = "Orwell"))
            val hobbit = r.books.save(Book(title = "The Hobbit")); val animal = r.books.save(Book(title = "Animal Farm"))
            r.authors.link(tolkien.id!!, "books", hobbit.id!!); r.authors.link(orwell.id!!, "books", animal.id!!)
            assertEquals(listOf("The Hobbit"), r.authors.findWith(tolkien.id!!, "books")!!.books!!.map { it.title })
            assertFailsWith<DuplicateKeyException>("[$conn] a book can belong to one author") { r.authors.link(orwell.id!!, "books", hobbit.id!!) }
            assertEquals(listOf("Animal Farm"), r.authors.findWith(orwell.id!!, "books")!!.books!!.map { it.title }, "[$conn] the failed link changed nothing")

            val penguin = r.books.save(Book(title = "Pamphlet", publisher = Publisher(name = "Penguin")))                   // cascade PERSIST: the publisher is saved first and linked
            assertEquals("Penguin", r.books.findWith(penguin.id!!, "publisher")!!.publisher!!.name, "[$conn] many-to-one through a junction")
            assertNotNull(penguin.publisher!!.id)
            val other = Publisher_Entity.let { m -> orm.connection(conn).also { it.register(m) }.insert(m, Publisher(name = "Secker")) }
            r.books.link(penguin.id!!, "publisher", other.id!!)                                                            // linking again replaces the link
            assertEquals("Secker", r.books.findWith(penguin.id!!, "publisher")!!.publisher!!.name, "[$conn] one link per book")
            assertNull(r.books.findWith(hobbit.id!!, "publisher")!!.publisher)
        }
    }

    @Test fun `orphan removal, many to one cascade and filters across two hops and databases`() {
        need()
        for (conn in listOf("pg", "my", "mongo")) {
            val r = repos(conn); clean(conn, r)
            val order = r.orders.save(Order2(ref = "o1", customer = Customer2(name = "Eve"), lines = listOf(Line(sku = "a"), Line(sku = "b"), Line(sku = "c"))))
            assertNotNull(order.customer!!.id); assertEquals(order.customer!!.id, order.customerId, "[$conn] many-to-one cascade saved the customer and set the foreign key")
            assertEquals(listOf("a", "b", "c"), r.orders.findWith(order.id!!, "lines")!!.lines!!.map { it.sku }.sorted())

            // orphan removal: the lines missing from the saved list are deleted
            val keep = order.lines!!.filter { it.sku != "b" }
            r.orders.save(order.copy(lines = keep))
            assertEquals(listOf("a", "c"), r.orders.findWith(order.id!!, "lines")!!.lines!!.map { it.sku }.sorted(), "[$conn] line b was an orphan")
            assertEquals(2L, r.lines.count(), "[$conn] the orphan row is really gone")
            r.orders.save(order.copy(lines = null)); assertEquals(2L, r.lines.count(), "[$conn] not loaded: no orphan removal")

            // filters: one hop (EXISTS on SQL) and two hops (line -> order -> customer), which the repository resolves in steps on every datastore
            assertEquals(listOf("a", "c"), r.lines.findByOrderRef("o1").map { it.sku }.sorted())
            assertEquals(listOf("a", "c"), r.lines.findByOrderCustomerName("Eve").map { it.sku }.sorted(), "[$conn] two hops")
            assertEquals(emptyList(), r.lines.findByOrderCustomerName("Nobody"))
            r.orders.deleteById(order.id!!)
            assertEquals(0L, r.lines.count(), "[$conn] REMOVE cascade")
        }
    }
}
