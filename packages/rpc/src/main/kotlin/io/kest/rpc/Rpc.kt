package io.kest.rpc

import io.kest.core.BoundMethod
import io.kest.core.Container
import io.kest.core.Discoverable
import io.kest.core.Injectable
import io.kest.core.Json
import io.kest.core.Logger
import io.kest.core.methodsWith
import io.kest.http.BadRequestException
import io.kest.http.Codec
import io.kest.http.HandlerPipeline
import io.kest.http.HttpConfig
import io.kest.http.HttpContext
import io.kest.http.HttpException
import io.kest.http.HttpMethod
import io.kest.http.HttpResponse
import io.kest.http.ParamKind
import io.kest.http.PipelineConfig
import java.io.File
import kotlin.reflect.KClass
import kotlin.reflect.full.findAnnotation

/**
 * A class of procedures, the way a `@Controller` groups routes: `@Router("user") class UserRouter` serves `user.byId`. Without a name the router is the
 * class name without `Router`, `Controller` or `Service`, lower-cased at the start (`UserRouter` is `user`).
 * [version] puts the version in front of the name, so two versions of one router can be served side by side: `@Router("user", "v1")` serves `v1.user.byId`.
 * It is a stereotype of `@Injectable`, so it is listed in a module's `providers`, like the gRPC [io.kest.microservices.grpc.GrpcRouter].
 */
@Injectable
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class Router(val value: String = "", val version: String = "")

/**
 * A query procedure: a GET. Its first parameter is the input, read from the `input` query parameter; its return value is the output. Guards, pipes and
 * filters run as on HTTP routes. The name defaults to the method name: `@Query fun byId(input: UserId): User?` in `@Router("user")` is `user.byId`.
 * [value] gives another name.
 */
@Discoverable
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Query(val value: String = "")

/**
 * A mutation procedure: a POST, with the input as the JSON body. The same rules as [Query] for the input, the output and the name.
 */
@Discoverable
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Mutation(val value: String = "")

class RpcOptions {
    /** Where the procedures are served: `/trpc` (the default) gives `/trpc/user.byId`. The same path a tRPC client expects. */
    var path: String = "/trpc"
    /** Apply the application's global guards to the procedures. Off by default, as for GraphQL: guard the procedures, or set this. */
    var applyGlobalGuards: Boolean = false
    /** Serve only the procedures of these router classes. Empty (the default) serves every `@Query` and `@Mutation` method. */
    var routers: List<KClass<*>> = emptyList()
    /** Pipes, filters and interceptors of the procedures, as the gRPC server takes them. */
    var pipeline: PipelineConfig.() -> Unit = {}
    /** Write the TypeScript types of the procedures to this file when the app starts (see [RpcTypes]). Empty (the default) writes nothing. */
    var typescriptFile: String = ""
}

/** The procedure's full name: its router's path, a dot, then the procedure's name. */
fun procedureName(h: BoundMethod<*>): String {
    val method = when (val a = h.annotation) { is Query -> a.value; is Mutation -> a.value; else -> "" }
    return "${routerName(h.owner)}.${method.ifEmpty { h.method.name }}"
}

/**
 * The path of a router class: its [Router] name (else the class name without its suffix, with the first letter lower-cased), with its version in front if it has one.
 */
fun routerName(owner: KClass<*>): String {
    val r = owner.findAnnotation<Router>()
    val base = r?.value?.ifEmpty { null } ?: (owner.simpleName ?: "").removeSuffix("Router").removeSuffix("Controller").removeSuffix("Service").replaceFirstChar { it.lowercase() }
    return if (r == null || r.version.isEmpty()) base else "${r.version}.$base"
}

/** The procedures of [container] by full name, from [routers] (empty means all). A name served twice is refused at startup. */
fun procedures(container: Container, routers: Collection<KClass<*>> = emptyList()): Map<String, BoundMethod<*>> {
    val out = LinkedHashMap<String, BoundMethod<*>>()
    val all = container.methodsWith<Query>() + container.methodsWith<Mutation>()
    for (h in all.filter { routers.isEmpty() || it.owner in routers }) {
        val name = procedureName(h)
        require(out.put(name, h) == null) { "Two procedures are named $name: a @Query and a @Mutation of one router, or two routers, have the same name" }
        require(h.method.params.size <= 1) { "$name takes ${h.method.params.size} parameters: a procedure has one input, its first parameter" }
    }
    return out
}

/**
 * Serves tRPC-style procedures over HTTP: `container.http(adapter) { useRpc { } }`. The JSON is the tRPC wire format, so a client built for tRPC
 * can call them: `GET <path>/user.byId?input={"id":"1"}` for a query, `POST <path>/user.create` with the input as the JSON body for a mutation,
 * and `?batch=1` with `user.byId,user.list` to answer several at once. Replies are `{"result":{"data":...}}`, errors `{"error":{"message":...,"code":...,"data":{"code":"NOT_FOUND","httpStatus":404,...}}}`.
 *
 * A procedure's input and output are the Kotlin types themselves, decoded and encoded by the application's codec, so the same class is the
 * contract on the server and, through [RpcTypes], the type a TypeScript client compiles against.
 */
fun HttpConfig.useRpc(configure: RpcOptions.() -> Unit = {}) {
    val o = RpcOptions().apply(configure)
    val app: Container = container
    val procs = procedures(app, o.routers)
    require(procs.isNotEmpty()) { "No @Query or @Mutation methods to serve" }
    if (o.typescriptFile.isNotBlank()) RpcTypes.writeTo(File(o.typescriptFile), app, o.routers)
    val rpc = Rpc(procs, app.get(Codec::class), HandlerPipeline(app, PipelineConfig().apply(o.pipeline)), Logger("RPC"))
    val route = "/" + o.path.trim('/') + "/{procedures}"
    mount(HttpMethod.GET, route, o.applyGlobalGuards) { ctx -> rpc.serve(ctx) }
    mount(HttpMethod.POST, route, o.applyGlobalGuards) { ctx -> rpc.serve(ctx) }
}

/** The wire protocol: parse the request into one or more calls, run each, and frame the replies the way tRPC's HTTP link reads them. */
private class Rpc(
    private val procs: Map<String, BoundMethod<*>>,
    private val codec: Codec,
    private val pipeline: HandlerPipeline,
    private val log: Logger,
) {
    suspend fun serve(ctx: HttpContext): HttpResponse {
        val names = (ctx.pathParams["procedures"] ?: "").split(',').filter { it.isNotBlank() }
        if (names.isEmpty()) return fail(400, "BAD_REQUEST", "No procedure named in the path", "")
        val batch = ctx.request.query["batch"]?.firstOrNull() == "1"
        if (!batch && names.size > 1) return fail(400, "BAD_REQUEST", "Several procedures need ?batch=1", names.joinToString(","))
        val raw: Any? = try {
            if (ctx.request.method == HttpMethod.GET) ctx.request.query["input"]?.firstOrNull()?.let { Json.parse(it) }
            else ctx.request.body.takeIf { it.isNotEmpty() }?.let { Json.parse(String(it)) }
        } catch (e: Exception) { return fail(400, "BAD_REQUEST", "The input must be JSON", names.first()) }

        val replies = names.mapIndexed { i, name ->
            val input = if (batch) (raw as? Map<*, *>)?.get(i.toString()) else raw
            run(ctx, name, input)
        }
        if (!batch) return HttpResponse(replies.single().first, JSON, replies.single().second.toByteArray())
        val status = replies.firstOrNull { it.first != 200 }?.first ?: 200
        return HttpResponse(status, JSON, replies.joinToString(",", "[", "]") { it.second }.toByteArray())
    }

    private suspend fun run(ctx: HttpContext, name: String, input: Any?): Pair<Int, String> {
        val b = procs[name] ?: return error(404, "NOT_FOUND", "No procedure named $name", name)
        val mutation = b.annotation is Mutation
        if (mutation != (ctx.request.method == HttpMethod.POST)) {
            return error(405, "METHOD_NOT_SUPPORTED", "$name is a ${if (mutation) "mutation (POST)" else "query (GET)"}", name)
        }
        return try {
            val result = pipeline.run(b, ctx.request, codec) { c ->
                val p = b.method.params.firstOrNull()
                if (p == null) b.invoke()
                else {
                    val value = try { codec.decode(Json.stringify(input).toByteArray(), p.type) } catch (e: Exception) { throw BadRequestException("The input of $name does not match its type: ${e.message}") }
                    b.invoke(c.piped(value, ParamKind.BODY, p.name, p.type) ?: value)
                }
            }
            200 to """{"result":{"data":${if (result == null || result == Unit) "null" else String(codec.encode(result, null))}}}"""
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Throwable) {
            val (status, code) = if (e is HttpException) e.status to codeFor(e.status) else 500 to "INTERNAL_SERVER_ERROR"
            if (e !is HttpException) log.error("$name failed: ${e.message}", e)
            error(status, code, if (e is HttpException) e.message ?: "Error" else "Internal server error", name)
        }
    }

    private fun error(status: Int, code: String, message: String, path: String): Pair<Int, String> {
        val body = linkedMapOf<String, Any?>("error" to linkedMapOf("message" to message, "code" to tRpcCode(code), "data" to linkedMapOf("code" to code, "httpStatus" to status, "path" to path)))
        return status to Json.stringify(body)
    }

    private fun fail(status: Int, code: String, message: String, path: String): HttpResponse {
        val (s, body) = error(status, code, message, path)
        return HttpResponse(s, JSON, body.toByteArray())
    }

    companion object {
        private val JSON = mapOf("content-type" to "application/json; charset=utf-8")

        /** The name tRPC gives an HTTP status: its clients branch on these. */
        internal fun codeFor(status: Int): String = when (status) {
            400 -> "BAD_REQUEST"; 401 -> "UNAUTHORIZED"; 403 -> "FORBIDDEN"; 404 -> "NOT_FOUND"; 405 -> "METHOD_NOT_SUPPORTED"; 408 -> "TIMEOUT"
            409 -> "CONFLICT"; 412 -> "PRECONDITION_FAILED"; 413 -> "PAYLOAD_TOO_LARGE"; 422 -> "UNPROCESSABLE_CONTENT"; 429 -> "TOO_MANY_REQUESTS"
            else -> "INTERNAL_SERVER_ERROR"
        }

        /** The JSON-RPC error code tRPC sends with each name. */
        internal fun tRpcCode(name: String): Int = when (name) {
            "BAD_REQUEST" -> -32600; "UNAUTHORIZED" -> -32001; "FORBIDDEN" -> -32003; "NOT_FOUND" -> -32004; "METHOD_NOT_SUPPORTED" -> -32005
            "TIMEOUT" -> -32008; "CONFLICT" -> -32009; "PRECONDITION_FAILED" -> -32012; "PAYLOAD_TOO_LARGE" -> -32013
            "UNPROCESSABLE_CONTENT" -> -32602; "TOO_MANY_REQUESTS" -> -32029; else -> -32603
        }
    }
}
