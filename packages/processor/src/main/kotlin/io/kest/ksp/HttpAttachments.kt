package io.kest.ksp

/**
 * The http-server package's part of descriptor generation: turns @Get/@Post/... methods into
 * `io.kest.http.HttpController(basePath, routes)`. Everything is referenced by fully-qualified name
 * (no imports), so an app without the http-server package still compiles.
 */
class HttpAttachmentGenerator : AttachmentGenerator {

    override fun generate(provider: ProviderInfo, indent: String): String? {
        val base = provider.basePath ?: return null
        if (provider.routes.isEmpty()) return null
        val routes = provider.routes.map { route(provider, it) }
        val cls = decoratorsOf(provider.decl) { System.err.println("[kest] $it") }
        val nb = if (provider.decl.annotation("io.kest.http.NonBlocking") != null) ", nonBlocking = true" else ""
        return "io.kest.http.HttpController(basePath = ${kstr(base)}, routes = ${listOfExpressions(routes, "$indent    ")}" +
            "${decorators(cls)}$nb${if (provider.host.isNotEmpty()) ", host = ${kstr(provider.host)}" else ""})"
    }

    private fun route(owner: ProviderInfo, r: RouteInfo): String {
        val returns = r.returnType?.takeIf { it.isDenotable() }?.let { ", returnType = kotlin.reflect.typeOf<${it.render()}>()" } ?: ""
        val plainCall = "(c as ${owner.fqn}).${r.fn.simpleName.asString()}(${r.params.joinToString(", ") { arg(it) }})"
        // @Render("home"): what the handler returns is the model of that view (a handler may also return a View itself)
        val render = r.fn.annotation("io.kest.http.Render")?.string("value")
        val call = if (render != null) "io.kest.http.View.of(${kstr(render)}, $plainCall)" else plainCall
        val dec = decoratorsOf(r.fn) { System.err.println("[kest] $it") }
        val name = ", name = ${kstr(r.fn.simpleName.asString())}"
        val code = r.fn.annotation("io.kest.http.HttpCode")?.int("value", 0)?.takeIf { it != 0 }?.let { ", httpCode = $it" } ?: ""
        val headers = r.fn.annotations.filter { (it.annotationType.resolve().declaration.qualifiedName?.asString()) == "io.kest.http.SetHeader" }.toList()
            .let { list -> if (list.isEmpty()) "" else ", responseHeaders = listOf(" + list.joinToString(", ") { "${kstr(it.string("name"))} to ${kstr(it.string("value"))}" } + ")" }
        val nonBlocking = if (r.fn.annotation("io.kest.http.NonBlocking") != null) ", nonBlocking = true" else ""
        val sse = if (r.sse) ", sse = true" else ""
        val redirect = r.fn.annotation("io.kest.http.Redirect")?.let { ", redirectUrl = ${kstr(it.string("url"))}, redirectStatus = ${it.int("status", 302)}" } ?: ""
        return "io.kest.http.RouteDef(method = io.kest.http.HttpMethod.${r.method}, path = ${kstr(r.path)}$returns$name${decorators(dec)}$code$headers$redirect$nonBlocking$sse) { c, ctx -> $call }"
    }

    private fun decorators(d: DecoratorInfo): String =
        (if (d.guards.isEmpty()) "" else ", guards = listOf(${d.guards.joinToString(", ")})") +
            (if (d.metadata.isEmpty()) "" else ", metadata = listOf(${d.metadata.joinToString(", ")})") +
            (if (d.interceptors.isEmpty()) "" else ", interceptors = listOf(${d.interceptors.joinToString(", ")})") +
            (if (d.filters.isEmpty()) "" else ", filters = listOf(${d.filters.joinToString(", ")})") +
            (if (d.pipes.isEmpty()) "" else ", pipes = listOf(${d.pipes.joinToString(", ")})") +
            (if (d.versions.isEmpty()) "" else ", versions = listOf(${d.versions.joinToString(", ") { kstr(it) }})")

    private fun pipeList(p: ParamInfo): String = p.pipes.joinToString(", ", "listOf(", ")") { "$it::class" }

    /** One handler parameter: how to pull it out of the request. */
    private fun arg(p: ParamInfo): String {
        val nonNull = p.type.makeNotNullable().render()
        val nullable = p.optional
        val qname = (p.type.declaration.qualifiedName?.asString() ?: "")
        val isList = qname == "kotlin.collections.List" || qname == "kotlin.collections.MutableList" || qname == "kotlin.collections.Collection" || qname == "java.util.List"
        val elem = if (isList) p.type.arguments.firstOrNull()?.type?.resolve()?.makeNotNullable()?.render() ?: "kotlin.String" else nonNull
        val dflt = p.default?.let { kstr(it) }
        return when (p.kind) {
            // a custom decorator's value goes through the global pipes too, as NestJS runs pipes on custom decorators
            "CUSTOM" -> "(ctx.piped(ctx.resolveParam(${p.name}::class, ${p.default ?: "null"}), io.kest.http.ParamKind.CUSTOM, \"\", kotlin.reflect.typeOf<${p.type.render()}>()) as ${p.type.render()})"
            "PARAM" -> when {
                p.objectBinding -> "ctx.paramObject<$nonNull>()"
                p.pipes.isNotEmpty() -> "ctx.paramPiped<$nonNull>(${kstr(p.name)}, ${pipeList(p)})"
                else -> "ctx.param<$nonNull>(${kstr(p.name)})"
            }
            "QUERY" -> if (p.objectBinding) "ctx.queryObject<$nonNull>()" else when {
                p.pipes.isNotEmpty() -> "(ctx.queryPiped<$nonNull>(${kstr(p.name)}, ${pipeList(p)}, $nullable, ${dflt ?: "null"})" + (if (nullable) ")" else " ?: throw io.kest.http.BadRequestException(\"Missing query parameter '${p.name}'\"))")
                isList -> "ctx.queryList<$elem>(${kstr(p.name)}${dflt?.let { ", $it" } ?: ""})"
                dflt != null -> "ctx.queryDefault<$nonNull>(${kstr(p.name)}, $dflt)"
                nullable -> "ctx.queryOrNull<$nonNull>(${kstr(p.name)})"
                else -> "ctx.query<$nonNull>(${kstr(p.name)})"
            }
            "HEADER" -> when {
                p.pipes.isNotEmpty() -> "(ctx.headerPiped<$nonNull>(${kstr(p.name)}, ${pipeList(p)}, $nullable, ${dflt ?: "null"})" + (if (nullable) ")" else " ?: throw io.kest.http.BadRequestException(\"Missing header '${p.name}'\"))")
                dflt != null -> "ctx.headerDefault<$nonNull>(${kstr(p.name)}, $dflt)"
                nullable -> "ctx.headerOrNull<$nonNull>(${kstr(p.name)})"
                else -> "ctx.header<$nonNull>(${kstr(p.name)})"
            }
            "COOKIE" -> if (nullable) "ctx.cookieOrNull<$nonNull>(${kstr(p.name)})" else "ctx.cookieRequired<$nonNull>(${kstr(p.name)})"
            "PRINCIPAL" -> if (nullable) "(ctx.principal as? ${p.type.makeNotNullable().render()})" else "(ctx.principal as? ${p.type.render()} ?: throw io.kest.http.UnauthorizedException(\"Authentication required\"))"
            "SESSION" -> "ctx.session"
            "IP" -> if (nullable) "ctx.ip" else "(ctx.ip ?: \"\")"
            "FILE" -> if (nullable) "ctx.optionalFile(${kstr(p.name)}, ${p.default ?: "2097152"}L)" else "ctx.requiredFile(${kstr(p.name)}, ${p.default ?: "2097152"}L)"
            "FILES" -> "ctx.fileList(${kstr(p.name)}, ${p.default ?: "2097152"}L)"
            "BODY" -> (if (p.groups.isEmpty()) "ctx" else "ctx.withValidationGroups(listOf(${p.groups.joinToString { "$it::class.java" }}))") + (if (p.name.isNotEmpty()) ".bodyField<${p.type.render()}>(${kstr(p.name)})" else ".body<${p.type.render()}>()")
            "REQUEST" -> "ctx.request"
            "RESPONSE" -> "ctx.rawResponse(${p.name == "passthrough"})"
            else -> "ctx"
        }
    }
}
