package io.kest.ksp

import kotlin.test.*

class KstrTest {
    @Test fun `a plain string is quoted`() {
        assertEquals("\"hello\"", kstr("hello"))
    }

    @Test fun `quotes, backslashes and dollar signs are escaped so the generated code still compiles to the same string`() {
        assertEquals("\"a\\\"b\"", kstr("a\"b"))
        assertEquals("\"a\\\\b\"", kstr("a\\b"))
        assertEquals("\"\\\$\"", kstr("$"))
    }
}
