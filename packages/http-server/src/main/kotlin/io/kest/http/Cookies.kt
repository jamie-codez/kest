package io.kest.http

import java.time.Duration

/** A cookie to send. `ctx.setCookie(ResponseCookie("sid", token, httpOnly = true))` or add it to an [HttpResponse]. */
class ResponseCookie @JvmOverloads constructor(
    val name: String,
    val value: String,
    val maxAge: Duration? = null,
    val path: String = "/",
    val domain: String? = null,
    val secure: Boolean = false,
    val httpOnly: Boolean = true,
    val sameSite: String? = "Lax",
) {
    fun toHeader(): String = buildString {
        append(name).append('=').append(java.net.URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20"))
        maxAge?.let { append("; Max-Age=").append(it.seconds) }
        append("; Path=").append(path)
        domain?.let { append("; Domain=").append(it) }
        if (secure) append("; Secure")
        if (httpOnly) append("; HttpOnly")
        sameSite?.let { append("; SameSite=").append(it) }
    }

    companion object {
        /** A cookie that makes the browser delete [name]. */
        @JvmStatic fun expire(name: String, path: String = "/") = ResponseCookie(name, "", Duration.ZERO, path)
    }
}

/** Cookies sent by the client. */
fun HttpRequest.cookies(): Map<String, String> {
    val raw = header("cookie") ?: return emptyMap()
    val out = LinkedHashMap<String, String>()
    for (part in raw.split(';')) {
        val i = part.indexOf('=')
        if (i <= 0) continue
        out.putIfAbsent(part.substring(0, i).trim(), runCatching { java.net.URLDecoder.decode(part.substring(i + 1).trim(), Charsets.UTF_8) }.getOrDefault(part.substring(i + 1).trim()))
    }
    return out
}

fun HttpRequest.cookie(name: String): String? = cookies()[name]
