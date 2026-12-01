package io.kest.views.thymeleaf

import kotlin.test.*

class ThymeleafEngineTest {
    @Test fun `a template on the classpath is rendered with the model`() {
        val out = ThymeleafEngine().render("greet", mapOf("name" to "Ann"))
        assertTrue("Ann" in out && "placeholder" !in out, out)
    }
}
