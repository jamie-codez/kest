package io.kest.orm.sql

import kotlin.test.*

class TypeNormTest {
    @Test fun `database type names with different spellings are the same type`() {
        assertEquals("integer", TypeNorm.normalize("int4"))
        assertEquals("integer", TypeNorm.normalize("INTEGER"))
        assertEquals("bigint", TypeNorm.normalize("int8"))
    }

    @Test fun `a size in brackets is read from the name`() {
        assertEquals(TypeNorm.normalize("varchar", size = 40), TypeNorm.normalize("varchar(40)"))
    }
}
