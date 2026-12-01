package io.kest.orm.mysql

import kotlin.test.*

class MySqlDialectTest {
    @Test fun `identifiers are back-quoted, with embedded back-quotes doubled`() {
        assertEquals("`order`", MySqlDialect.quote("order"))
        assertEquals("`a``b`", MySqlDialect.quote("a`b"))
    }
}
