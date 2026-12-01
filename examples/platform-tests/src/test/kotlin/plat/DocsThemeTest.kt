package plat

import io.kest.apidocs.DocsConfig
import io.kest.apidocs.ThemeMode
import io.kest.apidocs.useDocs
import io.kest.core.*
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.*
import org.junit.jupiter.api.Test
import kotlin.test.*

@Controller("/tdocs") class ThemedDocsController { @Get fun ping(): String = "pong" }
@Module(imports = [JacksonJsonModule::class], controllers = [ThemedDocsController::class]) class ThemedDocsApp

class DocsThemeTest {
    @Test fun `theme settings reach the page as CSS variables before the first paint`() {
        val m = Testing.createModule<ThemedDocsApp>()
        val s = m.startHttp(NettyHttpAdapter(0)) { useDocs {
            title = "Shop <API>"
            theme {
                mode = ThemeMode.DARK
                radius = "0px"
                fontSans = "\"Source Sans 3\", sans-serif"
                logo = "/static/logo.svg"
                colors { primary = "oklch(0.6 0.2 300)" }
                light { background = "#fdfcf8" }
                dark { background = "#0b0d12"; methodGet = "#22c55e" }
                css = ".kest-glow { display: none }</style><script>alert(1)</script>"
            }
        } }
        try {
            val page = s.get("/docs").text
            assertTrue("--primary:oklch(0.6 0.2 300);" in page, "shared colours are in both schemes")
            assertTrue(":root:not(.dark){" in page && "--background:#fdfcf8;" in page, "light overrides are scoped to light mode")
            assertTrue(".dark{" in page && "--background:#0b0d12;" in page && "--get:#22c55e;" in page, "dark overrides are scoped to dark mode")
            assertTrue("--radius:0px;" in page && "--kest-font-sans:\"Source Sans 3\", sans-serif;" in page, "radius and font are applied")
            assertTrue("\"mode\":\"dark\"" in page && "\"logo\":\"/static/logo.svg\"" in page, "the starting mode and logo reach the script")
            assertTrue("<title>Shop &lt;API&gt;</title>" in page, "the title is escaped")
            assertFalse("</style><script>" in page, "custom CSS cannot close the style block")
        } finally { m.close() }
    }

    @Test fun `values that could break out of the stylesheet are rejected when they are set`() {
        assertFailsWith<IllegalArgumentException> { DocsConfig().theme { colors { primary = "red;}body{display:none" } } }
        assertFailsWith<IllegalArgumentException> { DocsConfig().theme { logo = "javascript:alert(1)" } }
    }

    @Test fun `a font shipped with the theme is checked, served from the docs and named in the page`() {
        val dir = java.nio.file.Files.createTempDirectory("kest-font-test").toFile()
        val woff2 = byteArrayOf(0x77, 0x4F, 0x46, 0x32) + ByteArray(256) { (it % 7).toByte() }
        val file = java.io.File(dir, "brand.woff2").apply { writeBytes(woff2) }
        val m = Testing.createModule<ThemedDocsApp>()
        val s = m.startHttp(NettyHttpAdapter(0)) { useDocs { theme {
            sansFont("Brand Sans", file.path, weight = "100 900")
        } } }
        try {
            val page = s.get("/docs").text
            assertTrue("@font-face{font-family:\"Brand Sans\";src:url(\"/docs/assets/fonts/sans-brand-sans.woff2\") format(\"woff2\");font-weight:100 900;" in page, "the font face is declared")
            assertTrue("--kest-font-sans:\"Brand Sans\", ui-sans-serif, system-ui, sans-serif;" in page, "the stack starts with the shipped font")
            val served = s.get("/docs/assets/fonts/sans-brand-sans.woff2")
            assertEquals(200, served.status)
            assertEquals("font/woff2", served.headers["content-type"]?.first())
            assertTrue(woff2.contentEquals(served.body), "the bytes served are the file's bytes")
        } finally { m.close(); dir.deleteRecursively() }
    }

    @Test fun `a font file that is not really a font, or not a supported format, is rejected at startup`() {
        val dir = java.nio.file.Files.createTempDirectory("kest-font-bad").toFile()
        val fake = java.io.File(dir, "fake.woff2").apply { writeText("<html>not a font</html>") }
        val notFont = java.io.File(dir, "page.html").apply { writeBytes(byteArrayOf(0x77, 0x4F, 0x46, 0x32)) }
        try {
            assertFailsWith<IllegalArgumentException> { DocsConfig().theme { sansFont("Brand", fake.path) } }.also { assertTrue("does not contain" in (it.message ?: "")) }
            assertFailsWith<IllegalArgumentException> { DocsConfig().theme { sansFont("Brand", notFont.path) } }
            assertFailsWith<IllegalArgumentException> { DocsConfig().theme { sansFont("Brand", java.io.File(dir, "missing.woff2").path) } }
            assertFailsWith<IllegalArgumentException> { DocsConfig().theme { sansFont("Brand;}body{", fake.path) } }
            assertFailsWith<IllegalArgumentException> { DocsConfig().theme { monoFont("Mono", fake.path, weight = "bold") } }
        } finally { dir.deleteRecursively() }
    }
}
