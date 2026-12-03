package io.kest.apidocs

/** The same documentation as an OpenAPI 3.0 document, so Postman, Insomnia and code generators can consume it. */
internal fun ApiSpec.toOpenApi(schemes: Map<String, Map<String, Any?>> = emptyMap()): Map<String, Any?> {
    val schemeMap = schemes.ifEmpty { mapOf("bearerAuth" to mapOf("type" to "http", "scheme" to "bearer")) }
    fun schema(t: TypeRef): Map<String, Any?> = when (t.kind) {
        "object" -> mapOf("\$ref" to "#/components/schemas/${t.ref}")
        "array" -> mapOf("type" to "array", "items" to schema(t.item ?: T.any()))
        "map" -> mapOf("type" to "object", "additionalProperties" to schema(t.item ?: T.any()))
        "enum" -> mapOf("type" to "string", "enum" to t.values)
        "any" -> emptyMap()
        else -> linkedMapOf<String, Any?>("type" to t.kind).also { m -> t.format?.let { m["format"] = it } }
    }.let { if (t.nullable && t.kind != "object") it + ("nullable" to true) else it }

    val paths = linkedMapOf<String, MutableMap<String, Any?>>()
    // an endpoint listed under several tags is one operation, carrying all of them
    for (op in tags.flatMap { it.operations }.distinctBy { it.id }) {
        val d = op.doc
        val path = op.fullPath.replace(Regex("\\{([^}]+)}"), "{$1}")
        val operation = linkedMapOf<String, Any?>(
            "tags" to d.tags, "summary" to d.summary, "description" to d.description, "operationId" to op.id,
            "parameters" to d.params.map { p ->
                linkedMapOf("name" to p.name, "in" to p.location, "required" to (p.required || p.location == "path"),
                    "description" to p.description, "schema" to schema(p.type)).also { m -> if (p.example.isNotEmpty()) m["example"] = p.example }
            },
            "responses" to d.responses.associate { r ->
                r.status.toString() to linkedMapOf<String, Any?>("description" to r.description).also { m ->
                    r.type?.let { m["content"] = mapOf("application/json" to mapOf("schema" to schema(it))) }
                }
            },
        )
        if (d.deprecated) operation["deprecated"] = true
        d.body?.let { operation["requestBody"] = mapOf("required" to true, "description" to it.description, "content" to mapOf("application/json" to mapOf("schema" to schema(it.type)))) }
        if (d.secured) operation["security"] = schemeMap.keys.map { mapOf(it to emptyList<String>()) }
        paths.getOrPut(path) { linkedMapOf() }[d.method.lowercase()] = operation
    }
    return linkedMapOf(
        "openapi" to "3.0.3",
        "info" to mapOf("title" to title, "version" to version, "description" to description),
        "tags" to tags.map { t -> linkedMapOf<String, Any?>("name" to t.name).also { m -> if (t.description.isNotEmpty()) m["description"] = t.description } },
        "paths" to paths,
        "components" to mapOf(
            "schemas" to schemas.mapValues { (_, s) ->
                if (s.values.isNotEmpty()) mapOf("type" to "string", "enum" to s.values)
                else linkedMapOf<String, Any?>(
                    "type" to "object", "description" to s.description,
                    "properties" to s.properties.associate { p ->
                        p.name to (schema(p.type) + (if (p.description.isNotEmpty()) mapOf("description" to p.description) else emptyMap()))
                    },
                    "required" to s.properties.filter { it.required }.map { it.name },
                )
            },
            "securitySchemes" to schemeMap,
        ),
    )
}
