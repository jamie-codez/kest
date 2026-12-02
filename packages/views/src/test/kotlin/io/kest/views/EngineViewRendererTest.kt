package io.kest.views

import io.kest.http.Codec
import io.kest.http.HttpContext
import io.kest.http.HttpMethod
import io.kest.http.HttpRequest
import io.kest.http.View
import io.kest.template.MustacheEngine
import io.kest.template.TemplateLoader
import kotlin.reflect.KType
import kotlin.test.*

class EngineViewRendererTest {
    /** The renderer never reads the request, so a codec that is never used is enough. */
    private object UnusedCodec : Codec {
        override fun decode(bytes: ByteArray, type: KType): Any? = null
        override fun encode(value: Any, type: KType?): ByteArray = ByteArray(0)
    }

    data class Greeting(val name: String)

    private fun context() = HttpContext(HttpRequest(HttpMethod.GET, "/greet"), emptyMap(), UnusedCodec)

    private fun options(vararg templates: Pair<String, String>) =
        ViewsOptions().apply { engine = MustacheEngine(TemplateLoader.inMemory(mapOf(*templates))) }

    @Test fun `a page is rendered from its model with the view's status and an HTML content type`() {
        val response = EngineViewRenderer(options("greet" to "Hi {{name}}"))
            .render(View("greet", mapOf("name" to "Ann"), 201), context())
        assertEquals(201, response.status)
        assertEquals("text/html; charset=utf-8", response.headers["content-type"])
        assertEquals("Hi Ann", String(response.body))
    }

    @Test fun `an object model is read through its getters`() {
        val response = EngineViewRenderer(options("greet" to "Hi {{name}}"))
            .render(View("greet", Greeting("Bob")), context())
        assertEquals("Hi Bob", String(response.body))
    }

    @Test fun `the layout wraps the page, and the globals are available to both`() {
        val views = options(
            "greet" to "Hi {{name}}",
            "layout" to "<main>{{{body}}}</main><footer>{{site}}</footer>",
        ).apply {
            layout = "layout"
            globals = mapOf("site" to "Shop")
        }
        val html = String(EngineViewRenderer(views).render(View("greet", mapOf("name" to "Ann")), context()).body)
        assertEquals("<main>Hi Ann</main><footer>Shop</footer>", html)
    }

    @Test fun `a view whose template does not exist fails instead of rendering an empty page`() {
        assertFails { EngineViewRenderer(options()).render(View("missing"), context()) }
    }
}
