package io.kest.template

import kotlin.test.*

class MustacheEngineTest {
    private val engine = MustacheEngine(TemplateLoader.inMemory(mapOf("greet" to "Hi {{name}}")))

    @Test fun `a named template is filled in from the model`() {
        assertEquals("Hi Ann", engine.render("greet", mapOf("name" to "Ann")))
    }

    @Test fun `an inline template renders too`() {
        assertEquals("1 + 2", engine.renderString("{{a}} + {{b}}", mapOf("a" to 1, "b" to 2)))
    }

    @Test fun `a missing template is a TemplateException`() {
        assertFailsWith<TemplateException> { engine.render("nope", emptyMap()) }
    }
}
