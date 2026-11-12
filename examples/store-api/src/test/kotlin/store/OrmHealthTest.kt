package store

import io.kest.health.HealthCheckService
import io.kest.health.orm.*
import io.kest.orm.*
import io.kest.orm.mongo.mongo
import io.kest.orm.mysql.mysql
import io.kest.orm.postgres.postgres
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import kotlin.test.*

class OrmHealthTest {
    @Test fun `every connection reports its kind and round trip, and a dead one is down`() {
        val orm = try {
            Orm {
                postgres("main", env("PG_URL", "jdbc:postgresql://localhost:55432/kest"), env("PG_USER", "kest"), env("PG_PASSWORD", "kest"))
                mysql("reports", env("MYSQL_URL", "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false"), env("MYSQL_USER", "root"), env("MYSQL_PASSWORD", "kest"))
                mongo("events", env("MONGO_URI", "mongodb://localhost:57017/?replicaSet=rs0"), database = "kest")
            }.also { it.connection("main").ping() }
        } catch (e: Exception) { assumeTrue(false, "databases not reachable"); return }
        val report = HealthCheckService.check { ormConnections(orm) }
        assertTrue(report.ok, report.toMap().toString())
        val details = report.toMap()["details"] as Map<*, *>
        assertEquals(setOf("db:main", "db:reports", "db:events"), details.keys)
        assertEquals("postgresql", (details["db:main"] as Map<*, *>)["kind"]); assertEquals("mysql", (details["db:reports"] as Map<*, *>)["kind"]); assertEquals("mongodb", (details["db:events"] as Map<*, *>)["kind"])
        assertNotNull((details["db:main"] as Map<*, *>)["responseMillis"])

        val bad = Orm { add(io.kest.orm.sql.SqlDatastore.create("down", io.kest.orm.postgres.PostgresDialect, "jdbc:postgresql://localhost:1/none", "x", "x", 1) { initializationFailTimeout = -1; connectionTimeout = 500 }) }
        val down = HealthCheckService.check { ormConnection(bad, "down") }
        assertFalse(down.ok); assertEquals("error", down.toMap()["status"])
        assertFalse(probe(orm, "nope").up, "an unknown connection is reported, not thrown")
        assertFalse(probe(orm, "main", maxMillis = -1).up, "slower than the limit counts as down")
    }
}
