package io.kest.ksp

import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSType

/**
 * Generates the body of a `@SqlQuery` (or `@NativeQuery`) method: the SQL with its placeholders rewritten to JDBC `?`, and the call that runs it through
 * the repository's raw helpers. `:name` and `?N` are both accepted; the argument order follows the placeholders in the statement.
 */
internal fun rawMethod(
    fn: KSFunctionDeclaration, head: String, ret: KSType?, retQ: String, toRet: String, entity: KSClassDeclaration,
    names: List<String>, pageArg: String?, sortArg: String?, query: KSAnnotation, modifying: Boolean, javaFn: Boolean,
): String {
    val where = "@SqlQuery on ${fn.simpleName.asString()}"
    val aliases = names.map { n -> fn.parameters.first { it.name?.asString() == n }.annotation(ORM_PARAM)?.string("value")?.ifBlank { null } }
    val (sql, order) = rewritePlaceholders(query.string("value"), names, aliases, where)
    val args = "arrayOf<Any?>(${order.joinToString(", ")})"
    val q = kstr(sql)
    val paging = pageArg ?: "null"
    val sort = sortArg ?: "null"
    val elemQ = ret?.arguments?.firstOrNull()?.type?.resolve()?.declaration?.qualifiedName?.asString()
    val entityFqn = entity.fqn
    val entityName = entity.simpleName.asString()

    if (modifying) return when (retQ) {
        "kotlin.Unit" -> "$head { rawUpdate($q, $args) }"
        "kotlin.Long" -> "$head = rawUpdate($q, $args)"
        "kotlin.Int" -> "$head = rawUpdate($q, $args).toInt()"
        else -> throw IllegalArgumentException("$where is @Modifying, so it must return Int, Long or Unit, the number of changed rows")
    }

    val listTypes = setOf("kotlin.collections.List", "kotlin.collections.Collection", "kotlin.collections.Iterable", "kotlin.collections.MutableList")
    val scalarConversion = mapOf(
        "kotlin.Long" to "(it as Number).toLong()", "kotlin.Int" to "(it as Number).toInt()", "kotlin.Double" to "(it as Number).toDouble()",
        "kotlin.String" to "it.toString()", "kotlin.Boolean" to "it as Boolean",
    )
    return when {
        retQ in listTypes && elemQ == "kotlin.collections.Map" -> "$head = rawRows($q, $args, $paging, $sort)$toRet"
        retQ in listTypes && elemQ == entityFqn -> "$head = rawList($q, $args, $paging, $sort)$toRet"
        retQ == "io.kest.core.Page" && elemQ == entityFqn -> {
            if (pageArg == null) throw IllegalArgumentException("$where returns Page<$entityName>, so it needs a Pageable parameter")
            val (countSql, countArgs) = if (query.string("countQuery").isNotBlank()) {
                val (cs, co) = rewritePlaceholders(query.string("countQuery"), names, aliases, "$where (countQuery)")
                kstr(cs) to "arrayOf<Any?>(${co.joinToString(", ")})"
            } else "\"SELECT COUNT(*) FROM (\" + $q + \") kest_count\"" to args
            "$head = rawPage($q, $args, $countSql, $countArgs, $pageArg)"
        }
        retQ == "io.kest.core.Slice" && elemQ == entityFqn -> {
            if (pageArg == null) throw IllegalArgumentException("$where returns Slice<$entityName>, so it needs a Pageable parameter")
            "$head = rawSlice($q, $args, $pageArg)"
        }
        retQ == "java.util.Optional" && elemQ == entityFqn -> "$head = java.util.Optional.ofNullable(rawOne($q, $args))"
        retQ == entityFqn -> if (ret!!.isMarkedNullable || javaFn) "$head = rawOne($q, $args)"
            else "$head = rawOne($q, $args) ?: throw io.kest.orm.EntityNotFoundException(\"$entityName not found\")"
        retQ in scalarConversion -> {
            val conv = scalarConversion.getValue(retQ)
            if (ret!!.isMarkedNullable) "$head = rawScalar($q, $args)?.let { $conv }"
            else "$head = (rawScalar($q, $args) ?: rawNull()).let { $conv }"
        }
        else -> throw IllegalArgumentException(
            "$where must return List<$entityName>, List<Map<String, Any?>>, $entityName (nullable or not), Optional<$entityName>, Page<$entityName>, Slice<$entityName>, " +
                "or Long, Int, Double, String or Boolean for a scalar, or be @Modifying with Int, Long or Unit",
        )
    }
}

/**
 * Rewrites `:name` and `?N` placeholders to JDBC `?` and returns the argument names in the order the placeholders appear. Quoted text and `::`
 * casts are left alone. [aliases] are the `@PathParam` names, which take precedence over the Kotlin parameter names.
 */
internal fun rewritePlaceholders(sql: String, names: List<String>, aliases: List<String?>, where: String): Pair<String, List<String>> {
    val out = StringBuilder(); val order = ArrayList<String>()
    fun paramIndex(n: String): Int {
        aliases.indexOf(n).takeIf { it >= 0 }?.let { return it }
        names.indexOf(n).takeIf { it >= 0 }?.let { return it }
        throw IllegalArgumentException("$where uses :$n but the method has no parameter named '$n'")
    }
    var i = 0; var quote: Char? = null
    while (i < sql.length) {
        val ch = sql[i]
        when {
            quote != null -> { out.append(ch); if (ch == quote) quote = null; i++ }
            ch == '\'' || ch == '"' -> { quote = ch; out.append(ch); i++ }
            ch == ':' && i + 1 < sql.length && sql[i + 1] == ':' -> { out.append("::"); i += 2 }
            ch == ':' && i + 1 < sql.length && (sql[i + 1].isLetter() || sql[i + 1] == '_') -> {
                var j = i + 1
                while (j < sql.length && (sql[j].isLetterOrDigit() || sql[j] == '_')) j++
                order += names[paramIndex(sql.substring(i + 1, j))]; out.append('?'); i = j
            }
            ch == '?' && i + 1 < sql.length && sql[i + 1].isDigit() -> {
                var j = i + 1
                while (j < sql.length && sql[j].isDigit()) j++
                val k = sql.substring(i + 1, j).toInt()
                if (k < 1 || k > names.size) throw IllegalArgumentException("$where uses ?$k but the method has ${names.size} parameter(s) to bind")
                order += names[k - 1]; out.append('?'); i = j
            }
            ch == '?' -> throw IllegalArgumentException("$where has a bare ?: write ?1, ?2, ... for a positional parameter, or :name")
            else -> { out.append(ch); i++ }
        }
    }
    return out.toString() to order
}
