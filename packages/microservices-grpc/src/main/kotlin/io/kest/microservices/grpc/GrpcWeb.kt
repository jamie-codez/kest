package io.kest.microservices.grpc

import io.grpc.Context
import io.grpc.Deadline
import io.grpc.Status
import io.grpc.StatusRuntimeException
import io.kest.core.Container
import io.kest.core.Logger
import io.kest.core.methodsWith
import io.kest.http.Codec
import io.kest.http.HandlerPipeline
import io.kest.http.HttpConfig
import io.kest.http.HttpContext
import io.kest.http.HttpException
import io.kest.http.HttpMethod
import io.kest.http.HttpResponse
import io.kest.http.PipelineConfig
import java.io.File
import java.nio.ByteBuffer
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.reflect.KClass

/**
 * Options of [useGrpc]. Give a [schema] to serve a `.proto` you wrote, or none to serve the `@GrpcMethod` handlers under a `.proto` generated from them.
 */
class GrpcWebOptions {
    /** The services to serve. Null (the default) generates the `.proto` from the `@GrpcMethod` handlers, code-first, the way GraphQL generates its SDL. */
    var schema: ProtoSchema? = null
    /** With no [schema], generate from only these classes. Empty (the default) means every `@GrpcMethod` handler. */
    var resolvers: List<KClass<*>> = emptyList()
    /** The `package` of a generated `.proto`, such as `"demo"`. */
    var packageName: String = ""
    /** With no [schema], write the generated `.proto` to this file when the app starts, so it can be reviewed and committed. Empty (the default) writes nothing. */
    var autoProtoFile: String = ""
    /** Serve the `.proto` text on `GET` of this path, for clients that generate their stubs. Empty (the default) serves nothing. */
    var protoPath: String = ""
    /** Apply the application's global guards to the gRPC-Web routes. Off by default, as for GraphQL: guard the handlers, or set this. */
    var applyGlobalGuards: Boolean = false
    /** Pipes, filters and interceptors of the handlers, as the [grpc] server takes them. */
    var pipeline: PipelineConfig.() -> Unit = {}
}

/**
 * Serves gRPC on the HTTP port, next to REST and GraphQL, for browsers and other gRPC-Web clients: `container.http(adapter) { useGrpc { } }`.
 *
 * Each rpc becomes `POST /<package>.<Service>/<Method>` and speaks the gRPC-Web protocol: the body is the gRPC message framing, and the reply ends
 * with a trailer frame that carries `grpc-status` and `grpc-message`. Both `application/grpc-web+proto` and `application/grpc-web-text` (base64) work.
 * Handlers, guards, pipes and the `@GrpcMethod` conventions are the same as on the native server; `grpc-timeout` sets the caller's deadline.
 *
 * Streams are buffered: a client stream is read in full before its handler runs, and a server stream is written when the handler returns.
 * Native gRPC clients (HTTP/2 trailers) use the port of [grpc]; this route answers them with 415.
 */
fun HttpConfig.useGrpc(configure: GrpcWebOptions.() -> Unit = {}) {
    val o = GrpcWebOptions().apply(configure)
    val app: Container = container
    val proto = if (o.schema == null) ProtoGenerator.generate(app, o.resolvers, o.packageName) else null
    if (proto != null && o.autoProtoFile.isNotBlank()) File(o.autoProtoFile).also { it.absoluteFile.parentFile?.mkdirs() }.writeText(proto)
    val schema = o.schema ?: ProtoSchema.parse(proto!!)
    val codec = app.get(Codec::class)
    val calls = GrpcCalls(codec, HandlerPipeline(app, PipelineConfig().apply(o.pipeline)))
    val bound = app.methodsWith<GrpcMethod>()
    val log = Logger("gRPC-Web")

    for (service in schema.services()) {
        val serviceName = service.type.toString()
        for (rpc in service.rpcs) {
            val b = bound.firstOrNull { h ->
                val s = grpcServiceName(h)
                (s == service.name || s == serviceName) && grpcRpcName(h) == rpc.name
            } ?: run { log.warn("No @GrpcMethod handler for $serviceName/${rpc.name}"); null } ?: continue
            val path = "/$serviceName/${rpc.name}"
            mount(HttpMethod.POST, path, o.applyGlobalGuards) { ctx -> serveGrpcWeb(ctx, b, rpc, path, schema, calls, log) }
        }
    }
    if (o.protoPath.isNotBlank()) {
        val text = proto ?: schema.schema.protoFiles.joinToString("\n") { it.toSchema() }
        mount(HttpMethod.GET, o.protoPath, false) { HttpResponse(200, mapOf("content-type" to "text/plain; charset=utf-8"), text.toByteArray()) }
    }
}

/** One gRPC-Web call: decodes the frames, runs the handler inside the caller's deadline, and frames the reply with its trailer. */
private fun serveGrpcWeb(ctx: HttpContext, b: io.kest.core.BoundMethod<GrpcMethod>, rpc: com.squareup.wire.schema.Rpc, path: String, schema: ProtoSchema, calls: GrpcCalls, log: Logger): HttpResponse {
    val contentType = (ctx.request.header("content-type") ?: "").lowercase()
    if (!contentType.startsWith("application/grpc-web")) {
        return HttpResponse(415, mapOf("content-type" to "text/plain; charset=utf-8"),
            "Use gRPC-Web (application/grpc-web+proto or application/grpc-web-text). Native gRPC clients call the gRPC port.".toByteArray())
    }
    val text = contentType.startsWith("application/grpc-web-text")
    val replyType = if (text) "application/grpc-web-text+proto" else "application/grpc-web+proto"
    val frames = ArrayList<ByteArray>()
    val out = java.io.ByteArrayOutputStream()
    try {
        val raw = if (text) decodeBase64(ctx.request.body) else ctx.request.body
        frames += readGrpcWebFrames(raw)
        val messages = frames.map { schema.decode(rpc.requestType!!, it) }
        val context = deadlineContext(ctx.request.header("grpc-timeout"))
        val headers = ctx.request.headers.entries.associate { it.key.lowercase() to it.value.joinToString(",") }
        val inbound = Inbound(headers, context.first)
        try {
            val result = context.first.call {
                if (!rpc.requestStreaming) {
                    val request = messages.firstOrNull() ?: emptyMap()
                    calls.call(b, path, null, request, inbound)
                } else {
                    val inbox = calls.Inbox()
                    messages.forEach { inbox.observer.onNext(it) }
                    inbox.observer.onCompleted()
                    calls.call(b, path, inbox, null, inbound)
                }
            }
            val replies = if (rpc.responseStreaming) calls.stream(result) else listOf(result).iterator()
            while (replies.hasNext()) {
                val item = replies.next()
                out.write(grpcWebFrame(0, schema.encode(rpc.responseType!!, calls.toMap(item))))
            }
        } finally {
            context.second?.cancel(null)
        }
        out.write(grpcWebFrame(TRAILER, trailer(Status.OK)))
    } catch (e: Throwable) {
        if (e !is HttpException && e !is StatusRuntimeException) log.error("$path failed: ${e.message}", e)
        out.write(grpcWebFrame(TRAILER, trailer(statusFor(e))))
    }
    val body = out.toByteArray()
    return HttpResponse(200, mapOf("content-type" to replyType), if (text) Base64.getEncoder().encode(body) else body)
}

/** The frame flag that marks the trailer (gRPC-Web): its payload is the `name: value` lines of the trailing metadata. */
private const val TRAILER = 0x80

/** Frames a message: a flag byte, the 4-byte big-endian length, then the payload. */
fun grpcWebFrame(flag: Int, payload: ByteArray): ByteArray =
    ByteBuffer.allocate(5 + payload.size).put(flag.toByte()).putInt(payload.size).put(payload).array()

/** The messages of a request body. A request carries data frames only: anything else, or a frame cut short, is INVALID_ARGUMENT. */
fun readGrpcWebFrames(body: ByteArray): List<ByteArray> {
    val out = ArrayList<ByteArray>()
    var i = 0
    while (i < body.size) {
        if (body.size - i < 5) throw invalid("A gRPC frame is cut short")
        val flag = body[i].toInt() and 0xFF
        val length = ByteBuffer.wrap(body, i + 1, 4).int
        if (flag != 0) throw invalid("Unsupported gRPC frame flag $flag in the request")
        if (length < 0 || i + 5 + length > body.size) throw invalid("A gRPC message is cut short")
        out += body.copyOfRange(i + 5, i + 5 + length)
        i += 5 + length
    }
    return out
}

private fun invalid(message: String): StatusRuntimeException = Status.INVALID_ARGUMENT.withDescription(message).asRuntimeException()

private fun decodeBase64(body: ByteArray): ByteArray = try { Base64.getMimeDecoder().decode(body) } catch (e: IllegalArgumentException) { throw invalid("The grpc-web-text body is not base64") }

/** The trailer payload: `grpc-status`, and `grpc-message` percent-encoded as the gRPC-Web protocol asks (only printable ASCII goes through as is). */
internal fun trailer(status: Status): ByteArray {
    val message = status.description?.let { d ->
        d.toByteArray(Charsets.UTF_8).joinToString("") { b -> val c = b.toInt() and 0xFF; if (c in 0x20..0x7E && c != '%'.code) c.toChar().toString() else "%%%02X".format(c) }
    }
    return buildString {
        append("grpc-status: ").append(status.code.value()).append("\r\n")
        if (!message.isNullOrEmpty()) append("grpc-message: ").append(message).append("\r\n")
    }.toByteArray(Charsets.US_ASCII)
}

/**
 * The call's context with its `grpc-timeout` deadline, if it sent one, as a pair: the context to run the handler in, and the cancellable one to cancel
 * once the reply is written (null when there was no deadline).
 */
private fun deadlineContext(header: String?): Pair<Context, Context.CancellableContext?> {
    val nanos = header?.let { parseTimeout(it) } ?: return Context.ROOT to null
    val cancellable = Context.ROOT.withDeadline(Deadline.after(nanos, TimeUnit.NANOSECONDS), DEADLINES)
    return cancellable to cancellable
}

/** `grpc-timeout` is up to 8 digits and a unit: H, M, S, m (milliseconds), u (microseconds) or n (nanoseconds). */
internal fun parseTimeout(header: String): Long? {
    val m = Regex("""(\d{1,8})([HMSmun])""").matchEntire(header.trim()) ?: return null
    val value = m.groupValues[1].toLong()
    val unitNanos = when (m.groupValues[2]) { "H" -> 3_600_000_000_000L; "M" -> 60_000_000_000L; "S" -> 1_000_000_000L; "m" -> 1_000_000L; "u" -> 1_000L; else -> 1L }
    return value * unitNanos
}

private val DEADLINES by lazy { Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "kest-grpc-deadlines").apply { isDaemon = true } } }
