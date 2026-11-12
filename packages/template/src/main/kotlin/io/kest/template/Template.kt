package io.kest.template

import java.io.File

/** Renders a named template with a model. Implement it to plug in another engine (see `views-freemarker`, `views-thymeleaf`). */
interface ViewEngine {
    /** The result of rendering the template called [name] (without extension) with [model]. Throws [TemplateException] when the template is missing or broken. */
    fun render(name: String, model: Map<String, Any?>): String

    /** Renders template text you already have. Engines that cannot do this throw [UnsupportedOperationException]. */
    fun renderString(source: String, model: Map<String, Any?>): String = throw UnsupportedOperationException("${javaClass.simpleName} cannot render a template given as text")
}

class TemplateException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** Finds the text of a template by name. */
fun interface TemplateLoader {
    /** The template text, or null when there is none called [name]. */
    fun load(name: String): String?

    companion object {
        /** Templates under a classpath directory, `<dir>/<name><extension>`, e.g. `classpath("templates", ".mustache")`. */
        @JvmStatic @JvmOverloads fun classpath(dir: String = "templates", extension: String = ".mustache", loader: ClassLoader = Thread.currentThread().contextClassLoader) = TemplateLoader { name ->
            loader.getResourceAsStream("${dir.trim('/')}/${name.trimStart('/')}$extension")?.use { it.readBytes().toString(Charsets.UTF_8) }
        }

        /** Templates in a directory on disk, read on every render, so edits show without a restart (development). */
        @JvmStatic @JvmOverloads fun directory(dir: String, extension: String = ".mustache") = TemplateLoader { name ->
            File(dir, name.trimStart('/') + extension).takeIf { it.isFile && it.canonicalPath.startsWith(File(dir).canonicalPath) }?.readText()
        }

        @JvmStatic fun inMemory(templates: Map<String, String>) = TemplateLoader { templates[it] }
    }
}

/**
 * Mustache with no dependencies: `{{name}}` (HTML-escaped), `{{{name}}}` and `{{&name}}` (raw), `{{a.b.c}}` paths, `{{.}}` the current item,
 * `{{#items}}...{{/items}}` sections (lists repeat, `true` and objects show once), `{{^items}}...{{/items}}` for empty or false,
 * `{{! comment }}`, `{{> partial}}` taken from the same loader, and `{{=<% %>=}}` delimiter changes.
 * Values are read from maps, from `Iterable`s, and from the getters / properties of objects (a Kotlin property `name` or a Java `getName()`).
 *
 * ```
 * val views = MustacheEngine(TemplateLoader.classpath("templates"))
 * views.render("welcome", mapOf("name" to "Ann", "plan" to mapOf("title" to "Pro"), "tags" to listOf("a", "b")))
 * ```
 */
class MustacheEngine @JvmOverloads constructor(private val loader: TemplateLoader = TemplateLoader.classpath(), private val cache: Boolean = true) : ViewEngine {
    private sealed interface Node
    private class Text(val text: String) : Node
    private class Var(val path: String, val raw: Boolean) : Node
    private class Section(val path: String, val inverted: Boolean, val body: List<Node>, val source: String) : Node
    private class Partial(val name: String, val indent: String) : Node

    private val parsed = java.util.concurrent.ConcurrentHashMap<String, List<Node>>()

    override fun render(name: String, model: Map<String, Any?>): String {
        val nodes = if (cache) parsed.getOrPut(name) { parse(loader.load(name) ?: throw TemplateException("No template called '$name'")) } else parse(loader.load(name) ?: throw TemplateException("No template called '$name'"))
        return StringBuilder().also { write(nodes, listOf(model), it, 0) }.toString()
    }

    override fun renderString(source: String, model: Map<String, Any?>): String = StringBuilder().also { write(parse(source), listOf(model), it, 0) }.toString()

    // ---- parsing ----

    private fun parse(src: String): List<Node> {
        val stack = ArrayList<Pair<String?, ArrayList<Node>>>().also { it += null to ArrayList() }
        val tags = ArrayList<Triple<String, Boolean, Int>>()     // open section name, inverted, source offset after the tag
        var open = "{{"; var close = "}}"
        var i = 0
        fun top() = stack.last().second
        while (i < src.length) {
            val start = src.indexOf(open, i)
            if (start < 0) { top() += Text(src.substring(i)); break }
            if (start > i) top() += Text(src.substring(i, start))
            val triple = open == "{{" && src.startsWith("{{{", start)
            val endMark = if (triple) "}}}" else close
            val end = src.indexOf(endMark, start + (if (triple) 3 else open.length))
            if (end < 0) throw TemplateException("Unclosed tag at position $start")
            val body = src.substring(start + (if (triple) 3 else open.length), end).trim()
            i = end + endMark.length
            when {
                triple -> top() += Var(body, true)
                body.startsWith("!") -> {}
                body.startsWith("&") -> top() += Var(body.substring(1).trim(), true)
                body.startsWith("#") || body.startsWith("^") -> { stack += body.substring(1).trim() to ArrayList(); tags += Triple(body.substring(1).trim(), body.startsWith("^"), i) }
                body.startsWith("/") -> {
                    val name = body.substring(1).trim()
                    if (stack.size < 2 || stack.last().first != name) throw TemplateException("Unexpected {{/$name}}")
                    val (n, nodes) = stack.removeAt(stack.lastIndex); val t = tags.removeAt(tags.lastIndex)
                    top() += Section(n!!, t.second, nodes, src.substring(t.third, start))
                }
                body.startsWith(">") -> top() += Partial(body.substring(1).trim(), "")
                body.startsWith("=") && body.endsWith("=") -> { val d = body.substring(1, body.length - 1).trim().split(Regex("\\s+")); if (d.size == 2) { open = d[0]; close = d[1] } }
                else -> top() += Var(body, false)
            }
        }
        if (stack.size > 1) throw TemplateException("Section {{#${stack.last().first}}} is never closed")
        return stack[0].second
    }

    // ---- rendering ----

    private fun write(nodes: List<Node>, ctx: List<Any?>, out: StringBuilder, depth: Int) {
        if (depth > 32) throw TemplateException("Partials nest too deeply (a partial includes itself?)")
        for (n in nodes) when (n) {
            is Text -> out.append(n.text)
            is Var -> lookup(ctx, n.path)?.let { v -> out.append(if (n.raw) v.toString() else escape(v.toString())) }
            is Partial -> write(parse(loader.load(n.name) ?: throw TemplateException("No partial called '${n.name}'")), ctx, out, depth + 1)
            is Section -> {
                val v = lookup(ctx, n.path)
                val truthy = when (v) { null, false -> false; is Collection<*> -> v.isNotEmpty(); is Array<*> -> v.isNotEmpty(); is String -> v.isNotEmpty(); is Number -> v.toDouble() != 0.0; else -> true }
                if (n.inverted) { if (!truthy) write(n.body, ctx, out, depth) }
                else if (truthy) when (v) {
                    is Iterable<*> -> v.forEach { write(n.body, ctx + listOf(it), out, depth) }
                    is Array<*> -> v.forEach { write(n.body, ctx + listOf(it), out, depth) }
                    true, is String, is Number -> write(n.body, ctx, out, depth)
                    else -> write(n.body, ctx + listOf(v), out, depth)
                }
            }
        }
    }

    private fun lookup(ctx: List<Any?>, path: String): Any? {
        if (path == ".") return ctx.last()
        val parts = path.split('.')
        // the innermost context that has the first name wins; the rest of the path must resolve from there
        for (c in ctx.asReversed()) {
            val first = member(c, parts[0]) ?: continue
            return parts.drop(1).fold(first as Any?) { cur, p -> cur?.let { member(it, p) } }
        }
        return null
    }

    private fun member(target: Any?, name: String): Any? = when (target) {
        null -> null
        is Map<*, *> -> target[name]
        is Iterable<*>, is Array<*> -> null
        else -> try {
            val c = target.javaClass
            val cap = name.replaceFirstChar { it.uppercase() }
            val m = listOf("get$cap", "is$cap", name).firstNotNullOfOrNull { n -> c.methods.firstOrNull { it.name == n && it.parameterCount == 0 && it.declaringClass != Any::class.java } }
            m?.invoke(target) ?: c.fields.firstOrNull { it.name == name }?.get(target)
        } catch (e: Exception) { null }
    }

    private fun escape(s: String) = buildString(s.length + 8) {
        for (ch in s) when (ch) { '&' -> append("&amp;"); '<' -> append("&lt;"); '>' -> append("&gt;"); '"' -> append("&quot;"); '\'' -> append("&#39;"); else -> append(ch) }
    }
}
