package io.kest.orm

import kotlin.test.*

class CursorsTest {
    @Test fun `a cursor carries the sort value and the id, and decodes back to them`() {
        val cursor = Cursors.encode("apple", 7L)
        assertEquals(Pair("apple", 7L), Cursors.decode(cursor, ColumnType.STRING, ColumnType.LONG))
    }

    @Test fun `a cursor is opaque text that does not show its contents`() {
        assertFalse("apple" in Cursors.encode("apple", 7L))
    }
}
