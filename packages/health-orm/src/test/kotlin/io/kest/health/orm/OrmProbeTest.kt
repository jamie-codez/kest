package io.kest.health.orm

import io.kest.health.HealthChecks
import io.kest.health.HealthCheckService
import io.kest.orm.Orm
import kotlin.test.*

class OrmProbeTest {
    @Test fun `a connection that does not exist is reported down with the reason`() {
        val orm = Orm {}
        val result = probe(orm, "missing")
        assertFalse(result.up)
        assertNotNull(result.details["message"])
    }

    @Test fun `each ORM connection becomes one check in the report`() {
        val orm = Orm {}
        val report = HealthCheckService.check { ormConnection(orm, "missing") }
        assertFalse(report.ok)
        assertEquals("db:missing", report.results.single().key)
    }
}
