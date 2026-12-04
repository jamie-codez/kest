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

class KtormDocsTest {
    private fun database(name: String): Database = Database.connect("jdbc:h2:mem:$name;DB_CLOSE_DELAY=-1", user = "sa", password = "")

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
