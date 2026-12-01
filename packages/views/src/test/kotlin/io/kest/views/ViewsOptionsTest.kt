package io.kest.views

import java.nio.file.Files
import kotlin.test.*

class ViewsOptionsTest {
    @Test fun `a directory of templates is read from disk, so the page reads the file the developer edited`() {
        val dir = Files.createTempDirectory("kest-views").toFile()
        try {
            java.io.File(dir, "greet.mustache").writeText("Hi {{name}}")
            val options = ViewsOptions().apply { directory(dir.path) }
            assertEquals("Hi Ann", options.engine.render("greet", mapOf("name" to "Ann")))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `the layout and globals are empty by default`() {
        val options = ViewsOptions()
        assertEquals("", options.layout)
        assertTrue(options.globals.isEmpty())
    }
}
