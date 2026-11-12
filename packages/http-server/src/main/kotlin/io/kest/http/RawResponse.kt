package io.kest.http

/**
 * The response object a handler receives with `@Response res: RawResponse` (NestJS `@Res()`).
 * Call one of [send], [json], [stream], [redirect] or [end] to finish the response; until then it is only being prepared.
 * With `@Response(passthrough = true)` nothing needs to be sent: set the status, headers and cookies and return a value as usual.
 */
class RawResponse internal constructor(private val ctx: HttpContext, internal val passthrough: Boolean) {
    private var built: HttpResponse? = null
    private var code: Int? = null

    /** True once the handler has written the response. */
    val sent: Boolean get() = built != null

    fun status(code: Int): RawResponse { this.code = code; ctx.status(code); return this }
    fun header(name: String, value: String): RawResponse { ctx.setHeader(name, value); return this }
    fun cookie(cookie: ResponseCookie): RawResponse { ctx.setCookie(cookie); return this }
    fun type(contentType: String): RawResponse = header("content-type", contentType)

    private fun finish(status: Int?, body: ByteArray, contentType: String?): RawResponse {
        check(built == null) { "The response was already sent" }
        built = HttpResponse(status ?: code ?: 200, if (contentType != null) mapOf("content-type" to contentType) else emptyMap(), body)
        return this
    }

    fun send(text: String): RawResponse = finish(null, text.toByteArray(), "text/plain; charset=utf-8")
    fun send(bytes: ByteArray, contentType: String = "application/octet-stream"): RawResponse = finish(null, bytes, contentType)
    /** Serialises [body] with the application's codec (JSON by default). */
    fun json(body: Any?): RawResponse =
        if (body == null) finish(null, "null".toByteArray(), ctx.codec.contentType) else finish(null, ctx.codec.encode(body, null), ctx.codec.contentType)
    fun end(): RawResponse = finish(null, ByteArray(0), null)
    fun redirect(url: String, status: Int = 302): RawResponse { check(built == null) { "The response was already sent" }; built = HttpResponse(status, mapOf("location" to url)); return this }
    /** Writes the body incrementally: SSE, large files. */
    fun stream(s: ResponseStream): RawResponse {
        check(built == null) { "The response was already sent" }
        built = HttpResponse(code ?: 200, mapOf("content-type" to s.contentType) + s.headers, stream = s); return this
    }

    internal fun response(): HttpResponse? = built
}
