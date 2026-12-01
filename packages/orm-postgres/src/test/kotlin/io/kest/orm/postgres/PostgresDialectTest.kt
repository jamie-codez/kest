package io.kest.orm.postgres

import kotlin.test.*

class PostgresDialectTest {
    @Test fun `identifiers are double-quoted, with embedded quotes doubled`() {
        assertEquals("\"order\"", PostgresDialect.quote("order"))
        assertEquals("\"a\"\"b\"", PostgresDialect.quote("a\"b"))
    }

    @Test fun `identity columns use PostgreSQL's identity clause`() {
        assertTrue("IDENTITY" in PostgresDialect.identityClause())
    }
}
