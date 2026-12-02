package io.kest.http

import kotlin.test.*

class BodySelectionTest {
    private val body: Map<String, Any?> = mapOf(
        "email" to "ann@example.com",
        "user" to mapOf("name" to "Ann", "address" to mapOf("city" to "Oslo")),
        "items" to listOf(mapOf("name" to "first"), mapOf("name" to "second")),
        "a.b" to "literal key",
    )

    @Test fun `a property is selected by its name`() {
        assertEquals("ann@example.com", BodySelection.select(body, "email"))
    }

    @Test fun `a dotted path walks nested objects`() {
        assertEquals("Oslo", BodySelection.select(body, "user.address.city"))
        assertEquals(mapOf("city" to "Oslo"), BodySelection.select(body, "user.address"), "an object part is selected whole")
    }

    @Test fun `a numeric step counts into a list`() {
        assertEquals("second", BodySelection.select(body, "items.1.name"))
        assertNull(BodySelection.select(body, "items.9.name"), "an index past the end is missing")
    }

    @Test fun `a key that contains a dot is matched as a whole before the path is walked`() {
        assertEquals("literal key", BodySelection.select(body, "a.b"))
    }

    @Test fun `a missing step gives null, and so does walking into a value that is not an object`() {
        assertNull(BodySelection.select(body, "user.phone"))
        assertNull(BodySelection.select(body, "email.length"))
    }
}
