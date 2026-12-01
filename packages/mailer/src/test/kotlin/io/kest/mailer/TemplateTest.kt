package io.kest.mailer

import kotlin.test.*

class TemplateTest {
    @Test fun `values are filled in`() {
        assertEquals("Hello Ann!", Template.render("Hello {{name}}!", mapOf("name" to "Ann")))
    }

    @Test fun `values are escaped as HTML by default`() {
        assertEquals("&lt;b&gt;", Template.render("{{x}}", mapOf("x" to "<b>")))
    }
}
