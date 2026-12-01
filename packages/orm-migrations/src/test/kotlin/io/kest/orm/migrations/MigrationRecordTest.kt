package io.kest.orm.migrations

import io.kest.orm.OrmException
import kotlin.test.*

class MigrationRecordTest {
    @Test fun `a migration failure is an ORM error with its message`() {
        val error = MigrationException("version 3 changed after it was applied")
        assertTrue(error is OrmException)
        assertEquals("version 3 changed after it was applied", error.message)
    }

    @Test fun `a migration record is identified by its version, name, checksum and time`() {
        val record = MigrationRecord(3L, "add_orders", "abc123", "2026-12-01T10:00:00Z")
        assertEquals(3L, record.version)
        assertEquals(record, MigrationRecord(3L, "add_orders", "abc123", "2026-12-01T10:00:00Z"))
    }
}
