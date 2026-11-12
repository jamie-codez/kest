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

    /** Declares how clients authenticate, shown in the OpenAPI export (Postman, Swagger UI, code generators). Endpoints that need a token list the schemes you declare as alternatives; with none declared, a bearer token is assumed. */
    fun security(configure: SecuritySchemes.() -> Unit) { SecuritySchemes(schemes).configure() }

    /** Adds a hand-written page (Markdown) before the endpoints, like a GitBook chapter. */
    fun page(title: String, markdown: String) { pages += ApiPage(title, markdown.trimIndent()) }
}

/**
 * Serves the reference site: `container.http(adapter) { useDocs { title = "Shop API" } }`.
 * The docs routes skip the app's global guards, so they open without a token.
 */
fun HttpConfig.useDocs(configure: DocsConfig.() -> Unit = {}) {
    val cfg = DocsConfig().apply(configure)
    if (!cfg.enabled) return
    val base = "/" + cfg.path.trim('/')
    // built on first use, so the global prefix and module paths set later in the same block are included
    val spec by lazy { ApiSpec.build(container.controllerDefs(), cfg.title, cfg.version, cfg.description, cfg.pages) { def, path -> servedPath(def, path) } }
    val specJson by lazy { Json.write(spec.toMap()).toByteArray() }
    val openApiJson by lazy { Json.write(spec.toOpenApi(cfg.schemes)).toByteArray() }
    val index = resource("index.html").toString(Charsets.UTF_8)
        .replace("{{title}}", cfg.title.replace("<", "&lt;")).replace("{{base}}", base).toByteArray()

    fun ok(type: String, body: ByteArray) = HttpResponse(200, mapOf("content-type" to type, "cache-control" to "no-cache"), body)
    mount(HttpMethod.GET, base) { ok("text/html; charset=utf-8", index) }
    mount(HttpMethod.GET, "$base/spec.json") { ok("application/json", specJson) }
    mount(HttpMethod.GET, "$base/openapi.json") { ok("application/json", openApiJson) }
    mount(HttpMethod.GET, "$base/assets/{file}") { ctx ->
        when (ctx.pathParams["file"]) {
            "app.js" -> ok("text/javascript; charset=utf-8", resource("app.js"))
            "app.css" -> ok("text/css; charset=utf-8", resource("app.css"))
            else -> throw io.kest.http.NotFoundException("No such asset")
        }
    }
    io.kest.core.Logger("DocsModule").log("API docs at $base")
}

/** Java: `Docs.use(http, d -> d.setTitle("Shop"))`. */
@JvmName("use")
fun HttpConfig.useDocs(configure: java.util.function.Consumer<DocsConfig>) = useDocs { configure.accept(this) }

private fun resource(name: String): ByteArray =
    DocsConfig::class.java.getResourceAsStream("/io/kest/apidocs/ui/$name")?.use { it.readBytes() }
        ?: throw io.kest.core.KestException("api-docs resource $name is missing from the jar")
