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
open class HttpException(
    val status: Int,
    message: String,
    val error: String = reasonPhrase(status),
    val details: List<String> = emptyList(),
) : RuntimeException(message) {
    constructor(status: HttpStatus, message: String = status.reason) : this(status.code, message, status.reason)
}

open class BadRequestException(message: String = "Bad Request") : HttpException(HttpStatus.BAD_REQUEST, message)
open class UnauthorizedException(message: String = "Unauthorized") : HttpException(HttpStatus.UNAUTHORIZED, message)
open class ForbiddenException(message: String = "Forbidden") : HttpException(HttpStatus.FORBIDDEN, message)
open class NotFoundException(message: String = "Not Found") : HttpException(HttpStatus.NOT_FOUND, message)
open class MethodNotAllowedException(message: String = "Method Not Allowed") : HttpException(HttpStatus.METHOD_NOT_ALLOWED, message)
open class ConflictException(message: String = "Conflict") : HttpException(HttpStatus.CONFLICT, message)
open class GoneException(message: String = "Gone") : HttpException(HttpStatus.GONE, message)
open class PayloadTooLargeException(message: String = "Payload Too Large") : HttpException(HttpStatus.PAYLOAD_TOO_LARGE, message)
open class UnsupportedMediaTypeException(message: String = "Unsupported Media Type") : HttpException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, message)
open class UnprocessableEntityException(message: String = "Unprocessable Entity") : HttpException(HttpStatus.UNPROCESSABLE_ENTITY, message)
open class TooManyRequestsException(message: String = "Too Many Requests") : HttpException(HttpStatus.TOO_MANY_REQUESTS, message)
open class InternalServerErrorException(message: String = "Internal Server Error") : HttpException(HttpStatus.INTERNAL_SERVER_ERROR, message)
open class ServiceUnavailableException(message: String = "Service Unavailable") : HttpException(HttpStatus.SERVICE_UNAVAILABLE, message)
open class NotAcceptableException(message: String = "Not Acceptable") : HttpException(HttpStatus.NOT_ACCEPTABLE, message)
open class RequestTimeoutException(message: String = "Request Timeout") : HttpException(HttpStatus.REQUEST_TIMEOUT, message)
open class PreconditionFailedException(message: String = "Precondition Failed") : HttpException(HttpStatus.PRECONDITION_FAILED, message)
open class ImATeapotException(message: String = "I'm a teapot") : HttpException(HttpStatus.I_AM_A_TEAPOT, message)
open class MisdirectedException(message: String = "Misdirected Request") : HttpException(HttpStatus.MISDIRECTED_REQUEST, message)
open class NotImplementedException(message: String = "Not Implemented") : HttpException(HttpStatus.NOT_IMPLEMENTED, message)
open class BadGatewayException(message: String = "Bad Gateway") : HttpException(HttpStatus.BAD_GATEWAY, message)
open class GatewayTimeoutException(message: String = "Gateway Timeout") : HttpException(HttpStatus.GATEWAY_TIMEOUT, message)
open class HttpVersionNotSupportedException(message: String = "HTTP Version Not Supported") : HttpException(HttpStatus.HTTP_VERSION_NOT_SUPPORTED, message)
