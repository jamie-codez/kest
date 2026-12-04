package io.kest.http

import kotlin.reflect.KType

enum class HttpMethod {
    GET, POST, PUT, DELETE, PATCH, HEAD, OPTIONS;

    companion object {
        fun parse(name: String): HttpMethod? = entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }
}

/**
 * Open so that engines can back it with their own header storage and avoid copying
 * (the Netty adapter overrides [header] to read straight from Netty's headers).
 * Plain adapters pass [headers] with LOWER-CASE keys.
 */
@io.kest.core.Provided
open class HttpRequest(
    val method: HttpMethod,
    val path: String,
    val query: Map<String, List<String>> = emptyMap(),
    headers: Map<String, List<String>> = emptyMap(),
    val body: ByteArray = ByteArray(0),
    /** The peer's address as the engine saw it (before any proxy header). */
    val remoteAddress: String? = null,
) {
    /** Per-request values shared by middleware and the handler (e.g. the session). */
    val attributes: MutableMap<String, Any?> = java.util.Collections.synchronizedMap(HashMap())
    private val baseHeaders = headers
    open val headers: Map<String, List<String>> get() = baseHeaders
    open fun header(name: String): String? = (baseHeaders[name] ?: baseHeaders[name.lowercase()])?.firstOrNull()
}

class HttpResponse(
    val status: Int,
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray = ByteArray(0),
    /** Each entry is a full `Set-Cookie` header value (a response may set several). */
    val setCookies: List<String> = emptyList(),
    /** A body written incrementally (SSE, large files). When set, [body] is ignored. */
    val stream: ResponseStream? = null,
) {
    fun withHeader(name: String, value: String) = HttpResponse(status, headers + (name to value), body, setCookies, stream)
    fun withHeaders(extra: Map<String, String>) = if (extra.isEmpty()) this else HttpResponse(status, headers + extra, body, setCookies, stream)
    fun withBody(bytes: ByteArray) = HttpResponse(status, headers, bytes, setCookies, null)
}

/**
 * Serialises request/response bodies. Implementations live in separate modules
 * (kest-json-kotlinx, kest-json-jackson) so core stays dependency-free.
 * Generated code passes `typeOf<T>()`, so generics (List<UserDto>) survive erasure.
 */
interface Codec {
    val contentType: String get() = "application/json"
    fun decode(bytes: ByteArray, type: KType): Any?

    /** For Java callers, which have a `Class` or `Type` but no `KType`. Codecs that cannot do this throw. */
    fun decode(bytes: ByteArray, type: java.lang.reflect.Type): Any? = throw UnsupportedOperationException("This codec cannot decode a Java Type; use a KType")
    /** [type] is the handler's declared return type when known; null means "use the runtime class". */
    fun encode(value: Any, type: KType?): ByteArray
}

/** Every standard status code, with its reason phrase. `HttpStatus.NOT_FOUND.code == 404`. */
enum class HttpStatus(val code: Int, val reason: String) {
    CONTINUE(100, "Continue"), SWITCHING_PROTOCOLS(101, "Switching Protocols"),
    OK(200, "OK"), CREATED(201, "Created"), ACCEPTED(202, "Accepted"), NO_CONTENT(204, "No Content"),
    RESET_CONTENT(205, "Reset Content"), PARTIAL_CONTENT(206, "Partial Content"),
    MOVED_PERMANENTLY(301, "Moved Permanently"), FOUND(302, "Found"), SEE_OTHER(303, "See Other"),
    NOT_MODIFIED(304, "Not Modified"), TEMPORARY_REDIRECT(307, "Temporary Redirect"), PERMANENT_REDIRECT(308, "Permanent Redirect"),
    BAD_REQUEST(400, "Bad Request"), UNAUTHORIZED(401, "Unauthorized"), PAYMENT_REQUIRED(402, "Payment Required"),
    FORBIDDEN(403, "Forbidden"), NOT_FOUND(404, "Not Found"), METHOD_NOT_ALLOWED(405, "Method Not Allowed"),
    NOT_ACCEPTABLE(406, "Not Acceptable"), REQUEST_TIMEOUT(408, "Request Timeout"), CONFLICT(409, "Conflict"),
    GONE(410, "Gone"), PRECONDITION_FAILED(412, "Precondition Failed"), PAYLOAD_TOO_LARGE(413, "Payload Too Large"), UNSUPPORTED_MEDIA_TYPE(415, "Unsupported Media Type"),
    I_AM_A_TEAPOT(418, "I'm a teapot"), MISDIRECTED_REQUEST(421, "Misdirected Request"), UNPROCESSABLE_ENTITY(422, "Unprocessable Entity"), LOCKED(423, "Locked"), TOO_MANY_REQUESTS(429, "Too Many Requests"),
    INTERNAL_SERVER_ERROR(500, "Internal Server Error"), NOT_IMPLEMENTED(501, "Not Implemented"),
    BAD_GATEWAY(502, "Bad Gateway"), SERVICE_UNAVAILABLE(503, "Service Unavailable"), GATEWAY_TIMEOUT(504, "Gateway Timeout"),
    HTTP_VERSION_NOT_SUPPORTED(505, "HTTP Version Not Supported");

    companion object {
        fun fromCode(code: Int): HttpStatus? = entries.firstOrNull { it.code == code }
    }
}

fun reasonPhrase(status: Int): String = HttpStatus.fromCode(status)?.reason ?: "Error"

// ---- Exceptions: throw these from handlers; the framework turns them into HTTP responses ----

/**
 * [details] lets one error carry several messages; the response then has `"message": [...]`, as in NestJS
 * (used by validation: one entry per failed constraint).
 */
open class HttpException @JvmOverloads constructor(
    val status: Int,
    message: String,
    /** NestJS `description`: the `error` field of the response (the reason phrase by default). */
    val error: String = reasonPhrase(status),
    val details: List<String> = emptyList(),
    /** NestJS `errorCode`: a stable, machine-readable identifier clients can branch on. Serialized into the body. */
    val errorCode: String? = null,
    /** NestJS `cause`: kept for logging and never sent to the client. */
    cause: Throwable? = null,
    /** NestJS `new HttpException({ ... }, status)`: a whole JSON body to send instead of `{statusCode, message, error}`. */
    val body: Map<String, Any?>? = null,
) : RuntimeException(message, cause) {
    constructor(status: HttpStatus, message: String = status.reason) : this(status.code, message, status.reason)

    companion object {
        /** NestJS `throw new HttpException({ status: 403, error: 'x' }, 403, { cause })`: the body is the map, the status is [status]. */
        @JvmStatic @JvmOverloads
        fun withBody(body: Map<String, Any?>, status: Int, cause: Throwable? = null) = HttpException(status, body["message"]?.toString() ?: reasonPhrase(status), cause = cause, body = body)
    }
}

open class BadRequestException @JvmOverloads constructor(message: String = "Bad Request", errorCode: String? = null, cause: Throwable? = null, description: String? = null) : HttpException(HttpStatus.BAD_REQUEST.code, message, description ?: HttpStatus.BAD_REQUEST.reason, emptyList(), errorCode, cause)
open class UnauthorizedException @JvmOverloads constructor(message: String = "Unauthorized", errorCode: String? = null, cause: Throwable? = null, description: String? = null) : HttpException(HttpStatus.UNAUTHORIZED.code, message, description ?: HttpStatus.UNAUTHORIZED.reason, emptyList(), errorCode, cause)
open class ForbiddenException @JvmOverloads constructor(message: String = "Forbidden", errorCode: String? = null, cause: Throwable? = null, description: String? = null) : HttpException(HttpStatus.FORBIDDEN.code, message, description ?: HttpStatus.FORBIDDEN.reason, emptyList(), errorCode, cause)
open class NotFoundException @JvmOverloads constructor(message: String = "Not Found", errorCode: String? = null, cause: Throwable? = null, description: String? = null) : HttpException(HttpStatus.NOT_FOUND.code, message, description ?: HttpStatus.NOT_FOUND.reason, emptyList(), errorCode, cause)
open class MethodNotAllowedException @JvmOverloads constructor(message: String = "Method Not Allowed", errorCode: String? = null, cause: Throwable? = null, description: String? = null) : HttpException(HttpStatus.METHOD_NOT_ALLOWED.code, message, description ?: HttpStatus.METHOD_NOT_ALLOWED.reason, emptyList(), errorCode, cause)
open class ConflictException @JvmOverloads constructor(message: String = "Conflict", errorCode: String? = null, cause: Throwable? = null, description: String? = null) : HttpException(HttpStatus.CONFLICT.code, message, description ?: HttpStatus.CONFLICT.reason, emptyList(), errorCode, cause)
open class GoneException @JvmOverloads constructor(message: String = "Gone", errorCode: String? = null, cause: Throwable? = null, description: String? = null) : HttpException(HttpStatus.GONE.code, message, description ?: HttpStatus.GONE.reason, emptyList(), errorCode, cause)
open class PayloadTooLargeException @JvmOverloads constructor(message: String = "Payload Too Large", errorCode: String? = null, cause: Throwable? = null, description: String? = null) : HttpException(HttpStatus.PAYLOAD_TOO_LARGE.code, message, description ?: HttpStatus.PAYLOAD_TOO_LARGE.reason, emptyList(), errorCode, cause)
open class UnsupportedMediaTypeException @JvmOverloads constructor(message: String = "Unsupported Media Type", errorCode: String? = null, cause: Throwable? = null, description: String? = null) : HttpException(HttpStatus.UNSUPPORTED_MEDIA_TYPE.code, message, description ?: HttpStatus.UNSUPPORTED_MEDIA_TYPE.reason, emptyList(), errorCode, cause)
open class UnprocessableEntityException @JvmOverloads constructor(message: String = "Unprocessable Entity", errorCode: String? = null, cause: Throwable? = null, description: String? = null) : HttpException(HttpStatus.UNPROCESSABLE_ENTITY.code, message, description ?: HttpStatus.UNPROCESSABLE_ENTITY.reason, emptyList(), errorCode, cause)
open class TooManyRequestsException @JvmOverloads constructor(message: String = "Too Many Requests", errorCode: String? = null, cause: Throwable? = null, description: String? = null) : HttpException(HttpStatus.TOO_MANY_REQUESTS.code, message, description ?: HttpStatus.TOO_MANY_REQUESTS.reason, emptyList(), errorCode, cause)
open class InternalServerErrorException @JvmOverloads constructor(message: String = "Internal Server Error", errorCode: String? = null, cause: Throwable? = null, description: String? = null) : HttpException(HttpStatus.INTERNAL_SERVER_ERROR.code, message, description ?: HttpStatus.INTERNAL_SERVER_ERROR.reason, emptyList(), errorCode, cause)
open class ServiceUnavailableException @JvmOverloads constructor(message: String = "Service Unavailable", errorCode: String? = null, cause: Throwable? = null, description: String? = null) : HttpException(HttpStatus.SERVICE_UNAVAILABLE.code, message, description ?: HttpStatus.SERVICE_UNAVAILABLE.reason, emptyList(), errorCode, cause)
open class NotAcceptableException @JvmOverloads constructor(message: String = "Not Acceptable", errorCode: String? = null, cause: Throwable? = null, description: String? = null) : HttpException(HttpStatus.NOT_ACCEPTABLE.code, message, description ?: HttpStatus.NOT_ACCEPTABLE.reason, emptyList(), errorCode, cause)
open class RequestTimeoutException @JvmOverloads constructor(message: String = "Request Timeout", errorCode: String? = null, cause: Throwable? = null, description: String? = null) : HttpException(HttpStatus.REQUEST_TIMEOUT.code, message, description ?: HttpStatus.REQUEST_TIMEOUT.reason, emptyList(), errorCode, cause)
open class PreconditionFailedException @JvmOverloads constructor(message: String = "Precondition Failed", errorCode: String? = null, cause: Throwable? = null, description: String? = null) : HttpException(HttpStatus.PRECONDITION_FAILED.code, message, description ?: HttpStatus.PRECONDITION_FAILED.reason, emptyList(), errorCode, cause)
open class ImATeapotException @JvmOverloads constructor(message: String = "I'm a teapot", errorCode: String? = null, cause: Throwable? = null, description: String? = null) : HttpException(HttpStatus.I_AM_A_TEAPOT.code, message, description ?: HttpStatus.I_AM_A_TEAPOT.reason, emptyList(), errorCode, cause)
open class MisdirectedException @JvmOverloads constructor(message: String = "Misdirected Request", errorCode: String? = null, cause: Throwable? = null, description: String? = null) : HttpException(HttpStatus.MISDIRECTED_REQUEST.code, message, description ?: HttpStatus.MISDIRECTED_REQUEST.reason, emptyList(), errorCode, cause)
open class NotImplementedException @JvmOverloads constructor(message: String = "Not Implemented", errorCode: String? = null, cause: Throwable? = null, description: String? = null) : HttpException(HttpStatus.NOT_IMPLEMENTED.code, message, description ?: HttpStatus.NOT_IMPLEMENTED.reason, emptyList(), errorCode, cause)
open class BadGatewayException @JvmOverloads constructor(message: String = "Bad Gateway", errorCode: String? = null, cause: Throwable? = null, description: String? = null) : HttpException(HttpStatus.BAD_GATEWAY.code, message, description ?: HttpStatus.BAD_GATEWAY.reason, emptyList(), errorCode, cause)
open class GatewayTimeoutException @JvmOverloads constructor(message: String = "Gateway Timeout", errorCode: String? = null, cause: Throwable? = null, description: String? = null) : HttpException(HttpStatus.GATEWAY_TIMEOUT.code, message, description ?: HttpStatus.GATEWAY_TIMEOUT.reason, emptyList(), errorCode, cause)
open class HttpVersionNotSupportedException @JvmOverloads constructor(message: String = "HTTP Version Not Supported", errorCode: String? = null, cause: Throwable? = null, description: String? = null) : HttpException(HttpStatus.HTTP_VERSION_NOT_SUPPORTED.code, message, description ?: HttpStatus.HTTP_VERSION_NOT_SUPPORTED.reason, emptyList(), errorCode, cause)
