package io.kest.ksp

import kotlin.test.*

class VersionedPathTest {
    @Test fun `a version goes in front of the controller path`() {
        assertEquals("/v1/users", versionedPath("v1", "users"))
        assertEquals("/v2/users/orders", versionedPath("v2", "/users/orders/"))
    }

    @Test fun `a controller with no path is served at its version`() {
        assertEquals("/v1", versionedPath("v1", ""))
    }

    @Test fun `no version leaves the path as written`() {
        assertEquals("/users", versionedPath("", "/users"))
        assertEquals("", versionedPath("", ""))
    }
}
