package io.kest.views

import io.kest.core.DynamicModule
import io.kest.core.Module
import io.kest.core.ProviderDef
import io.kest.http.HttpContext
import io.kest.http.HttpResponse
import io.kest.http.View
import io.kest.http.ViewRenderer
import io.kest.template.MustacheEngine
import io.kest.template.TemplateLoader
import io.kest.template.ViewEngine

class ViewsOptions {
    /** The template engine. The default is Mustache over `templates/<name>.mustache` on the classpath. */
    var engine: ViewEngine = MustacheEngine(TemplateLoader.classpath("templates", ".mustache"))
    /** A template that wraps every page: it receives the page as `{{{body}}}` plus the same model. Empty: no layout. */
    var layout: String = ""
    /** Values every template can read, such as the site name. The page's model wins on a clash. */
    var globals: Map<String, Any?> = emptyMap()
    /** Reads templates from a directory on disk instead of the classpath, so edits show without a restart (Mustache only). */
    fun directory(dir: String, extension: String = ".mustache") { engine = MustacheEngine(TemplateLoader.directory(dir, extension), cache = false) }
}

/** Renders [View]s with a [ViewEngine]. HTML, UTF-8. A model may be a map or any object (its getters / properties become the template variables). */
class EngineViewRenderer(private val o: ViewsOptions) : ViewRenderer {
    override fun render(view: View, ctx: HttpContext): HttpResponse {
        val model = o.globals + toModel(view.model)
        val page = o.engine.render(view.name, model)
        val html = if (o.layout.isEmpty()) page else o.engine.render(o.layout, model + ("body" to page))
        return HttpResponse(view.status, mapOf("content-type" to "text/html; charset=utf-8"), html.toByteArray())
    }

    @Suppress("UNCHECKED_CAST")
    private fun toModel(m: Any?): Map<String, Any?> = when (m) {
        null -> emptyMap()
        is Map<*, *> -> m as Map<String, Any?>
        else -> m.javaClass.methods.filter { it.parameterCount == 0 && it.declaringClass != Any::class.java && (it.name.startsWith("get") || it.name.startsWith("is")) && it.name != "getClass" }
            .associate { it.name.removePrefix("get").let { n -> if (it.name.startsWith("is")) it.name else n }.replaceFirstChar { c -> c.lowercase() } to runCatching { it.invoke(m) }.getOrNull() }
    }
}

/** `imports = [ViewsModule::class]` plus `Kest.run<AppModule> { import(ViewsModule.forRoot { layout = "layout" }) }`. */
@Module(global = true)
class ViewsModule {
    companion object {
        @JvmStatic fun register(configure: ViewsOptions.() -> Unit = {}): DynamicModule = forRoot(configure)
        @JvmStatic fun forRootAsync(configure: ViewsOptions.(io.kest.core.Resolver) -> Unit): DynamicModule =
            DynamicModule.async(ViewsModule::class, listOf(ViewRenderer::class)) { r -> forRoot { configure(r) } }
        @JvmStatic fun registerAsync(configure: ViewsOptions.(io.kest.core.Resolver) -> Unit): DynamicModule = forRootAsync(configure)
        @JvmStatic fun register(configure: java.util.function.Consumer<ViewsOptions>): DynamicModule = forRoot(configure)
        @JvmStatic fun forRoot(configure: ViewsOptions.() -> Unit = {}): DynamicModule {
            val renderer = EngineViewRenderer(ViewsOptions().apply(configure))
            return DynamicModule(ViewsModule::class, listOf(ProviderDef(type = ViewRenderer::class, factory = { renderer })))
        }
        @JvmStatic fun forRoot(configure: java.util.function.Consumer<ViewsOptions>): DynamicModule = forRoot { configure.accept(this) }
    }
}
