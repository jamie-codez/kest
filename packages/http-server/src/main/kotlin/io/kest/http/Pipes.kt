package io.kest.http

import kotlin.reflect.KType

/** Where a bound value came from. [CUSTOM] is a value from a `@ParamDecorator`: the global pipes see it too (NestJS runs pipes on custom decorators). */
enum class ParamKind { PARAM, QUERY, HEADER, BODY, COOKIE, FILE, CUSTOM }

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

/**
 * NestJS `{ provide: APP_PIPE, useClass: ValidationPipe }`: a pipe that runs on every bound argument of the application. List it in a module's
 * `providers` with this annotation; it is resolved from the container.
 */
@io.kest.core.Injectable
@io.kest.core.Discoverable
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class AppPipe
