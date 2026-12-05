package io.kest.reflect

import io.kest.core.KestException
import io.kest.http.*
import java.lang.reflect.Method
import java.lang.reflect.Parameter
import java.lang.annotation.IncompleteAnnotationException
import java.util.Optional
import kotlin.reflect.KParameter
import kotlin.reflect.jvm.kotlinFunction

/** How one handler parameter is filled from the request, decided once at start-up from its annotations and type. */
internal typealias Binder = (HttpContext) -> Any?

private const val NO_DEFAULT_VALUE = "\u0000"

internal fun bindersOf(method: Method): List<Binder> {
    val kotlinParams = runCatching { method.kotlinFunction?.parameters?.filter { it.kind == KParameter.Kind.VALUE } }.getOrNull()
    return method.parameters.mapIndexed { i, p -> binderOf(method, p, kotlinParams?.getOrNull(i)?.type?.isMarkedNullable == true) }
}

private fun where(m: Method) = "${m.declaringClass.simpleName}.${m.name}"

private fun nameOf(m: Method, p: Parameter, written: String): String = written.ifEmpty {
    if (p.isNamePresent) p.name
    else throw KestException("${where(m)}: name the parameter, for example @QueryParam(\"limit\") or @PathParam(\"id\"): Scala and Groovy do not keep parameter names. (In Java, compile with -parameters.)")
}

private fun isNullable(p: Parameter, kotlinNullable: Boolean) = kotlinNullable || p.annotations.any { it.annotationClass.java.simpleName.equals("Nullable", true) }

private fun binderOf(m: Method, p: Parameter, kotlinNullable: Boolean): Binder {
    val wrapped = p.type == Optional::class.java                                  // java.util.Optional<T>: absent is Optional.empty()
    val javaType = if (wrapped) (p.parameterizedType as? java.lang.reflect.ParameterizedType)?.actualTypeArguments?.firstOrNull() ?: Any::class.java else p.parameterizedType
    val raw = javaType.rawClass
    val type = javaType.toKType()
    val optional = wrapped || isNullable(p, kotlinNullable)
    fun out(v: Any?): Any? = if (wrapped) Optional.ofNullable(v) else v

    p.getAnnotation(PathParam::class.java)?.let { a -> val n = nameOf(m, p, a.value); return { ctx -> out(ctx.bindParam(n, type)) } }
    p.getAnnotation(QueryParam::class.java)?.let { a ->
        val n = nameOf(m, p, a.value); val dflt = a.defaultValue.takeIf { it != NO_DEFAULT_VALUE }
        if (Collection::class.java.isAssignableFrom(raw) || Iterable::class.java == raw) {
            val element = (javaType as? java.lang.reflect.ParameterizedType)?.actualTypeArguments?.firstOrNull()?.toKType() ?: String::class.java.toKType()
            return { ctx -> ctx.bindQueryList(n, element, type, dflt) }
        }
        return { ctx -> out(ctx.bindQuery(n, type, optional || dflt != null, dflt)) }
    }
    p.getAnnotation(Header::class.java)?.let { a ->
        val n = nameOf(m, p, a.value); val dflt = a.defaultValue.takeIf { it != NO_DEFAULT_VALUE }
        return { ctx -> out(ctx.bindHeader(n, type, optional || dflt != null, dflt)) }
    }
    p.getAnnotation(Cookie::class.java)?.let { a -> val n = nameOf(m, p, a.value); return { ctx -> out(ctx.bindCookie(n, type, optional)) } }
    p.getAnnotation(Body::class.java)?.let { a ->
        val field = a.value.ifEmpty { null }
        val groups = p.getAnnotation(Validated::class.java)?.let { v -> try { v.groups.map { it.java } } catch (_: IncompleteAnnotationException) { emptyList() } } ?: emptyList()   // a bare @Validated from Groovy has no classfile default
        return { ctx -> out((if (groups.isEmpty()) ctx else ctx.withValidationGroups(groups)).bindBody(type, field, optional)) }
    }
    p.getAnnotation(FormFile::class.java)?.let { a ->
        val n = nameOf(m, p, a.value)
        return { ctx -> if (optional) ctx.optionalFile(n, a.maxSize) else ctx.requiredFile(n, a.maxSize) }
    }
    p.getAnnotation(FormFiles::class.java)?.let { a -> val n = nameOf(m, p, a.value); return { ctx -> ctx.fileList(n, a.maxSize) } }
    if (p.isAnnotationPresent(Ip::class.java)) return { ctx -> if (optional) ctx.ip else (ctx.ip ?: "") }
    // a parameter decorator of your own
    p.annotations.firstOrNull { it.annotationClass.java.isAnnotationPresent(ParamDecorator::class.java) }?.let { a ->
        val resolver = a.annotationClass.java.getAnnotation(ParamDecorator::class.java).resolver
        @Suppress("UNCHECKED_CAST") return { ctx -> ctx.resolveParam(resolver as kotlin.reflect.KClass<out ParamResolver<Annotation>>, a) }
    }
    // by type
    return when {
        raw == HttpContext::class.java -> { ctx -> ctx }
        raw == HttpRequest::class.java || p.isAnnotationPresent(Request::class.java) -> { ctx -> ctx.request }
        raw == Session::class.java -> { ctx -> ctx.session }
        Principal::class.java.isAssignableFrom(raw) -> { ctx ->
            val who = ctx.principal
            if (who == null) { if (optional) null else throw UnauthorizedException("Authentication required") }
            else if (raw.isInstance(who)) who else if (optional) null else throw ForbiddenException("Forbidden")
        }
        else -> throw KestException("${where(m)}: parameter '${if (p.isNamePresent) p.name else p.type.simpleName}' needs @PathParam, @QueryParam, @Header, @Cookie, @Body, @Ip or @FormFile, or must be an HttpContext, HttpRequest, Session or Principal")
    }
}
