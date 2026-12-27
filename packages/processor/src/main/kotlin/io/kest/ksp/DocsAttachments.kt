package io.kest.ksp

import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.KSValueParameter

/** Set per processing run: true when the app has `io.kest.framework:api-docs` on its classpath, so generated code may reference it. */
object Features { @Volatile var docs = false }

private const val DOCS = "io.kest.apidocs."
private const val API_TAG = DOCS + "ApiTag"
private const val API_TAGS = DOCS + "ApiTags"
private const val API_OPERATION = DOCS + "ApiOperation"
private const val API_RESPONSE = DOCS + "ApiResponse"
private const val API_PROPERTY = DOCS + "ApiProperty"
private const val API_HIDDEN = DOCS + "ApiHidden"
private const val API_BEARER = DOCS + "ApiBearerAuth"
private const val HTTP_ROLE = "io.kest.http.Role"
private const val HTTP_ROLES = "io.kest.http.Roles"
private const val HTTP_GUARDED = "io.kest.http.Guarded"
private const val HTTP_METADATA = "io.kest.http.Metadata"
private const val HTTP_AUTHENTICATED = "io.kest.http.Authenticated"
private const val HTTP_PRIVATE = "io.kest.http.Private"
private const val HTTP_PUBLIC = "io.kest.security.Public"

/**
 * io.kest.apidocs: turns each controller into a `ControllerDoc` (operations, parameter and body types, response shapes,
 * validation constraints, roles, decorators) attached to its provider. Nothing is read by reflection at runtime.
 */
class DocsAttachmentGenerator : AttachmentGenerator {

    override fun generate(provider: ProviderInfo, indent: String): String? {
        if (!Features.docs) return null
        if (provider.basePath == null || provider.routes.isEmpty()) return null
        val decl = provider.decl
        if (decl.annotation(API_HIDDEN) != null) return null

        val schemas = SchemaCollector()
        // @ApiTag names the controller's tag and describes it; @ApiTags adds more names. The tag comes first.
        val apiTag = decl.annotation(API_TAG)
        val classTags = (listOfNotNull(apiTag?.string("name")) + decl.annotation(API_TAGS)?.strings("value").orEmpty()).distinct()
        val defaultTag = classTags.firstOrNull() ?: decl.simpleName.asString().removeSuffix("Controller")
        // the description of the tag: @ApiTag's when given, otherwise the KDoc of the controller
        val tagDescription = apiTag?.string("description")?.takeIf { it.isNotBlank() } ?: decl.docString?.trim().orEmpty()
        val classRoles = rolesOf(decl)
        val ops = provider.routes.filter { it.fn.annotation(API_HIDDEN) == null }.map { operation(decl, it, classTags, defaultTag, classRoles, schemas) }
        val items = ops.joinToString(",\n$indent        ", "listOf(\n$indent        ", "\n$indent    )")
        return "io.kest.apidocs.ControllerDoc(tag = ${kstr(defaultTag)}, tagDescription = ${kstr(tagDescription)}, " +
            "operations = ${if (ops.isEmpty()) "listOf()" else items}, schemas = ${schemas.render()})"
    }

    private fun rolesOf(target: KSAnnotated): List<String> = target.annotations.flatMap { a ->
        when (a.fqn()) {
            HTTP_ROLE -> listOf(a.string("value"))
            HTTP_ROLES -> a.strings("value")
            else -> emptyList()
        }
    }.toList()

    private fun operation(owner: KSClassDeclaration, r: RouteInfo, classTags: List<String>, defaultTag: String, classRoles: List<String>, schemas: SchemaCollector): String {
        val fn = r.fn
        val op = fn.annotation(API_OPERATION)
        // @ApiTags on the handler adds to the controller's tags, as in @nestjs/swagger
        val tags = (classTags + (fn.annotation(API_TAGS)?.strings("value").orEmpty())).distinct().ifEmpty { listOf(defaultTag) }
        val doc = fn.docString?.trim().orEmpty()
        val docSummary = doc.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.removeSuffix(".").orEmpty()
        val summary = op?.string("summary")?.ifBlank { null } ?: docSummary.ifBlank { humanize(fn.simpleName.asString()) }
        val description = op?.string("description")?.ifBlank { null } ?: doc.lineSequence().drop(1).joinToString("\n").trim()
        val deprecated = op?.bool("deprecated") == true || fn.annotation("kotlin.Deprecated") != null

        val roles = rolesOf(fn).ifEmpty { classRoles }
        // @Authenticated and @Private close a route (on the class or the method) as they do at runtime; @Public on the method opens it again
        val closing = setOf(HTTP_AUTHENTICATED, HTTP_PRIVATE)
        val publicRoute = fn.annotation(HTTP_PUBLIC) != null || (fn.annotations.none { it.fqn() in closing } && owner.annotation(HTTP_PUBLIC) != null && owner.annotations.none { it.fqn() in closing })
        val closed = !publicRoute && (fn.annotations.any { it.fqn() in closing } || owner.annotations.any { it.fqn() in closing })
        val secured = roles.isNotEmpty() || fn.annotation(API_BEARER) != null || owner.annotation(API_BEARER) != null || closed

        val decorators = (fn.annotations + owner.annotations).mapNotNull { decoratorLabel(it) }.distinct().toList()

        // the parameters are documented inside @ApiOperation, named as in the route
        fun nested(name: String): Map<String, KSAnnotation> = (op?.arg(name) as? List<*>).orEmpty().filterIsInstance<KSAnnotation>().associateBy { it.string("name") }
        val pathDocs = nested("params")
        val queryDocs = nested("queries")
        val headerDocs = nested("headers")
        val params = r.params.filter { it.kind == "PARAM" || it.kind == "QUERY" || it.kind == "HEADER" }.map { p ->
            val meta = when (p.kind) { "PARAM" -> pathDocs[p.name]; "QUERY" -> queryDocs[p.name]; else -> headerDocs[p.name] }
            val location = when (p.kind) { "PARAM" -> "path"; "QUERY" -> "query"; else -> "header" }
            val required = p.kind == "PARAM" || !p.optional
            "io.kest.apidocs.ParamDoc(${kstr(p.name)}, ${kstr(location)}, ${typeExpr(p.type, schemas)}, $required, ${kstr(meta?.string("description") ?: "")}, ${kstr(meta?.string("example") ?: "")})"
        }
        val bodyParam = r.params.firstOrNull { it.kind == "BODY" }
        val bodyAnn = op?.arg("body") as? KSAnnotation
        // @ApiBody(type = Dto::class) describes the body with that class; otherwise the body parameter's type is used
        val described = (bodyAnn?.arg("type") as? KSType)?.takeIf { it.declaration.qualifiedName?.asString() != "kotlin.Unit" }
        val body = bodyParam?.let {
            val shape = if (described != null && it.name.isEmpty()) typeExpr(described, schemas) else bodyTypeExpr(owner, fn.simpleName.asString(), it, schemas)
            "io.kest.apidocs.BodyDoc($shape, ${kstr(bodyAnn?.string("description") ?: "")}, ${kstr(bodyAnn?.string("example") ?: "")})"
        }

        // responses come from repeated @ApiResponse on the handler and from @ApiOperation(responses = [...]), in that order
        val declared = (fn.annotations.filter { it.fqn() == API_RESPONSE }.toList() + (op?.arg("responses") as? List<*>).orEmpty().filterIsInstance<KSAnnotation>()).toList()
        val responses = ArrayList<String>()
        fun response(status: Int, text: String, type: String?) = responses.add("io.kest.apidocs.ResponseDoc($status, ${kstr(text)}, ${type ?: "null"})")
        for (a in declared) {
            val t = (a.arg("type") as? KSType)?.takeIf { it.declaration.qualifiedName?.asString() != "kotlin.Unit" }
            val status = a.int("status", 200)
            response(status, a.string("description").ifBlank { reason(status) }, t?.let { typeExpr(it, schemas) } ?: if (status >= 400) "io.kest.apidocs.T.ref(\"ErrorResponse\")" else null)
        }
        if (declared.none { it.int("status", 0) in 200..299 }) {
            val status = if (r.returnType == null) 204 else if (r.method == "POST") 201 else 200
            if (r.sse) {
                // @Sse: a text/event-stream of events. Each event's data is a string, or the JSON of the Flow's element.
                val element = sseElementType(r.returnType)
                val data = if (element == null || element.declaration.qualifiedName?.asString() == "io.kest.http.ServerSentEvent") "io.kest.apidocs.T.string(nullable = false)"
                    else typeExpr(element, schemas)
                responses.add(0, "io.kest.apidocs.ResponseDoc($status, ${kstr(reason(status))}, $data, \"text/event-stream\")")
            } else if (r.returnType?.declaration?.qualifiedName?.asString() == "kotlinx.coroutines.flow.Flow") {
                // a plain route returning a Flow is NDJSON: one JSON element per line, not one JSON array
                val element = sseElementType(r.returnType)?.let { typeExpr(it, schemas) } ?: "null"
                responses.add(0, "io.kest.apidocs.ResponseDoc($status, ${kstr(reason(status))}, $element, \"application/x-ndjson\")")
            } else {
                responses.add(0, "io.kest.apidocs.ResponseDoc($status, ${kstr(reason(status))}, ${r.returnType?.let { typeExpr(it, schemas) } ?: "null"})")
            }
        }
        val error = "io.kest.apidocs.T.ref(\"ErrorResponse\")"
        if ((body != null || params.isNotEmpty()) && declared.none { it.int("status", 0) == 400 }) response(400, "Malformed request or failed validation", error)
        if (secured && declared.none { it.int("status", 0) == 401 }) response(401, "Missing or invalid token", error)
        if (roles.isNotEmpty() && declared.none { it.int("status", 0) == 403 }) response(403, "The caller lacks the required role", error)

        return "io.kest.apidocs.OperationDoc(method = ${kstr(r.method)}, path = ${kstr(r.path)}, name = ${kstr(fn.simpleName.asString())}, " +
            "tags = ${strList(tags)}, summary = ${kstr(summary)}, description = ${kstr(description)}, deprecated = $deprecated, secured = $secured, " +
            "roles = ${strList(roles)}, decorators = ${strList(decorators)}, " +
            "params = listOf(${params.joinToString(", ")}), body = ${body ?: "null"}, responses = listOf(${responses.joinToString(", ")}))"
    }

    /** "RateLimit(perMinute=30)" for custom decorators; roles are shown separately, plain framework markers are skipped. */
    private fun decoratorLabel(a: KSAnnotation): String? {
        val decl = a.annotationType.resolve().declaration as? KSClassDeclaration ?: return null
        val name = decl.qualifiedName?.asString() ?: return null
        if (name == HTTP_ROLE || name == HTTP_ROLES) return null
        if (decl.annotation(HTTP_GUARDED) == null && decl.annotation(HTTP_METADATA) == null) return null
        val args = a.arguments.filter { it.name != null }.joinToString(", ") { "${it.name!!.asString()}=${show(it.value)}" }
        return if (args.isEmpty()) decl.simpleName.asString() else "${decl.simpleName.asString()}($args)"
    }

    private fun show(v: Any?): String = when (v) {
        is List<*> -> v.joinToString(", ", "[", "]") { show(it) }
        is KSType -> v.declaration.simpleName.asString()
        else -> v.toString()
    }

    private fun strList(items: List<String>) = if (items.isEmpty()) "listOf()" else items.joinToString(", ", "listOf(", ")") { kstr(it) }
    private fun reason(status: Int) = when (status) { 200 -> "Success"; 201 -> "Created"; 204 -> "No content"; 400 -> "Bad request"; 401 -> "Unauthorized"; 403 -> "Forbidden"; 404 -> "Not found"; 409 -> "Conflict"; else -> "Response" }
    private fun humanize(fn: String) = fn.replace(Regex("([a-z0-9])([A-Z])"), "$1 $2").replaceFirstChar { it.uppercase() }
}

private fun KSAnnotation.fqn(): String? = (annotationType.resolve().declaration as? KSClassDeclaration)?.qualifiedName?.asString()

/** Collects the DTO classes reachable from a controller's parameters and return types. */
private class SchemaCollector {
    private val rendered = LinkedHashMap<String, String>()
    private val inProgress = HashSet<String>()

    fun render(): String = if (rendered.isEmpty()) "listOf()" else rendered.values.joinToString(", ", "listOf(", ")")

    fun has(name: String): Boolean = name in rendered

    /** A schema the generator made itself, such as the level of a selected request body (see [bodyTypeExpr]). */
    fun addRaw(name: String, expression: String) { rendered[name] = expression }

    fun add(decl: KSClassDeclaration) {
        val name = decl.simpleName.asString()
        if (name in rendered || !inProgress.add(name)) return
        val rows = membersOf(decl).map { m ->
            val pname = m.name
            val meta = m.annotation(API_PROPERTY)
            val t = m.type
            val constraints = m.annotations.mapNotNull(::constraint).distinct()
            // Java fields cannot say "required": treat those with a presence constraint (or a primitive type) as required.
            val required = if (decl.isJava) (!m.nullable || constraints.any { it.startsWith("NotBlank") || it.startsWith("NotEmpty") }) else !t.isMarkedNullable && !m.hasDefault
            "io.kest.apidocs.PropDoc(${kstr(pname)}, ${typeExpr(t, this)}, $required, " +
                "${kstr(meta?.string("description") ?: "")}, ${kstr(meta?.string("example") ?: "")}, " +
                "${if (constraints.isEmpty()) "listOf()" else constraints.joinToString(", ", "listOf(", ")") { kstr(it) }})"
        }
        rendered[name] = "io.kest.apidocs.SchemaDoc(${kstr(name)}, ${kstr(decl.docString?.trim() ?: "")}, listOf(${rows.joinToString(", ")}))"
        inProgress.remove(name)
    }

    private fun constraint(a: Ann): String? {
        val fqn = a.fqn ?: return null
        if (!fqn.startsWith("io.kest.validation.")) return null
        val args = a.args.filter { it.first !in setOf("message", "groups") && it.second != null }
            .joinToString(" ") { (k, v) -> "$k=${if (v is List<*>) v.joinToString("|") else if (v is SrcRef) v.name else v}" }
        return fqn.substringAfterLast('.') + if (args.isEmpty()) "" else " $args"
    }
}

/**
 * The document of a request body. A whole body (`@Body`) is its parameter type. A selected part (`@Body("user.address")`) is the body that
 * contains it: an object with `user`, whose `address` is the parameter type. Each level is its own named schema, so the API reference shows
 * the shape the runtime reads (see BodySelection). A numeric step (`items.0`) is a list.
 */
private fun bodyTypeExpr(owner: KSClassDeclaration, operation: String, p: ParamInfo, schemas: SchemaCollector): String {
    if (p.name.isEmpty()) return typeExpr(p.type, schemas)
    val segments = p.name.split('.')
    return selectionLevel(owner, operation, segments, 0, p, schemas)
}

private fun selectionLevel(owner: KSClassDeclaration, operation: String, segments: List<String>, k: Int, p: ParamInfo, schemas: SchemaCollector): String {
    if (k == segments.size) return typeExpr(p.type, schemas)
    val step = segments[k]
    if (step.toIntOrNull() != null) return "io.kest.apidocs.T.array(${selectionLevel(owner, operation, segments, k + 1, p, schemas)})"
    val prefix = owner.simpleName.asString().removeSuffix("Controller") + operation.replaceFirstChar { it.uppercase() }
    val name = prefix + "Body" + segments.take(k + 1).joinToString("") { s -> s.filter { it.isLetterOrDigit() }.replaceFirstChar { it.uppercase() } }
    if (!schemas.has(name)) {
        val child = selectionLevel(owner, operation, segments, k + 1, p, schemas)
        val required = k + 1 < segments.size || !p.optional
        schemas.addRaw(name, "io.kest.apidocs.SchemaDoc(${kstr(name)}, \"\", listOf(io.kest.apidocs.PropDoc(${kstr(step)}, $child, $required, \"\", \"\", listOf())))")
    }
    return "io.kest.apidocs.T.ref(${kstr(name)})"
}

/** The type of each event of an `@Sse` route: the element of its Flow, or the value itself when the route returns one. */
private fun sseElementType(t: KSType?): KSType? =
    if (t == null) null
    else if (t.declaration.qualifiedName?.asString() == "kotlinx.coroutines.flow.Flow") t.arguments.firstOrNull()?.type?.resolve()
    else t

private fun typeExpr(t: KSType, schemas: SchemaCollector): String {
    val n = "nullable = ${t.isMarkedNullable}"
    val d = t.declaration as? KSClassDeclaration
    val q = d?.qualifiedName?.asString()
    val T = "io.kest.apidocs.T"
    return when {
        q == "kotlin.String" || q == "kotlin.Char" -> "$T.string(nullable = ${t.isMarkedNullable})"
        q == "java.util.UUID" -> "$T.string(\"uuid\", ${t.isMarkedNullable})"
        q == "kotlin.Int" || q == "kotlin.Short" || q == "kotlin.Byte" -> "$T.int($n)"
        q == "kotlin.Long" -> "$T.long($n)"
        q == "kotlin.Double" -> "$T.number(\"double\", ${t.isMarkedNullable})"
        q == "kotlin.Float" -> "$T.number(\"float\", ${t.isMarkedNullable})"
        q == "java.math.BigDecimal" -> "$T.number(\"decimal\", ${t.isMarkedNullable})"
        q == "kotlin.Boolean" -> "$T.bool($n)"
        q == "java.time.Instant" || q == "java.time.LocalDateTime" || q == "java.time.OffsetDateTime" || q == "java.time.ZonedDateTime" -> "$T.string(\"date-time\", ${t.isMarkedNullable})"
        q == "java.time.LocalDate" -> "$T.string(\"date\", ${t.isMarkedNullable})"
        q == "kotlin.ByteArray" -> "$T.string(\"byte\", ${t.isMarkedNullable})"
        q == "kotlin.Any" -> "$T.any($n)"
        // a Flow is streamed as one JSON value per line: documented as the array of its elements
        q == "kotlinx.coroutines.flow.Flow" -> t.arguments.firstOrNull()?.type?.resolve()?.let { "$T.array(${typeExpr(it, schemas)}, false)" } ?: "$T.any(false)"
        q in setOf("kotlin.collections.List", "kotlin.collections.Set", "kotlin.collections.Collection", "kotlin.collections.Iterable",
            "kotlin.collections.MutableList", "kotlin.collections.MutableSet", "kotlin.collections.MutableCollection", "java.util.List", "java.util.Set") ->
            "$T.array(${t.arguments.firstOrNull()?.type?.resolve()?.let { typeExpr(it, schemas) } ?: "$T.any()"}, ${t.isMarkedNullable})"
        q == "kotlin.collections.Map" || q == "kotlin.collections.MutableMap" || q == "java.util.Map" ->
            "$T.map(${t.arguments.getOrNull(1)?.type?.resolve()?.let { typeExpr(it, schemas) } ?: "$T.any()"}, ${t.isMarkedNullable})"
        d != null && d.classKind == ClassKind.ENUM_CLASS ->
            "$T.enum(listOf(${d.declarations.filterIsInstance<KSClassDeclaration>().filter { it.classKind == ClassKind.ENUM_ENTRY }.joinToString(", ") { kstr(it.simpleName.asString()) }}), ${t.isMarkedNullable})"
        d != null && d.classKind == ClassKind.CLASS && (d.primaryConstructor != null || d.isJava) -> { schemas.add(d); "$T.ref(${kstr(d.simpleName.asString())}, ${t.isMarkedNullable})" }
        else -> "$T.any($n)"
    }
}

private fun com.google.devtools.ksp.symbol.KSClassDeclaration.getDeclaredProperties() = this.declarations.filterIsInstance<com.google.devtools.ksp.symbol.KSPropertyDeclaration>()
