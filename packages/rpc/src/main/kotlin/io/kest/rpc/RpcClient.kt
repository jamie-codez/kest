package io.kest.rpc

import io.kest.core.Json
import io.kest.http.Codec
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import kotlin.reflect.KType
import kotlin.reflect.typeOf

/** A procedure that failed: its tRPC-style [code] (`NOT_FOUND`, `FORBIDDEN`, ...), the HTTP [httpStatus], and the [procedure] named. */
class RpcError(val code: String, val httpStatus: Int, val procedure: String, message: String) : RuntimeException(message)

/**
 * A Kotlin client for [useRpc] procedures: `RpcClient("http://localhost:8080", { app.get(Codec::class) })`, then
 * `client.query<User>("user.byId", ById("1"))` or `client.mutate<User>("user.create", NewUser("Ann"))`. Errors come back as [RpcError].
 * Headers in [headers] are sent with every call, like a bearer token.
 */
class RpcClient(baseUrl: String, path: String = "/trpc", private val codec: () -> Codec) {
    private val base = baseUrl.trimEnd('/') + "/" + path.trim('/')
    private val http = HttpClient.newHttpClient()
    val headers = LinkedHashMap<String, String>()

    inline fun <reified O> query(procedure: String, input: Any? = null): O = call("GET", procedure, input, typeOf<O>()) as O
    inline fun <reified O> mutate(procedure: String, input: Any? = null): O = call("POST", procedure, input, typeOf<O>()) as O

    /** The call with the types given at run time: the Java form of [query] and [mutate], and the one the inline forms use. */
    fun call(method: String, procedure: String, input: Any?, output: KType): Any? {
        val c = codec()
        val json = if (input == null) "null" else String(c.encode(input, null))
        val request = if (method == "GET") {
            val q = if (input == null) "" else "?input=" + URLEncoder.encode(json, StandardCharsets.UTF_8)
            HttpRequest.newBuilder(URI("$base/$procedure$q")).GET()
        } else {
            HttpRequest.newBuilder(URI("$base/$procedure")).header("content-type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json))
        }
        headers.forEach { (k, v) -> request.header(k, v) }
        val res = http.send(request.build(), HttpResponse.BodyHandlers.ofString())
        val body = Json.parseObject(res.body().ifBlank { "{}" })
        body["error"]?.let { e ->
            val error = e as Map<*, *>
            val data = error["data"] as? Map<*, *>
            throw RpcError(data?.get("code")?.toString() ?: "INTERNAL_SERVER_ERROR", (data?.get("httpStatus") as? Number)?.toInt() ?: res.statusCode(), procedure, error["message"]?.toString() ?: "Error")
        }
        val data = (body["result"] as? Map<*, *>)?.get("data")
        if (output.classifier == Unit::class || data == null) return Unit.takeIf { output.classifier == Unit::class }
        return c.decode(Json.stringify(data).toByteArray(), output)
    }
}
