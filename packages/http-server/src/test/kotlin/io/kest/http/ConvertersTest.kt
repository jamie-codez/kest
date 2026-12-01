package io.kest.http

import kotlin.test.*

class ConvertersTest {
    @Test fun `numbers, booleans and strings are read from their text`() {
        assertEquals(42, Converters.convert("42", Int::class, "n"))
        assertEquals(1.5, Converters.convert("1.5", Double::class, "n"))
        assertTrue(Converters.convert("TRUE", Boolean::class, "n"))
        assertEquals("abc", Converters.convert("abc", String::class, "n"))
    }

    @Test fun `text that is not the type asked for is refused`() {
        assertFails { Converters.convert("forty-two", Int::class, "n") }
        assertFails { Converters.convert("maybe", Boolean::class, "n") }
    }
}
