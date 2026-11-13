package io.kest.apidocs

import kotlin.reflect.KClass

// Documentation annotations, in the spirit of Swagger / @nestjs/swagger. The processor reads them at build time.

/** Groups a controller's endpoints under a heading in the sidebar. Default: the class name without "Controller". */
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class ApiTag(val name: String, val description: String = "")

/** Describes a handler. Without it, the KDoc comment is used (first sentence = summary). */
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class ApiOperation(val summary: String = "", val description: String = "", val deprecated: Boolean = false)

/** Documents a response. Repeat it for several status codes. [type] is the body type (`Unit::class`: no body). */
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME) @Repeatable
annotation class ApiResponse(val status: Int, val description: String = "", val type: KClass<*> = Unit::class)

/** Describes a DTO property. [example] is a JSON literal: `"jane@acme.com"` is written `example = "\"jane@acme.com\""`, a number as `"42"`. */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class ApiProperty(val description: String = "", val example: String = "")

/** Describes a handler parameter (@Param, @Query, @Header). [example] is plain text. */
@Target(AnnotationTarget.VALUE_PARAMETER) @Retention(AnnotationRetention.RUNTIME)
annotation class ApiParam(val description: String = "", val example: String = "")

/** Describes a handler's request body; [example] is a full JSON document shown in the sandbox. */
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class ApiBody(val description: String = "", val example: String = "")

/** Leaves a controller or handler out of the docs. */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class ApiHidden

/** Marks an endpoint as needing a bearer token; the sandbox then sends the token you entered. (@Role / @Roles imply it.) */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class ApiBearerAuth
