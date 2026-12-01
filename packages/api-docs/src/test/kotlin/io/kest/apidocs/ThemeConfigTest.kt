package io.kest.apidocs

import kotlin.test.*

class ThemeConfigTest {
    @Test fun `shared colours go in both schemes, and light and dark overrides stay in their own`() {
        val theme = ThemeConfig().apply {
            colors { primary = "#111111" }
            light { background = "#ffffff" }
            dark { background = "#000000" }
        }
        val css = theme.styleBlock("/docs/assets")
        assertTrue(":root:not(.dark){" in css && "--background:#ffffff;" in css, "light overrides are scoped to light mode")
        assertTrue(".dark{" in css && "--background:#000000;" in css, "dark overrides are scoped to dark mode")
        assertEquals(2, Regex("--primary:#111111;").findAll(css).count(), "the shared colour is in both schemes")
    }

    @Test fun `radius is a root variable`() {
        assertTrue(":root{--radius:0px;}" in ThemeConfig().apply { radius = "0px" }.styleBlock("/docs/assets"))
    }

    @Test fun `a value that could end the declaration or the style block is refused`() {
        assertFailsWith<IllegalArgumentException> { checkCss("primary", "red;}body{") }
        assertFailsWith<IllegalArgumentException> { checkCss("primary", "red</style>") }
        assertEquals("0.5rem", checkCss("radius", "0.5rem"))
    }

    @Test fun `the logo must be a path on this server or an http URL`() {
        assertFailsWith<IllegalArgumentException> { ThemeConfig().logo = "javascript:alert(1)" }
        ThemeConfig().logo = "/static/logo.svg"
        ThemeConfig().logo = "https://example.com/logo.png"
    }

    @Test fun `the site follows the system colour scheme unless told otherwise`() {
        assertEquals(ThemeMode.SYSTEM, ThemeConfig().mode)
    }
}
