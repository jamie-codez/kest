package io.kest.validation

import kotlin.test.*

class ConstraintsTest {
    private fun violations(check: (MutableList<Violation>) -> Unit): List<Violation> = mutableListOf<Violation>().also(check)

    @Test fun `blank text fails notBlank and an empty collection fails notEmpty`() {
        assertEquals(1, violations { Constraints.notBlank("  ", "name", "", it) }.size)
        assertTrue(violations { Constraints.notBlank("x", "name", "", it) }.isEmpty())
        assertEquals(1, violations { Constraints.notEmpty(emptyList<Int>(), "items", "", it) }.size)
    }

    @Test fun `a custom message replaces the default one`() {
        val v = violations { Constraints.email("not-an-address", "email", "use a real address", it) }.single()
        assertEquals("email", v.path)
        assertEquals("use a real address", v.message)
    }

    @Test fun `email and uuid check the shape of the value`() {
        assertTrue(violations { Constraints.email("ann@example.com", "email", "", it) }.isEmpty())
        assertEquals("email", violations { Constraints.email("ann@", "email", "", it) }.single().constraint)
        assertTrue(violations { Constraints.uuid("123e4567-e89b-12d3-a456-426614174000", "id", "", it) }.isEmpty())
        assertEquals(1, violations { Constraints.uuid("not-a-uuid", "id", "", it) }.size)
    }

    @Test fun `size and the numeric bounds use the limits given`() {
        assertEquals(1, violations { Constraints.size("abc", "password", "", it, min = 8, max = 72) }.size)
        assertTrue(violations { Constraints.size("a long enough password", "password", "", it, min = 8, max = 72) }.isEmpty())
        assertEquals(1, violations { Constraints.min(0, "quantity", "", it, min = 1) }.size)
        assertTrue(violations { Constraints.min(1, "quantity", "", it, min = 1) }.isEmpty())
        assertEquals(1, violations { Constraints.max(101, "percent", "", it, max = 100) }.size)
    }

    @Test fun `slugs are lower-case words joined by hyphens`() {
        assertTrue(violations { Constraints.slug("hello-world", "slug", "", it) }.isEmpty())
        assertEquals(1, violations { Constraints.slug("Hello World", "slug", "", it) }.size)
    }

    @Test fun `a strong password needs every class of character asked for`() {
        assertTrue(violations { Constraints.strongPassword("Passw0rdX", "pw", "", it, minLength = 8, upper = true, lower = true, digit = true, symbol = false) }.isEmpty())
        assertTrue(violations { Constraints.strongPassword("alllowercase", "pw", "", it, minLength = 8, upper = true, lower = true, digit = true, symbol = false) }.isNotEmpty())
    }
}
