package io.kest.apidocs

import io.kest.http.HttpController

// ---- What the processor generates (one ControllerDoc per documented controller, attached to its ProviderDef) ----

/** A type as documentation sees it. Build with [T]. */
class TypeRef(
    val kind: String,                 // string | integer | number | boolean | object | array | map | enum | any
    val format: String? = null,       // int32 | int64 | uuid | date-time | date | decimal | byte | email ...
    val ref: String? = null,          // schema name when kind == object
    val item: TypeRef? = null,        // array element / map value
    val values: List<String> = emptyList(),
    val nullable: Boolean = false,
) {
    fun toMap(): Map<String, Any?> = linkedMapOf<String, Any?>("kind" to kind).also {
        format?.let { f -> it["format"] = f }; ref?.let { r -> it["ref"] = r }; item?.let { i -> it["item"] = i.toMap() }
        if (values.isNotEmpty()) it["values"] = values
        if (nullable) it["nullable"] = true
    }
}

/** Constructors the generated code uses. */
object T {
    fun string(format: String? = null, nullable: Boolean = false) = TypeRef("string", format, nullable = nullable)
    fun int(nullable: Boolean = false) = TypeRef("integer", "int32", nullable = nullable)
    fun long(nullable: Boolean = false) = TypeRef("integer", "int64", nullable = nullable)
    fun number(format: String? = null, nullable: Boolean = false) = TypeRef("number", format, nullable = nullable)
    fun bool(nullable: Boolean = false) = TypeRef("boolean", nullable = nullable)
    fun any(nullable: Boolean = false) = TypeRef("any", nullable = nullable)
    fun ref(name: String, nullable: Boolean = false) = TypeRef("object", ref = name, nullable = nullable)
    fun enum(values: List<String>, nullable: Boolean = false) = TypeRef("enum", values = values, nullable = nullable)
    fun array(item: TypeRef, nullable: Boolean = false) = TypeRef("array", item = item, nullable = nullable)
    fun map(value: TypeRef, nullable: Boolean = false) = TypeRef("map", item = value, nullable = nullable)
}

class ParamDoc(val name: String, val location: String, val type: TypeRef, val required: Boolean, val description: String = "", val example: String = "") {
    fun toMap() = mapOf("name" to name, "in" to location, "type" to type.toMap(), "required" to required, "description" to description, "example" to example)
}

class BodyDoc(val type: TypeRef, val description: String = "", val example: String = "") {
    fun toMap() = mapOf("type" to type.toMap(), "description" to description, "example" to example)
}

class ResponseDoc(val status: Int, val description: String, val type: TypeRef? = null, val mediaType: String = "application/json") {
    fun toMap() = mapOf("status" to status, "description" to description, "type" to type?.toMap(), "mediaType" to mediaType)
}

class PropDoc(val name: String, val type: TypeRef, val required: Boolean, val description: String = "", val example: String = "", val constraints: List<String> = emptyList()) {
    fun toMap() = mapOf("name" to name, "type" to type.toMap(), "required" to required, "description" to description, "example" to example, "constraints" to constraints)
}

class SchemaDoc(val name: String, val description: String = "", val properties: List<PropDoc> = emptyList(), val values: List<String> = emptyList()) {
    fun toMap() = mapOf("name" to name, "description" to description, "properties" to properties.map { it.toMap() }, "values" to values)
}

class OperationDoc(
    val method: String,
    val path: String,                    // relative to the controller's base path
    val name: String,                    // handler function name
    val tags: List<String> = emptyList(), // the groups the endpoint is listed under (the controller's, plus @ApiTags on the handler)
    val summary: String = "",
    val description: String = "",
    val deprecated: Boolean = false,
    val secured: Boolean = false,
    val roles: List<String> = emptyList(),
    val decorators: List<String> = emptyList(),   // e.g. "RateLimit(perMinute=30)": shown as badges
    val params: List<ParamDoc> = emptyList(),
    val body: BodyDoc? = null,
    val responses: List<ResponseDoc> = emptyList(),
)

class ControllerDoc(
    val tag: String,
    val tagDescription: String = "",
    val operations: List<OperationDoc> = emptyList(),
    val schemas: List<SchemaDoc> = emptyList(),
)

// ---- The assembled document, served to the UI as JSON ----

class ApiPage(val title: String, val markdown: String)

class ApiSpec(
    val title: String,
    val version: String,
    val description: String,
    val pages: List<ApiPage>,
    val tags: List<TagSpec>,
    val schemas: Map<String, SchemaDoc>,
) {
    class TagSpec(val name: String, val description: String, val operations: List<Op>)

    class Op(val id: String, val doc: OperationDoc, val fullPath: String) {
        fun toMap(): Map<String, Any?> = linkedMapOf(
            "id" to id, "method" to doc.method, "path" to fullPath, "name" to doc.name, "tags" to doc.tags, "summary" to doc.summary,
            "description" to doc.description, "deprecated" to doc.deprecated, "secured" to doc.secured, "roles" to doc.roles,
            "decorators" to doc.decorators, "params" to doc.params.map { it.toMap() }, "body" to doc.body?.toMap(),
            "responses" to doc.responses.map { it.toMap() },
        )
    }

    fun toMap(): Map<String, Any?> = linkedMapOf(
        "title" to title, "version" to version, "description" to description,
        "pages" to pages.map { mapOf("title" to it.title, "markdown" to it.markdown) },
        "tags" to tags.map { t -> mapOf("name" to t.name, "description" to t.description, "operations" to t.operations.map { it.toMap() }) },
        "schemas" to schemas.mapValues { it.value.toMap() },
    )

    companion object {
        /** Gathers every [ControllerDoc] attached to the container's controllers. */
        fun build(controllers: List<io.kest.core.ProviderDef>, title: String, version: String, description: String, pages: List<ApiPage>, served: (io.kest.core.ProviderDef, String) -> String = { _, p -> p }): ApiSpec {
            val schemas = linkedMapOf<String, SchemaDoc>()
            schemas["ErrorResponse"] = SchemaDoc("ErrorResponse", "Every error uses this shape.", listOf(
                PropDoc("statusCode", T.int(), true, "HTTP status code", "400"),
                PropDoc("message", T.array(T.string()), true, "A message, or one entry per failed validation rule", "[\"email must be an email\"]"),
                PropDoc("error", T.string(), true, "Reason phrase", "\"Bad Request\""),
            ))
            val byTag = linkedMapOf<String, MutableList<Op>>()
            val tagText = HashMap<String, String>()
            for (def in controllers) {
                val http = def.attachments.filterIsInstance<HttpController>().firstOrNull() ?: continue
                val doc = def.attachments.filterIsInstance<ControllerDoc>().firstOrNull() ?: continue
                doc.schemas.forEach { schemas.putIfAbsent(it.name, it) }
                if (doc.tagDescription.isNotBlank()) tagText.putIfAbsent(doc.tag, doc.tagDescription)
                for (op in doc.operations) {
                    val full = served(def, io.kest.http.joinPaths(http.basePath, op.path))
                    val entry = Op("${op.method.lowercase()}-" + full.trim('/').replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').ifEmpty { "root" }, op, full)
                    // an endpoint with several tags is listed under each of them, as in the Swagger UI
                    for (tagName in op.tags.ifEmpty { listOf(doc.tag) }) byTag.getOrPut(tagName) { ArrayList() } += entry
                }
            }
            val tags = byTag.map { (name, ops) -> TagSpec(name, tagText[name] ?: "", ops) }
            return ApiSpec(title, version, description, pages, tags, schemas)
        }
    }
}
