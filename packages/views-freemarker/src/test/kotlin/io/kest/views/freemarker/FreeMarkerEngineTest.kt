package io.kest.views.freemarker

import kotlin.test.*

class FreeMarkerEngineTest {
    @Test fun `a template on the classpath is rendered with the model`() {
        val out = FreeMarkerEngine().render("greet", mapOf("name" to "Ann"))
        assertTrue("Hi Ann" in out, out)
    }
}
