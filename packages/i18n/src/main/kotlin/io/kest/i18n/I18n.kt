package io.kest.i18n

import io.kest.core.*
import io.kest.http.HttpRequest
import io.kest.http.HttpResponse
import io.kest.http.Middleware
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

@Provided
class I18nOptions {
    var fallbackLanguage = "en"
    /** A directory of `<lang>.json|yaml|yml|properties` files, or `<lang>/<namespace>.json` (keys then read `namespace.key`). Also looked up on the classpath under the same name. */
    var path: String = "i18n"
    /** Messages given in code: `messages("fr", "hello" to "Bonjour {name}")`. */
    internal val inline = HashMap<String, MutableMap<String, String>>()
    fun messages(lang: String, vararg pairs: Pair<String, String>) { inline.getOrPut(lang.lowercase()) { LinkedHashMap() }.putAll(pairs) }
    /** Pick the language of a request. By default `?lang=`, then the `x-lang` header, then `Accept-Language`. */
    var resolver: (HttpRequest, I18nService) -> String? = { r, s -> r.query["lang"]?.firstOrNull() ?: r.header("x-lang") ?: s.negotiate(r.header("accept-language")) }
}

/**
 * Translations, like `nestjs-i18n`. Keys are dotted (`user.greeting`); values may hold `{name}` placeholders and plural forms:
 * `"items": "{count, plural, one {# item} other {# items}}"`. A key missing in the requested language falls back to [I18nOptions.fallbackLanguage], then to the key itself.
 * ```
 * i18n.t("user.greeting", "fr", "name" to "Ann")
 * ```
 */
@Provided
class I18nService(private val options: I18nOptions = I18nOptions()) {
    private val bundles = ConcurrentHashMap<String, Map<String, String>>()
    val languages: Set<String> get() = bundles.keys

    init { load() }

    /** Reads the files again (for a changed bundle at runtime). */
    fun reload() { bundles.clear(); load() }

    private fun load() {
        val dir = File(options.path)
        if (dir.isDirectory) dir.listFiles()?.sortedBy { it.name }?.forEach { f ->
            if (f.isDirectory) f.listFiles()?.sortedBy { it.name }?.forEach { n -> add(f.name, read(n.readBytes(), n.name), n.nameWithoutExtension) }
            else add(f.nameWithoutExtension, read(f.readBytes(), f.name), "")
        }
        options.inline.forEach { (lang, m) -> add(lang, m, "") }
    }

    private fun add(lang: String, flat: Map<String, String>, namespace: String) {
        val l = lang.lowercase().replace('_', '-')
        bundles.merge(l, if (namespace.isEmpty()) flat else flat.mapKeys { "$namespace.${it.key}" }) { a, b -> a + b }
    }

    @Suppress("UNCHECKED_CAST")
    private fun read(bytes: ByteArray, name: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        fun walk(prefix: String, v: Any?) { when (v) { is Map<*, *> -> v.forEach { (k, x) -> walk(if (prefix.isEmpty()) "$k" else "$prefix.$k", x) }; null -> {}; else -> out[prefix] = v.toString() } }
        when (name.substringAfterLast('.').lowercase()) {
            "json" -> walk("", com.fasterxml.jackson.databind.ObjectMapper().readValue(bytes, Any::class.java))
            "yaml", "yml" -> walk("", com.fasterxml.jackson.databind.ObjectMapper(com.fasterxml.jackson.dataformat.yaml.YAMLFactory()).readValue(bytes, Any::class.java))
            "properties" -> java.util.Properties().also { it.load(bytes.inputStream().reader(Charsets.UTF_8)) }.forEach { (k, v) -> out[k.toString()] = v.toString() }
        }
        return out
    }

    /** The best supported language for an `Accept-Language` header (`fr-CH, fr;q=0.9, en;q=0.8`), or the fallback. */
    fun negotiate(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val wanted = header.split(',').mapNotNull { part ->
            val bits = part.trim().split(';'); val tag = bits[0].trim().lowercase()
            if (tag.isEmpty()) null else tag to (bits.drop(1).firstOrNull { it.trim().startsWith("q=") }?.substringAfter("=")?.toDoubleOrNull() ?: 1.0)
        }.sortedByDescending { it.second }
        for ((tag, q) in wanted) {
            if (q <= 0) continue
            if (tag == "*") break
            if (bundles.containsKey(tag)) return tag
            tag.substringBefore('-').let { base -> if (bundles.containsKey(base)) return base else bundles.keys.firstOrNull { it.startsWith("$base-") }?.let { return it } }
        }
        return null
    }

    /** Looks up [key] in [lang] (`fr-CH` falls back to `fr`, then to the fallback language), fills `{placeholders}` from [args]. */
    fun t(key: String, lang: String? = null, vararg args: Pair<String, Any?>): String {
        val template = lookup(key, lang) ?: return key
        return format(template, args.toMap(), lang ?: options.fallbackLanguage)
    }
    fun t(key: String, lang: String?, args: Map<String, Any?>): String = lookup(key, lang)?.let { format(it, args, lang ?: options.fallbackLanguage) } ?: key

    /** True when [key] exists in [lang] or the fallback. */
    fun has(key: String, lang: String? = null) = lookup(key, lang) != null

    private fun lookup(key: String, lang: String?): String? {
        val l = lang?.lowercase()?.replace('_', '-')
        for (candidate in listOfNotNull(l, l?.substringBefore('-'), options.fallbackLanguage.lowercase()).distinct()) bundles[candidate]?.get(key)?.let { return it }
        return null
    }

    private fun format(template: String, args: Map<String, Any?>, lang: String): String {
        // {count, plural, one {# item} other {# items}}
        var s = template
        val plural = Regex("\\{(\\w+),\\s*plural,((?:\\s*[\\w=]+\\s*\\{[^{}]*})+)\\s*}")
        s = plural.replace(s) { m ->
            val n = (args[m.groupValues[1]] as? Number)?.toDouble() ?: return@replace m.value
            val forms = Regex("([\\w=]+)\\s*\\{([^{}]*)}").findAll(m.groupValues[2]).associate { it.groupValues[1] to it.groupValues[2] }
            val category = pluralCategory(lang, n)
            (forms["=${n.toLong()}"] ?: forms[category] ?: forms["other"] ?: "").replace("#", if (n == n.toLong().toDouble()) n.toLong().toString() else n.toString())
        }
        return Regex("\\{(\\w+)}").replace(s) { m -> if (args.containsKey(m.groupValues[1])) args[m.groupValues[1]].toString() else m.value }
    }

    /** CLDR plural categories for the common languages: `one` / `few` / `many` / `other`. */
    private fun pluralCategory(lang: String, n: Double): String {
        val base = lang.lowercase().substringBefore('-'); val i = n.toLong(); val whole = n == i.toDouble()
        return when (base) {
            "ja", "zh", "ko", "vi", "th", "id" -> "other"
            "fr", "pt" -> if (i == 0L || i == 1L) "one" else "other"
            "ru", "uk" -> if (!whole) "other" else if (i % 10 == 1L && i % 100 != 11L) "one" else if (i % 10 in 2..4 && i % 100 !in 12..14) "few" else "many"
            "pl" -> if (!whole) "other" else if (i == 1L) "one" else if (i % 10 in 2..4 && i % 100 !in 12..14) "few" else "many"
            "ar" -> if (!whole) "other" else when { i == 0L -> "zero"; i == 1L -> "one"; i == 2L -> "two"; i % 100 in 3..10 -> "few"; i % 100 in 11..99 -> "many"; else -> "other" }
            else -> if (n == 1.0) "one" else "other"
        }
    }
}

/** The language chosen for the current request, available as `request.attributes["lang"]` or [I18nMiddleware.languageOf]; the middleware also sets `Content-Language`. */
class I18nMiddleware(private val service: I18nService, private val options: I18nOptions = I18nOptions()) : Middleware {
    override suspend fun handle(request: HttpRequest, next: suspend (HttpRequest) -> HttpResponse): HttpResponse {
        val lang = (options.resolver(request, service) ?: options.fallbackLanguage).lowercase()
        request.attributes["lang"] = lang
        val r = next(request)
        return if (r.headers.keys.any { it.equals("content-language", true) }) r else r.withHeader("content-language", lang)
    }
    companion object { fun languageOf(request: HttpRequest): String? = request.attributes["lang"] as? String }
}

@Module(global = true)
class I18nModule {
    companion object {
        @JvmStatic fun register(configure: I18nOptions.() -> Unit = {}): DynamicModule = forRoot(configure)
        @JvmStatic fun forRootAsync(configure: I18nOptions.(io.kest.core.Resolver) -> Unit): DynamicModule =
            DynamicModule.async(I18nModule::class, listOf(I18nService::class, I18nOptions::class)) { r -> forRoot { configure(r) } }
        @JvmStatic fun registerAsync(configure: I18nOptions.(io.kest.core.Resolver) -> Unit): DynamicModule = forRootAsync(configure)
        /** `import(I18nModule.forRoot { path = "i18n"; fallbackLanguage = "en"; messages("fr", "hi" to "Salut {name}") })`. Add `useMiddleware(I18nMiddleware(service, options))` to resolve the language per request. */
        @JvmStatic fun forRoot(configure: I18nOptions.() -> Unit = {}): DynamicModule {
            val options = I18nOptions().apply(configure)
            return DynamicModule(I18nModule::class, listOf(ProviderDef(type = I18nService::class, factory = { I18nService(options) }), ProviderDef(type = I18nOptions::class, factory = { options })))
        }
    }
}
