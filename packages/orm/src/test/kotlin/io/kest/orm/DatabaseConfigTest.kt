package io.kest.orm

import kotlin.test.*

class DatabaseConfigTest {
    @Test fun `a configured database without its driver artifact says which artifact to add`() {
        val e = assertFailsWith<OrmException> {
            Orm { postgres("main", "jdbc:postgresql://localhost/app", user = "app", password = "secret") }
        }
        assertTrue("orm-postgres" in (e.message ?: ""), "the message names the artifact: ${e.message}")
        assertTrue("\"main\"" in (e.message ?: ""), "the message names the connection")
    }

    @Test fun `mysql and mongo configurations are recorded in core, with their own driver names`() {
        val e1 = assertFailsWith<OrmException> { Orm { mysql("reports", "jdbc:mysql://localhost/reports") } }
        assertTrue("orm-mysql" in (e1.message ?: ""))
        val e2 = assertFailsWith<OrmException> { Orm { mongo("events", "mongodb://localhost", database = "events") } }
        assertTrue("orm-mongo" in (e2.message ?: ""))
    }

    @Test fun `an Orm with no configured database needs no driver`() {
        val orm = Orm { }
        assertTrue(orm.connections.isEmpty())
    }
}
