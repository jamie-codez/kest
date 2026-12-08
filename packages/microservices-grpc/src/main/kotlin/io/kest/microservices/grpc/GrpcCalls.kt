package io.kest.microservices.grpc

import io.kest.core.BoundMethod
import io.kest.core.Json
import io.kest.core.runSuspend
import io.kest.http.Codec
import io.kest.http.HandlerPipeline
import io.kest.http.HttpContext
import io.kest.http.HttpMethod
import io.kest.http.HttpRequest
import io.kest.http.ParamKind
import io.grpc.stub.StreamObserver
import java.util.concurrent.LinkedBlockingQueue
import kotlin.reflect.KType
import kotlin.reflect.typeOf

private val END = Any()

/**
 * How a gRPC call reaches its handler, shared by the native server ([grpc]) and the gRPC-Web routes ([useGrpc]): the parameters are bound
 * (request, [GrpcMetadata], [GrpcContext]), the handler runs through the pipeline (guards, interceptors, filters, pipes), and its result becomes
 * one message or a stream of them.
 */
internal class GrpcCalls(private val codec: Codec, private val pipeline: HandlerPipeline) {
    fun toMap(value: Any?): Map<String, Any?> = Json.parseObject(String(codec.encode(value ?: emptyMap<String, Any?>(), null)))
    fun fromMap(m: Map<String, Any?>, type: KType): Any? = codec.decode(Json.stringify(m).toByteArray(), type)

    /** Blocks the handler's thread until the next message of a request stream arrives. */
    inner class Inbox { val queue = LinkedBlockingQueue<Any>(); val observer = object : StreamObserver<Map<String, Any?>> {
        override fun onNext(v: Map<String, Any?>) { queue.put(v) }
        override fun onError(t: Throwable) { queue.put(t) }
        override fun onCompleted() { queue.put(END) } }
        fun iterator(elementType: KType, ctx: HttpContext?): Iterator<Any?> = object : Iterator<Any?> {
            private var next: Any? = null; private var done = false
            private fun fill() { if (next == null && !done) { when (val m = queue.take()) {
                END -> done = true
                is Throwable -> throw m
                else -> { @Suppress("UNCHECKED_CAST") val msg = m as Map<String, Any?>; next = fromMap(msg, elementType).let { v -> ctx?.piped(v, ParamKind.BODY, "message", elementType) ?: v } }
            } } }
            override fun hasNext(): Boolean { fill(); return next != null }
            override fun next(): Any? { fill(); return next.also { next = null } ?: throw NoSuchElementException() }
        }
    }

    fun call(b: BoundMethod<GrpcMethod>, path: String, inbox: Inbox?, unaryRequest: Map<String, Any?>?, caller: Inbound): Any? = runSuspend {
        val request = HttpRequest(HttpMethod.POST, path, headers = caller.headers.mapValues { listOf(it.value) })
        // a guard or filter reads the call through switchToRpc(): the request message as JSON, and the gRPC context (service, method, metadata)
        val (service, method) = path.trim('/').split('/', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        val grpcContext = GrpcContext(service, method, GrpcMetadata(caller.headers, caller.deadline))
        pipeline.run(b, request, codec, data = unaryRequest?.let { Json.stringify(it) }, transportContext = grpcContext) { ctx ->
            var used = false
            val args = Array<Any?>(b.method.params.size) { null }
            b.method.params.forEachIndexed { i, p ->
                args[i] = when {
                    p.type.classifier == GrpcMetadata::class -> GrpcMetadata(caller.headers, caller.deadline)
                    p.type.classifier == GrpcContext::class || p.annotations.any { it is io.kest.microservices.Ctx || it is io.kest.microservices.Context } -> grpcContext
                    used -> null
                    else -> { used = true
                        if (inbox == null) fromMap(unaryRequest ?: emptyMap(), p.type).let { ctx.piped(it, ParamKind.BODY, p.name, p.type) ?: it }
                        else {
                            val elem = p.type.arguments.firstOrNull()?.type ?: typeOf<Any>()
                            val it = inbox.iterator(elem, ctx)
                            when (p.type.classifier) {
                                Sequence::class -> it.asSequence().constrainOnce(); Iterable::class -> Iterable { it }; List::class -> it.asSequence().toList(); else -> it
                            }
                        } }
                }
            }
            b.invoke(*args)
        }
    }

    fun stream(result: Any?): Iterator<Any?> = when (result) {
        null -> emptyList<Any?>().iterator(); is Iterator<*> -> result; is Iterable<*> -> result.iterator(); is Sequence<*> -> result.iterator()
        is java.util.stream.Stream<*> -> result.iterator(); else -> listOf(result).iterator()
    }
}
