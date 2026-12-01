package io.kest.health

import kotlin.test.*

class HealthChecksTest {
    @Test fun `the report is up only when every check is up, and a failing check says why`() {
        val report = HealthCheckService.check {
            check("db") { true }
            check("cache") { error("connection refused") }
        }
        assertFalse(report.ok)
        assertTrue(report.results.single { it.key == "db" }.up)
        val cache = report.results.single { it.key == "cache" }
        assertFalse(cache.up)
        assertEquals("connection refused", cache.details["message"])
    }

    @Test fun `a probe that returns false is down`() {
        val report = HealthCheckService.check { check("queue") { false } }
        assertFalse(report.ok)
        assertFalse(report.results.single().up)
        assertTrue("queue" in report.toMap().toString())
    }

    @Test fun `a report with no checks is up`() {
        assertTrue(HealthCheckService.check { }.ok)
    }
}
