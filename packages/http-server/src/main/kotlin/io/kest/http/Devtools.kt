@file:JvmName("DevtoolsKt")
package io.kest.http

import io.kest.core.Container
import io.kest.core.Json

/** What the application is made of: modules, their imports, providers (with scope) and controllers. Also useful in CI to spot an unexpected change. */
object Devtools {
    fun graph(container: Container): Map<String, Any?> = linkedMapOf(
        "modules" to container.modules.map { m ->
            linkedMapOf<String, Any?>("name" to (m.type.simpleName ?: m.type.toString()), "global" to m.global, "imports" to m.imports.map { it.type.simpleName },
                "exports" to m.exports.map { it.simpleName },
                "controllers" to m.controllers.map { it.type.simpleName },
                "providers" to m.providers.map { p -> linkedMapOf("name" to (p.token?.toString() ?: p.type.simpleName), "scope" to p.scope.name, "binds" to p.binds.map { it.simpleName }) })
        },
        "providerCount" to container.providerCount,
    )
    fun graphJson(container: Container): String = Json.stringify(graph(container))

    /** Every route with the guards, interceptors, filters and pipes that apply to it. [servedPath] turns a controller path into the served path (prefix and module path included). */
    fun routes(container: Container, servedPath: (io.kest.core.ProviderDef, String) -> String): List<Map<String, Any?>> =
        container.controllerDefs().flatMap { def ->
            val c = def.attachments.filterIsInstance<HttpController>().firstOrNull() ?: return@flatMap emptyList()
            c.routes.map { r -> linkedMapOf<String, Any?>("method" to r.method.name, "path" to servedPath(def, joinPaths(c.basePath, r.path)), "controller" to def.type.simpleName, "handler" to r.name,
                "guards" to (c.guards + r.guards).map { it.simpleName }, "interceptors" to (c.interceptors + r.interceptors).map { it.simpleName },
                "filters" to (c.filters + r.filters).map { it.simpleName }, "pipes" to (c.pipes + r.pipes).map { it.simpleName }, "versions" to (r.versions.ifEmpty { c.versions }))
            }
        }
}

class DevtoolsConfig {
    /** Where the endpoints are served. */
    var path: String = "/_devtools"
    /** Turn it off: `enabled = System.getenv("ENV") != "production"`. */
    var enabled: Boolean = true
    /** When set, every request needs the header `x-devtools-token: <token>`. */
    var token: String? = null
}

/**
 * Serves `GET /_devtools/graph` (modules, imports, providers), `GET /_devtools/routes` (every route and what guards it) and a small page at `/_devtools` that shows both.
 * It exposes how the application is built: turn it off in production or set a `token`.
 */
fun HttpConfig.useDevtools(configure: DevtoolsConfig.() -> Unit = {}) {
    val cfg = DevtoolsConfig().apply(configure)
    if (!cfg.enabled) return
    val base = "/" + cfg.path.trim('/')
    fun reply(ctx: HttpContext, type: String, body: () -> String): HttpResponse {
        val t = cfg.token
        if (t != null && ctx.request.header("x-devtools-token") != t) throw UnauthorizedException("A devtools token is required")
        return HttpResponse(200, mapOf("content-type" to type, "cache-control" to "no-store"), body().toByteArray())
    }
    mount(HttpMethod.GET, "$base/graph") { ctx -> reply(ctx, "application/json") { Devtools.graphJson(container) } }
    mount(HttpMethod.GET, "$base/routes") { ctx -> reply(ctx, "application/json") { Json.stringify(Devtools.routes(container, ::servedPath)) } }
    mount(HttpMethod.GET, base) { ctx -> reply(ctx, "text/html; charset=utf-8") { PAGE.replace("{{base}}", base) } }
    io.kest.core.Logger("Devtools").log("Devtools at $base")
}

private val PAGE = """<!doctype html><meta charset=utf-8><title>Kest devtools</title>
<style>body{font:14px system-ui;margin:2rem;max-width:70rem}table{border-collapse:collapse;width:100%}td,th{border-bottom:1px solid #8884;padding:.3rem .5rem;text-align:left}code{font-family:ui-monospace,monospace}h2{margin-top:2rem}</style>
<h1>Kest devtools</h1><h2>Modules</h2><div id=m>loading…</div><h2>Routes</h2><div id=r>loading…</div>
<script>
const H=window.localStorage.getItem('kest-devtools-token')?{'x-devtools-token':window.localStorage.getItem('kest-devtools-token')}:{};
const esc=s=>String(s??'').replace(/[&<>]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;'}[c]));
fetch('{{base}}/graph',{headers:H}).then(r=>r.json()).then(g=>{document.getElementById('m').innerHTML='<table><tr><th>Module<th>Imports<th>Controllers<th>Providers</tr>'+g.modules.map(m=>'<tr><td><code>'+esc(m.name)+(m.global?' (global)':'')+'</code><td>'+esc(m.imports.join(', '))+'<td>'+esc(m.controllers.join(', '))+'<td>'+esc(m.providers.map(p=>p.name+(p.scope!=='SINGLETON'?' ['+p.scope+']':'')).join(', '))).join('')+'</table>'});
fetch('{{base}}/routes',{headers:H}).then(r=>r.json()).then(rs=>{document.getElementById('r').innerHTML='<table><tr><th>Method<th>Path<th>Handler<th>Guards<th>Interceptors<th>Filters</tr>'+rs.map(r=>'<tr><td>'+esc(r.method)+'<td><code>'+esc(r.path)+'</code><td>'+esc(r.controller+'.'+r.handler)+'<td>'+esc(r.guards.join(', '))+'<td>'+esc(r.interceptors.join(', '))+'<td>'+esc(r.filters.join(', '))).join('')+'</table>'});
</script>"""
