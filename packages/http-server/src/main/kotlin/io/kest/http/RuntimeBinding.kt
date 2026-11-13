package io.kest.http

import kotlin.reflect.KClass
import kotlin.reflect.KType

/**
 * Binding of handler parameters by **run-time type**: what the processor's generated code does with `ctx.param<T>(...)`, for code that does not know `T` until start-up
 * (the `reflect` package, which serves Scala and Groovy). The rules are the same: a missing required value is a 400, values are converted to the parameter's type,
 * and the application's pipes (validation) run on the result.
 */
@Suppress("UNCHECKED_CAST")
private fun KType.kclass(): KClass<Any> = (classifier as? KClass<Any>) ?: throw BadRequestException("Unsupported parameter type $this")

fun HttpContext.bindParam(name: String, type: KType): Any =
    piped(Converters.convert(pathParams[name] ?: throw BadRequestException("Missing path parameter '$name'"), type.kclass(), name), ParamKind.PARAM, name, type)!!

fun HttpContext.bindQuery(name: String, type: KType, optional: Boolean, default: String?): Any? {
    val raw = request.query[name]?.firstOrNull() ?: default
    if (raw == null) { if (optional) return null; throw BadRequestException("Missing query parameter '$name'") }
    return piped(Converters.convert(raw, type.kclass(), name), ParamKind.QUERY, name, type)
}

/** `?ids=1&ids=2` and `?ids=1,2` both give [1, 2]. */
fun HttpContext.bindQueryList(name: String, element: KType, listType: KType, default: String?): List<Any> {
    val raw = request.query[name]?.flatMap { it.split(',') }?.filter { it.isNotEmpty() } ?: default?.split(',')?.filter { it.isNotEmpty() } ?: emptyList()
    @Suppress("UNCHECKED_CAST")
    return piped(raw.map { Converters.convert(it, element.kclass(), name) }, ParamKind.QUERY, name, listType) as List<Any>
}

fun HttpContext.bindHeader(name: String, type: KType, optional: Boolean, default: String?): Any? {
    val raw = request.header(name) ?: default
    if (raw == null) { if (optional) return null; throw BadRequestException("Missing header '$name'") }
    return piped(Converters.convert(raw, type.kclass(), name), ParamKind.HEADER, name, type)
}

fun HttpContext.bindCookie(name: String, type: KType, optional: Boolean): Any? {
    val raw = cookie(name)
    if (raw == null) { if (optional) return null; throw BadRequestException("Missing cookie '$name'") }
    return piped(Converters.convert(raw, type.kclass(), name), ParamKind.COOKIE, name, type)
}

/** The request body decoded into [type] (JSON or a form), or, with a [field], one property of a JSON body. */
fun HttpContext.bindBody(type: KType, field: String?, optional: Boolean): Any? {
    if (field != null) {
        val map = try { codec.decode(request.body, kotlin.reflect.typeOf<Map<String, Any?>>()) as? Map<*, *> } catch (e: Exception) { throw BadRequestException("Malformed request body") }
            ?: throw BadRequestException("Missing request body")
        val v = map[field]
        if (v == null) { if (optional) return null; throw BadRequestException("Missing body field '$field'") }
        val converted = if (type.kclass().isInstance(v)) v else codec.decode(codec.encode(v, null), type)
        return piped(converted, ParamKind.BODY, field, type)
    }
    val form = formAsJson()
    if (form != null) {
        val decodedForm = try { codec.decode(form, type) } catch (e: HttpException) { throw e } catch (e: Exception) { throw BadRequestException("Malformed form body") }
        return piped(decodedForm, ParamKind.BODY, "body", type)
    }
    if (request.body.isEmpty()) { if (optional) return null; throw BadRequestException("Request body is required") }
    val decoded = try { codec.decode(request.body, type) } catch (e: HttpException) { throw e } catch (e: Exception) { throw BadRequestException("Malformed request body") }
    return piped(decoded, ParamKind.BODY, "body", type)
}
