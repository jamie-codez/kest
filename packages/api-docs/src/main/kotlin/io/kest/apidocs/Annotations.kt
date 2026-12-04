package io.kest.apidocs

import kotlin.reflect.KClass

// Documentation annotations, mirroring @nestjs/swagger. The processor reads them at build time.

/**
 * Groups the endpoints of a controller under one tag, and describes it, as the tags of `DocumentBuilder.addTag(name, description)`
 * do in @nestjs/swagger. The description is shown in the sidebar and the OpenAPI `tags` list; when it is left out, the KDoc of
 * the controller is used. Caveats, compared with [ApiTags]: it names one tag, it is valid on a controller only, and it is the
 * first tag of the controller. For several tags, or tags on a handler, use [ApiTags].
 */
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class ApiTag(val name: String, val description: String = "")

/**
 * Groups the endpoints of a controller under tag names, as `@ApiTags` does in @nestjs/swagger. On a class it applies to every
 * endpoint; on a handler it adds tags to that endpoint, which then appears under each of them. A controller without any tag is
 * grouped under its class name without "Controller". Names carry no description: that comes from [ApiTag] or the KDoc of the
 * controller. Use [ApiTag] for a described tag.
 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class ApiTags(vararg val value: String)

/**
 * Describes a handler: its summary and text (a KDoc comment is used when there is none), whether it is deprecated, and its
 * request body, path, query and header parameters, as `@ApiOperation` with `@ApiBody`, `@ApiParam`, `@ApiQuery` and `@ApiHeader` does
 * in @nestjs/swagger. The parameters are named as in the route.
 */
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class ApiOperation(
    val summary: String = "",
    val description: String = "",
    val deprecated: Boolean = false,
    val body: ApiBody = ApiBody(),
    val params: Array<ApiParam> = [],
    val queries: Array<ApiQuery> = [],
    val headers: Array<ApiHeader> = [],
    /** Responses other than the success one, with their bodies (the same as repeating [ApiResponse] on the handler). */
    val responses: Array<ApiResponse> = [],
)

/**
 * The request body of an [ApiOperation]. [type] is the DTO the body is described with (NestJS `@ApiBody({ type })`); when it is left out, the body
 * parameter's own type is used. Its structure (fields, nested objects, lists) is read from the class at build time. [example] is a full JSON document shown in the sandbox.
 */
annotation class ApiBody(val description: String = "", val example: String = "", val type: KClass<*> = Unit::class)

/** A path parameter of an [ApiOperation]: [name] is the placeholder in the route. [example] is plain text. */
annotation class ApiParam(val name: String, val description: String = "", val example: String = "")

/** A query parameter of an [ApiOperation]: [name] is the query-string key. [example] is plain text. */
annotation class ApiQuery(val name: String, val description: String = "", val example: String = "")

/** A header parameter of an [ApiOperation]: [name] is the header. [example] is plain text. */
annotation class ApiHeader(val name: String, val description: String = "", val example: String = "")

/** Documents a response. Repeat it for several status codes. [type] is the body type (`Unit::class`: no body). */
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME) @Repeatable
annotation class ApiResponse(val status: Int, val description: String = "", val type: KClass<*> = Unit::class)

/** Describes a DTO property. [example] is a JSON literal: `"jane@acme.com"` is written `example = "\"jane@acme.com\""`, a number as `"42"`. */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class ApiProperty(val description: String = "", val example: String = "")

/** Leaves a controller or handler out of the docs (`@ApiExcludeController` / `@ApiExcludeEndpoint` in @nestjs/swagger). */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class ApiHidden

/**
 * Marks an endpoint as needing a bearer token; the sandbox then sends the token you entered. @Role, @Roles, @Authenticated and @Private imply it, on the
 * class or the method. A method marked @Public is not secured, even in a secured class.
 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class ApiBearerAuth
