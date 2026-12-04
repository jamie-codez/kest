package io.kest.ktorm

import io.kest.core.Kest
import io.kest.orm.migrations.Migration
import org.junit.jupiter.api.Test
import org.ktorm.database.Database
import org.ktorm.dsl.*
import org.ktorm.entity.*
import org.ktorm.schema.*
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

// The examples on the Ktorm docs page and the data section (relations, transactions, migrations). Each one runs here, against H2.

// ---- relations: many-to-one through a reference; the employee's department is loaded with it
interface Department : Entity<Department> {
    val id: Int
    var name: String
}

object Departments : Table<Department>("docs_department") {
    val id = int("id").primaryKey().bindTo { it.id }
    val name = varchar("dept_name").bindTo { it.name }
}

interface Employee : Entity<Employee> {
    val id: Int
    var name: String
    var department: Department
}

object Employees : Table<Employee>("docs_employee") {
    val id = int("id").primaryKey().bindTo { it.id }
    val name = varchar("emp_name").bindTo { it.name }
    val departmentId = int("department_id").references(Departments) { it.department }
}

// ---- the other relation kinds: one to one, one to many, many to one and many to many, each with a foreign key and a junction table

// one to one, with a foreign key: each parking space has one employee, and the unique column makes it one at most
interface Parking : Entity<Parking> {
    val id: Int
    var label: String
    var employee: Employee
}

object Parkings : Table<Parking>("docs_parking") {
    val id = int("id").primaryKey().bindTo { it.id }
    val label = varchar("park_label").bindTo { it.label }
    val employeeId = int("employee_id").references(Employees) { it.employee }
}

// one to one, with a junction table: a desk has one employee and an employee one desk
interface Desk : Entity<Desk> {
    val id: Int
    var label: String
}

object Desks : Table<Desk>("docs_desk") {
    val id = int("id").primaryKey().bindTo { it.id }
    val label = varchar("desk_label").bindTo { it.label }
}

object DeskAssignments : Table<Nothing>("docs_desk_assignment") {
    val deskId = int("desk_id")
    val employeeId = int("employee_id")
}

// one to many and many to one, with a junction table: each employee is posted to one department, a department has many employees
object Postings : Table<Nothing>("docs_posting") {
    val employeeId = int("employee_id")
    val departmentId = int("department_id")
}

// many to many, with a junction table: an employee takes many courses, a course has many employees
interface Course : Entity<Course> {
    val id: Int
    var title: String
}

object Courses : Table<Course>("docs_course") {
    val id = int("id").primaryKey().bindTo { it.id }
    val title = varchar("course_title").bindTo { it.title }
}

object Enrolments : Table<Nothing>("docs_enrolment") {
    val courseId = int("course_id")
    val employeeId = int("employee_id")
}

class KtormDocsTest {
    private fun database(name: String): Database = Database.connect("jdbc:h2:mem:$name;DB_CLOSE_DELAY=-1", user = "sa", password = "")

    // the unique constraints are SQL: Ktorm 4.2.1 has no helper for them, so they belong in your migration
    private fun Database.createRelationshipTables() {
        useConnection { c ->
            c.createStatement().use { st ->
                st.execute("create table if not exists docs_parking (id int primary key, park_label varchar(100) not null, employee_id int not null unique references docs_employee(id))")
                st.execute("create table if not exists docs_desk (id int primary key, desk_label varchar(100) not null)")
                st.execute("create table if not exists docs_desk_assignment (desk_id int not null unique references docs_desk(id), employee_id int not null unique references docs_employee(id))")
                st.execute("create table if not exists docs_posting (employee_id int not null unique references docs_employee(id), department_id int not null references docs_department(id))")
                st.execute("create table if not exists docs_course (id int primary key, course_title varchar(100) not null)")
                st.execute("create table if not exists docs_enrolment (course_id int not null references docs_course(id), employee_id int not null references docs_employee(id), primary key (course_id, employee_id))")
            }
        }
    }

    private fun Database.createRelationTables() {
        useConnection { c ->
            c.createStatement().use { st ->
                st.execute("create table if not exists docs_department (id int primary key, dept_name varchar(100) not null)")
                st.execute("create table if not exists docs_employee (id int primary key, emp_name varchar(100) not null, department_id int not null references docs_department(id))")
            }
        }
    }

    @Test fun `relations - a reference loads the department with the employee, and an explicit join names both sides`() {
        val db = database("docs-relations")
        db.createRelationTables()
        db.insert(Departments) { set(it.id, 10); set(it.name, "Engineering") }
        db.insert(Employees) { set(it.id, 1); set(it.name, "vince"); set(it.departmentId, 10) }

        val vince = db.sequenceOf(Employees).filter { it.name eq "vince" }.single()
        assertEquals("Engineering", vince.department.name)

        val pairs = db.from(Employees)
            .leftJoin(Departments, on = Employees.departmentId eq Departments.id)
            .select(Employees.name, Departments.name)
            .map { it[Employees.name] to it[Departments.name] }
        assertEquals(listOf("vince" to "Engineering"), pairs)
    }

    @Test fun `relationships - one to one, one to many, many to one and many to many, each with a foreign key or a junction table`() {
        val db = database("docs-relationships")
        db.createRelationTables()
        db.createRelationshipTables()
        db.insert(Departments) { set(it.id, 10); set(it.name, "Engineering") }
        db.insert(Departments) { set(it.id, 11); set(it.name, "Sales") }
        db.insert(Employees) { set(it.id, 1); set(it.name, "vince"); set(it.departmentId, 10) }
        db.insert(Employees) { set(it.id, 2); set(it.name, "ada"); set(it.departmentId, 10) }
        db.insert(Employees) { set(it.id, 3); set(it.name, "bo"); set(it.departmentId, 11) }

        // one to one, foreign key: the parking space holds the employee's id, and the employee has it back through the same column
        db.insert(Parkings) { set(it.id, 1); set(it.label, "P1"); set(it.employeeId, 1) }
        assertEquals("P1", db.sequenceOf(Parkings).find { it.employeeId eq 1 }!!.label)
        assertEquals("vince", db.sequenceOf(Parkings).filter { it.label eq "P1" }.single().employee.name)
        assertEquals(null, db.sequenceOf(Parkings).find { it.employeeId eq 2 })

        // one to one, junction table: one desk per employee, and one employee per desk
        db.insert(Desks) { set(it.id, 1); set(it.label, "D1") }
        db.insert(Desks) { set(it.id, 2); set(it.label, "D2") }
        db.insert(DeskAssignments) { set(it.deskId, 1); set(it.employeeId, 2) }
        assertEquals(
            listOf("D1" to "ada"),
            db.from(Desks).innerJoin(DeskAssignments, on = Desks.id eq DeskAssignments.deskId)
                .innerJoin(Employees, on = DeskAssignments.employeeId eq Employees.id)
                .select(Desks.label, Employees.name)
                .map { it[Desks.label]!! to it[Employees.name]!! },
        )

        // one to many, foreign key: the department's employees are the rows whose foreign key is its id
        assertEquals(listOf("ada", "vince"), db.sequenceOf(Employees).filter { it.departmentId eq 10 }.toList().map { it.name }.sorted())

        // many to one, foreign key: the employee's department comes through the reference
        assertEquals("Engineering", db.sequenceOf(Employees).filter { it.name eq "vince" }.single().department.name)

        // one to many and many to one, junction table: the same postings read from either side
        db.insert(Postings) { set(it.employeeId, 1); set(it.departmentId, 10) }
        db.insert(Postings) { set(it.employeeId, 2); set(it.departmentId, 10) }
        db.insert(Postings) { set(it.employeeId, 3); set(it.departmentId, 11) }
        assertEquals(
            listOf("ada", "vince"),
            db.from(Postings).innerJoin(Employees, on = Postings.employeeId eq Employees.id)
                .select(Employees.name).where { Postings.departmentId eq 10 }
                .map { it[Employees.name]!! }.sorted(),
            "one to many: the department's employees",
        )
        assertEquals(
            listOf("Engineering"),
            db.from(Postings).innerJoin(Departments, on = Postings.departmentId eq Departments.id)
                .select(Departments.name).where { Postings.employeeId eq 1 }
                .map { it[Departments.name]!! },
            "many to one: the employee's department",
        )

        // many to many, junction table: an employee takes several courses, and a course has several employees
        db.insert(Courses) { set(it.id, 100); set(it.title, "Databases") }
        db.insert(Courses) { set(it.id, 101); set(it.title, "Compilers") }
        db.insert(Enrolments) { set(it.courseId, 100); set(it.employeeId, 1) }
        db.insert(Enrolments) { set(it.courseId, 101); set(it.employeeId, 1) }
        db.insert(Enrolments) { set(it.courseId, 100); set(it.employeeId, 2) }
        assertEquals(
            listOf("Compilers", "Databases"),
            db.from(Enrolments).innerJoin(Courses, on = Enrolments.courseId eq Courses.id)
                .select(Courses.title).where { Enrolments.employeeId eq 1 }
                .map { it[Courses.title]!! }.sorted(),
            "many to many: the courses of vince",
        )
        assertEquals(
            listOf("ada", "vince"),
            db.from(Enrolments).innerJoin(Employees, on = Enrolments.employeeId eq Employees.id)
                .select(Employees.name).where { Enrolments.courseId eq 100 }
                .map { it[Employees.name]!! }.sorted(),
            "many to many: the employees of Databases",
        )
    }

    @Test fun `transactions - a failure rolls the whole block back, and a nested block joins the outer one`() {
        val db = database("docs-transactions")
        db.createRelationTables()

        assertFailsWith<IllegalStateException> {
            db.useTransaction {
                db.insert(Departments) { set(it.id, 20); set(it.name, "Sales") }
                db.useTransaction { db.insert(Departments) { set(it.id, 21); set(it.name, "Support") } }
                error("roll back")
            }
        }
        assertEquals(0, db.from(Departments).select().totalRecordsInAllPages, "both inserts were rolled back")

        db.useTransaction {
            db.insert(Departments) { set(it.id, 22); set(it.name, "Finance") }
        }
        assertEquals(1, db.from(Departments).select().totalRecordsInAllPages)
    }

    @Test fun `migrations - classpath SQL files run once, and revert undoes the newest one with its down script`() {
        val db = database("docs-migrations")
        val migrations = Migration.fromClasspath("db/ktorm")
        val migrator = KtormMigrator(db)

        val first = migrator.migrate(migrations)
        assertEquals(listOf(1L, 2L), first.applied.map { it.version })
        assertEquals(1, db.from(Departments).select().totalRecordsInAllPages, "V1 inserted the seed row")

        assertEquals(emptyList(), migrator.migrate(migrations).applied, "a second start applies nothing")

        val undone = migrator.revert(migrations, steps = 1)
        assertEquals(listOf(2L), undone.map { it.version })
        assertEquals(listOf(2L), migrator.pending(migrations).map { it.version })
    }

    @Test fun `the Ktorm module runs the migrator on its database`() {
        val app = Kest.create<KtormDocsModule> { import(KtormModule.register { url = "jdbc:h2:mem:docs-module;DB_CLOSE_DELAY=-1" }) }
        try {
            val db = app.get(Database::class)
            assertTrue(KtormMigrator(db).migrate(Migration.fromClasspath("db/ktorm")).applied.isNotEmpty())
        } finally { app.close() }
    }
}

@io.kest.core.Module(imports = [KtormModule::class])
class KtormDocsModule
