@file:JvmName("Docs")
package io.kest.apidocs

import io.kest.http.HttpConfig
import io.kest.http.HttpMethod
import io.kest.http.HttpResponse

class SecuritySchemes internal constructor(private val into: MutableMap<String, Map<String, Any?>>) {
    /** `Authorization: Bearer <token>` (a JWT or any opaque token). */
    fun bearer(name: String = "bearerAuth", format: String = "JWT") { into[name] = mapOf("type" to "http", "scheme" to "bearer", "bearerFormat" to format) }
    /** `Authorization: Basic <base64 user:password>`. */
    fun basic(name: String = "basicAuth") { into[name] = mapOf("type" to "http", "scheme" to "basic") }
    /** A key in a header, query string or cookie: `apiKey("X-API-Key")`. [location] is `header`, `query` or `cookie`. */
    fun apiKey(parameter: String, location: String = "header", name: String = "apiKey") { into[name] = mapOf("type" to "apiKey", "name" to parameter, "in" to location) }
    /** OAuth 2.0 authorization code flow; [scopes] maps a scope to its description. */
    fun oauth2(authorizationUrl: String, tokenUrl: String, scopes: Map<String, String> = emptyMap(), name: String = "oauth2") {
        into[name] = mapOf("type" to "oauth2", "flows" to mapOf("authorizationCode" to mapOf("authorizationUrl" to authorizationUrl, "tokenUrl" to tokenUrl, "scopes" to scopes))) }
    /** OpenID Connect discovery: `openIdConnect("https://accounts.google.com/.well-known/openid-configuration")`. */
    fun openIdConnect(discoveryUrl: String, name: String = "openId") { into[name] = mapOf("type" to "openIdConnect", "openIdConnectUrl" to discoveryUrl) }
}

class DocsConfig {
    var title: String = "API Reference"
    var version: String = "1.0.0"
    var description: String = ""

    /** Where the site is served. The OpenAPI document is at `<path>/openapi.json`. */
    var path: String = "/docs"

    /** Turn the docs off, e.g. `enabled = System.getenv("ENV") != "production"`. */
    var enabled: Boolean = true

    internal val pages = ArrayList<ApiPage>()
    internal val schemes = LinkedHashMap<String, Map<String, Any?>>()
    private val themeConfig = ThemeConfig()

    /** Declares how clients authenticate, shown in the OpenAPI export (Postman, Swagger UI, code generators). Endpoints that need a token list the schemes you declare as alternatives; with none declared, a bearer token is assumed. */
    fun security(configure: SecuritySchemes.() -> Unit) { SecuritySchemes(schemes).configure() }

    /** Adds a hand-written page (Markdown) before the endpoints, like a GitBook chapter. */
    fun page(title: String, markdown: String) { pages += ApiPage(title, markdown.trimIndent()) }

    /** Colours, fonts, radius, logo and the starting colour scheme. See [ThemeConfig]. */
    fun theme(configure: ThemeConfig.() -> Unit) { themeConfig.configure() }

    internal val theme: ThemeConfig get() = themeConfig
}

/**
 * Serves the reference site: `container.http(adapter) { useDocs { title = "Shop API" } }`.
 * The docs routes skip the app's global guards, so they open without a token.
 */
fun HttpConfig.useDocs(configure: DocsConfig.() -> Unit = {}) {
    val cfg = DocsConfig().apply(configure)
    if (!cfg.enabled) return
    val base = "/" + cfg.path.trim('/')
    // The path is written into the page's style and script blocks, so it may only hold characters that cannot end them.
    require(Regex("""/[A-Za-z0-9/_.\-]*""").matches(base)) { "docs path \"${cfg.path}\" may only use letters, digits, / _ . and -" }
    val assets = "$base/assets"
    // built on first use, so the global prefix and module paths set later in the same block are included
    val spec by lazy { ApiSpec.build(container.controllerDefs(), cfg.title, cfg.version, cfg.description, cfg.pages) { def, path -> servedPath(def, path) } }
    val specJson by lazy { Json.write(spec.toMap() + mapOf("securitySchemes" to cfg.schemes)).toByteArray() }
    val openApiJson by lazy { Json.write(spec.toOpenApi(cfg.schemes)).toByteArray() }
    val index by lazy { renderIndex(cfg, base, assets) }

    fun ok(type: String, body: ByteArray, cache: String = "no-cache") = HttpResponse(200, mapOf("content-type" to type, "cache-control" to cache), body)
    mount(HttpMethod.GET, base) { ok("text/html; charset=utf-8", index) }
    mount(HttpMethod.GET, "$base/spec.json") { ok("application/json", specJson) }
    mount(HttpMethod.GET, "$base/openapi.json") { ok("application/json", openApiJson) }
    // One route per built file: the router matches literal paths, and the bundle's file names are known at build time.
    // Fonts shipped with the theme: checked and read when the docs are set up, served with a day's cache.
    for (font in cfg.theme.fontFiles()) {
        mount(HttpMethod.GET, "$assets/fonts/${font.fileName}") { ok(contentType(font.fileName), font.bytes, "public, max-age=86400") }
    }
    for (file in assetFiles()) {
        val body by lazy { assetBytes(file, assets) }
        // Next names chunks by content hash, so they can be cached for a year
        val cache = if (file.startsWith("_next/static/")) "public, max-age=31536000, immutable" else "no-cache"
        mount(HttpMethod.GET, "$assets/$file") { ok(contentType(file), body, cache) }
    }
    io.kest.core.Logger("DocsModule").log("API docs at $base")
}

/** Java: `Docs.use(http, d -> d.setTitle("Shop"))`. */
@JvmName("use")
fun HttpConfig.useDocs(configure: java.util.function.Consumer<DocsConfig>) = useDocs { configure.accept(this) }

/** The page: the built bundle's index with the title, the theme and the config the script reads. */
private fun renderIndex(cfg: DocsConfig, base: String, assets: String): ByteArray {
    val config = Json.write(linkedMapOf(
        "title" to cfg.title,
        "version" to cfg.version,
        "base" to base,
        "mode" to cfg.theme.mode.name.lowercase(),
        "logo" to cfg.theme.logo,
    ))
    val head = "<style id=\"kest-theme\">${cfg.theme.styleBlock(assets)}</style>" +
        "<script id=\"kest-config\" type=\"application/json\">${config.replace("<", "\\u003c")}</script>"
    return resourceBytes("index.html").toString(Charsets.UTF_8)
        .replace(ASSET_PLACEHOLDER, assets)
        .replace(Regex("<title>.*?</title>", RegexOption.DOT_MATCHES_ALL)) { "<title>${escapeHtml(cfg.title)}</title>" }
        .replaceFirst("</head>", head + "</head>")
        .toByteArray()
}

/** Text files get the real mount point in place of the placeholder the bundle was built with; binary files are served as they are. */
private fun assetBytes(file: String, assets: String): ByteArray {
    val raw = resourceBytes(file)
    return if (isText(file)) raw.toString(Charsets.UTF_8).replace(ASSET_PLACEHOLDER, assets).toByteArray() else raw
}

private const val ASSET_PLACEHOLDER = "/__KEST_ASSETS__"

private fun assetFiles(): List<String> = resourceBytes("files.txt").toString(Charsets.UTF_8).lines()
    .map { it.trim() }
    .filter { it.isNotEmpty() && it != "index.html" }

private fun isText(file: String): Boolean = file.substringAfterLast('.', "").lowercase() in setOf("js", "mjs", "css", "json", "html", "svg", "txt", "map")

private fun contentType(file: String): String = when (file.substringAfterLast('.', "").lowercase()) {
    "js", "mjs" -> "text/javascript; charset=utf-8"
    "css" -> "text/css; charset=utf-8"
    "json" -> "application/json"
    "html" -> "text/html; charset=utf-8"
    "svg" -> "image/svg+xml"
    "png" -> "image/png"
    "ico" -> "image/x-icon"
    "woff2" -> "font/woff2"
    "woff" -> "font/woff"
    "ttf" -> "font/ttf"
    "otf" -> "font/otf"
    "txt" -> "text/plain; charset=utf-8"
    else -> "application/octet-stream"
}

private fun escapeHtml(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

private fun resourceBytes(name: String): ByteArray =
    DocsConfig::class.java.getResourceAsStream("/io/kest/apidocs/ui/$name")?.use { it.readBytes() }
        ?: throw io.kest.core.KestException("api-docs resource $name is missing from the jar")

