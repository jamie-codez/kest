package io.kest.views.freemarker

import freemarker.template.Configuration
import freemarker.template.TemplateExceptionHandler
import io.kest.template.TemplateException
import io.kest.template.ViewEngine
import java.io.StringReader
import java.io.StringWriter

/**
 * FreeMarker templates, `<name>.ftl` under a classpath directory (default `templates`).
 * `ViewsModule.forRoot { engine = FreeMarkerEngine("templates") }`.
 */
class FreeMarkerEngine @JvmOverloads constructor(classpathDir: String = "templates", private val extension: String = ".ftl", configure: Configuration.() -> Unit = {}) : ViewEngine {
    private val cfg = Configuration(Configuration.VERSION_2_3_33).apply {
        setClassLoaderForTemplateLoading(Thread.currentThread().contextClassLoader, "/" + classpathDir.trim('/'))
        defaultEncoding = "UTF-8"; templateExceptionHandler = TemplateExceptionHandler.RETHROW_HANDLER; logTemplateExceptions = false; wrapUncheckedExceptions = true
        configure()
    }

    override fun render(name: String, model: Map<String, Any?>): String = try {
        StringWriter().also { cfg.getTemplate(name + extension).process(model, it) }.toString()
    } catch (e: java.io.FileNotFoundException) { throw TemplateException("No template called '$name'", e)
    } catch (e: freemarker.template.TemplateException) { throw TemplateException("Template '$name': ${e.message?.lineSequence()?.first()}", e) }

    override fun renderString(source: String, model: Map<String, Any?>): String =
        StringWriter().also { freemarker.template.Template("inline", StringReader(source), cfg).process(model, it) }.toString()
}
