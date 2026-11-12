package io.kest.http

import kotlin.reflect.KType

enum class ParamKind { PARAM, QUERY, HEADER, BODY, COOKIE, FILE }

/** Describes the handler argument a [Pipe] is looking at. */
class ArgumentMetadata(
    val kind: ParamKind, val name: String, val type: KType,
    /** Validation groups requested for this argument with `@Validated(Group::class)`; empty means the pipe's own setting. */
    val groups: List<Class<*>> = emptyList(),
)

/**
 * Runs on every bound handler argument, after it has been read and converted and before the handler is called.
 * Return the (possibly transformed) value, or throw an [HttpException] to reject the request.
 * Register globally with `container.http(adapter) { usePipes(ValidationPipe::class) }`.
 */
fun interface Pipe {
    fun transform(value: Any?, meta: ArgumentMetadata): Any?
}
