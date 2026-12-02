package io.kest.http

import kotlin.test.*

class PublicRouteTest {
    @Test fun `a route with no decorators is not public, so a guard on it asks for a caller`() {
        assertFalse(publicRoute(emptyList(), emptyList()))
    }

    @Test fun `a public handler opens its route`() {
        assertTrue(publicRoute(listOf("Public"), emptyList()))
    }

    @Test fun `a public controller opens its routes`() {
        assertTrue(publicRoute(emptyList(), listOf("Public")))
    }

    @Test fun `a private class closes every route`() {
        assertFalse(publicRoute(emptyList(), listOf("Private")))
        assertFalse(publicRoute(emptyList(), listOf("Authenticated")))
    }

    @Test fun `a public method opens one route of a private class`() {
        assertTrue(publicRoute(listOf("Public"), listOf("Private")))
        assertTrue(publicRoute(listOf("Public"), listOf("Authenticated")))
    }

    @Test fun `a private method closes one route of a public controller`() {
        assertFalse(publicRoute(listOf("Private"), listOf("Public")))
        assertFalse(publicRoute(listOf("Authenticated"), listOf("Public")))
    }

    @Test fun `the nearest decorator wins when a method says public and its controller says nothing`() {
        assertTrue(publicRoute(listOf("Public"), emptyList()))
    }

    @Test fun `unrelated annotations change nothing`() {
        assertFalse(publicRoute(listOf("Get", "Retry"), listOf("Controller")))
    }
}
