package io.kest.views.thymeleaf

import io.kest.template.TemplateException
import io.kest.template.ViewEngine
import org.thymeleaf.TemplateEngine
import org.thymeleaf.context.Context
import org.thymeleaf.templatemode.TemplateMode
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver
import org.thymeleaf.templateresolver.StringTemplateResolver

/**
 * Thymeleaf templates, `<name>.html` under a classpath directory (default `templates`).
 * `ViewsModule.forRoot { engine = ThymeleafEngine() }`; templates use `th:text="${title}"`.
 */
class ThymeleafEngine @JvmOverloads constructor(classpathDir: String = "templates", suffix: String = ".html", mode: TemplateMode = TemplateMode.HTML, cache: Boolean = true) : ViewEngine {
    private val engine = TemplateEngine().apply {
        setTemplateResolver(ClassLoaderTemplateResolver(Thread.currentThread().contextClassLoader).also {
            it.prefix = classpathDir.trim('/') + "/"; it.suffix = suffix; it.templateMode = mode; it.characterEncoding = "UTF-8"; it.isCacheable = cache; it.checkExistence = true
        })
    }
    private val inline = TemplateEngine().apply { setTemplateResolver(StringTemplateResolver().also { it.templateMode = mode }) }

    override fun render(name: String, model: Map<String, Any?>): String = try {
        engine.process(name, Context(java.util.Locale.ROOT, model))
    } catch (e: org.thymeleaf.exceptions.TemplateInputException) { throw TemplateException("No template called '$name' (or it is broken): ${e.message?.lineSequence()?.first()}", e) }

    override fun renderString(source: String, model: Map<String, Any?>): String = inline.process(source, Context(java.util.Locale.ROOT, model))
}
