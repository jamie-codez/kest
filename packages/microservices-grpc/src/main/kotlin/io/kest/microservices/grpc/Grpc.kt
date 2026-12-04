package io.kest.microservices.grpc

import io.kest.core.Threads

import com.squareup.wire.schema.ProtoType
import com.squareup.wire.schema.Rpc
import io.grpc.CallOptions
import io.grpc.Channel
import io.grpc.ClientInterceptors
import io.grpc.Context
import io.grpc.Deadline
import io.grpc.Contexts
import io.grpc.ManagedChannel
import io.grpc.ManagedChannelBuilder
import io.grpc.Metadata
import io.grpc.MethodDescriptor
import io.grpc.Server
import io.grpc.ServerBuilder
import io.grpc.ServerCall
import io.grpc.ServerCallHandler
import io.grpc.ServerInterceptor
import io.grpc.ServerInterceptors
import io.grpc.ServerServiceDefinition
import io.grpc.ServiceDescriptor
import io.grpc.Status
import io.grpc.StatusRuntimeException
import io.grpc.health.v1.HealthCheckResponse
import io.grpc.protobuf.services.HealthStatusManager
import io.grpc.protobuf.services.ProtoReflectionService
import io.grpc.protobuf.services.ProtoReflectionServiceV1
import io.grpc.stub.ClientCalls
import io.grpc.stub.MetadataUtils
import io.grpc.stub.ServerCallStreamObserver
import io.grpc.stub.ServerCalls
import io.grpc.stub.StreamObserver
import io.kest.core.BoundMethod
import io.kest.core.Container
import io.kest.core.Discoverable
import io.kest.core.Json
import io.kest.core.Logger
import io.kest.core.methodsWith
import io.kest.core.runSuspend
import io.kest.http.Codec
import io.kest.http.HandlerPipeline
import io.kest.http.HttpContext
import io.kest.http.HttpException
import io.kest.http.HttpMethod
import io.kest.http.HttpRequest
import io.kest.http.ParamKind
import io.kest.http.PipelineConfig
import io.kest.microservices.RpcException
import java.io.InputStream
import java.lang.reflect.Proxy
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.reflect.KClass
import kotlin.reflect.KFunction
import kotlin.reflect.KType
import kotlin.reflect.full.memberFunctions
import kotlin.reflect.typeOf

/**
 * Serves one RPC of a service in a `.proto` file: `@GrpcMethod("Greeter", "SayHello") fun hello(req: HelloRequest): HelloReply`.
 * Both names may be left out: the service defaults to the class name without a trailing `Service` / `Controller` (`GreeterService` serves `Greeter`), the method to the capitalised function name. The first parameter is the request (a `Sequence`/`Iterable`/`Iterator`/`List`
 * of messages for client-streaming and bidirectional RPCs); return one message, or a `Sequence`/`Iterable`/`Iterator` of them for a response stream.
 * A [GrpcMetadata] parameter receives the call's headers.
 */
@Discoverable
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class GrpcMethod(val service: String = "", val method: String = "")

/**
 * The gRPC call metadata (headers), lower-cased names, and the caller's [deadline] when it set one. Guards see the same values as request headers.
 * Calls the handler makes to other services inherit the deadline: they never outlive the call that made them.
 */
class GrpcMetadata(val headers: Map<String, String>, val deadline: Deadline? = null) {
    /** The time left before the caller gives up, or null when it set no deadline. */
    fun remaining(): java.time.Duration? = deadline?.let { java.time.Duration.ofNanos(it.timeRemaining(TimeUnit.NANOSECONDS)) }
}

/**
 * The transport context of a gRPC call, for a `@Ctx` / `@Context` parameter (or a parameter of this type): the service and method
 * called, and the [metadata] of the call.
 */
class GrpcContext(val service: String, val method: String, val metadata: GrpcMetadata)

/**
 * A class that serves gRPC methods: the entry point of a gRPC service, as a controller is for HTTP. Its `@GrpcMethod` handlers are
 * served like any others; it is a stereotype of `@Injectable`, so it is listed in a module's `providers`.
 */
@io.kest.core.Injectable
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class Router

/** A running gRPC server. [health] answers the standard health checks: every served service starts SERVING. */
class RunningGrpc internal constructor(private val server: Server, val health: HealthStatusManager) : AutoCloseable {
    val port: Int get() = server.port
    override fun close() { health.enterTerminalState(); server.shutdown(); if (!server.awaitTermination(3, TimeUnit.SECONDS)) server.shutdownNow() }
}

/** What a handler gets from its call: the headers, and the gRPC context, which carries the caller's deadline into the thread that runs the handler. */
private class Inbound(val headers: Map<String, String>, val context: Context) { val deadline: Deadline? get() = context.deadline }

private class MapMarshaller(private val schema: ProtoSchema, private val type: ProtoType) : MethodDescriptor.Marshaller<Map<String, Any?>> {
    override fun stream(value: Map<String, Any?>): InputStream = schema.encode(type, value).inputStream()
    override fun parse(stream: InputStream): Map<String, Any?> = schema.decode(type, stream.readAllBytes())
}

private fun descriptor(schema: ProtoSchema, service: String, rpc: Rpc, schemaDescriptor: Any? = null): MethodDescriptor<Map<String, Any?>, Map<String, Any?>> {
    val type = when {
        rpc.requestStreaming && rpc.responseStreaming -> MethodDescriptor.MethodType.BIDI_STREAMING
        rpc.requestStreaming -> MethodDescriptor.MethodType.CLIENT_STREAMING
        rpc.responseStreaming -> MethodDescriptor.MethodType.SERVER_STREAMING
        else -> MethodDescriptor.MethodType.UNARY
    }
    return MethodDescriptor.newBuilder<Map<String, Any?>, Map<String, Any?>>().setType(type)
        .setFullMethodName(MethodDescriptor.generateFullMethodName(service, rpc.name))
        .setRequestMarshaller(MapMarshaller(schema, rpc.requestType!!)).setResponseMarshaller(MapMarshaller(schema, rpc.responseType!!))
        .setSchemaDescriptor(schemaDescriptor).build()
}

private fun statusFor(e: Throwable): Status = when (e) {
    is StatusRuntimeException -> e.status
    is HttpException -> when (e.status) {
        400, 422 -> Status.INVALID_ARGUMENT; 401 -> Status.UNAUTHENTICATED; 403 -> Status.PERMISSION_DENIED; 404 -> Status.NOT_FOUND
        408, 504 -> Status.DEADLINE_EXCEEDED; 409 -> Status.ALREADY_EXISTS; 429 -> Status.RESOURCE_EXHAUSTED; 501 -> Status.UNIMPLEMENTED; 503 -> Status.UNAVAILABLE
        else -> Status.INTERNAL
    }.withDescription(e.message)
    else -> Status.INTERNAL.withDescription("Internal server error")
}

private fun httpStatusFor(code: Status.Code): Int = when (code) {
    Status.Code.INVALID_ARGUMENT -> 400; Status.Code.UNAUTHENTICATED -> 401; Status.Code.PERMISSION_DENIED -> 403; Status.Code.NOT_FOUND -> 404
    Status.Code.DEADLINE_EXCEEDED -> 408; Status.Code.ALREADY_EXISTS, Status.Code.ABORTED -> 409; Status.Code.RESOURCE_EXHAUSTED -> 429
    Status.Code.UNIMPLEMENTED -> 501; Status.Code.UNAVAILABLE -> 503; else -> 500
}

private val METADATA: Context.Key<Metadata> = Context.key("kest-metadata")
private val END = Any()

/**
 * Starts a gRPC server for every `@GrpcMethod` handler whose service is in [schema], like NestJS `app.connectMicroservice({ transport: Transport.GRPC })`.
 * Handlers run on virtual threads (blocking is fine) inside the same guard / interceptor / filter / pipe pipeline as HTTP routes, with call metadata as headers.
 * Plain-text (no TLS) in this version.
 */
fun Container.grpc(port: Int, schema: ProtoSchema, tls: GrpcTls? = null, reflection: Boolean = false, configure: PipelineConfig.() -> Unit = {}): RunningGrpc {
    val codec = get(Codec::class)
    val pipeline = HandlerPipeline(this, PipelineConfig().apply(configure))
    val log = Logger("gRPC")
    val bound = methodsWith<GrpcMethod>()

    fun toMap(value: Any?): Map<String, Any?> = Json.parseObject(String(codec.encode(value ?: emptyMap<String, Any?>(), null)))
    fun fromMap(m: Map<String, Any?>, type: KType): Any? = codec.decode(Json.stringify(m).toByteArray(), type)

    fun headersOf(): Map<String, String> {
        val md = METADATA.get() ?: return emptyMap()
        return md.keys().filter { !it.endsWith("-bin") }.associate { it.lowercase() to md.get(Metadata.Key.of(it, Metadata.ASCII_STRING_MARSHALLER)).orEmpty() }
    }

    fun inbound(): Inbound = Inbound(headersOf(), Context.current())

    /** Runs a handler on a virtual thread that carries the call's gRPC context, so its deadline reaches the calls the handler makes. */
    fun inVirtual(caller: Inbound, block: () -> Unit) { Threads.start { caller.context.run { block() } } }

    /** Blocks the handler's thread until the next message of a request stream arrives. */
    class Inbox { val queue = LinkedBlockingQueue<Any>(); val observer = object : StreamObserver<Map<String, Any?>> {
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
        pipeline.run(b, request, codec) { ctx ->
            var used = false
            val args = Array<Any?>(b.method.params.size) { null }
            b.method.params.forEachIndexed { i, p ->
                args[i] = when {
                    p.type.classifier == GrpcMetadata::class -> GrpcMetadata(caller.headers, caller.deadline)
                    p.type.classifier == GrpcContext::class || p.annotations.any { it is io.kest.microservices.Ctx || it is io.kest.microservices.Context } -> {
                        val (service, method) = path.trim('/').split('/', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
                        GrpcContext(service, method, GrpcMetadata(caller.headers, caller.deadline))
                    }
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

    val interceptor = object : ServerInterceptor {
        override fun <Q, R> interceptCall(c: ServerCall<Q, R>, h: Metadata, next: ServerCallHandler<Q, R>): ServerCall.Listener<Q> =
            Contexts.interceptCall(Context.current().withValue(METADATA, h), c, h, next)
    }

    val builder: ServerBuilder<*> = if (tls == null) ServerBuilder.forPort(port) else io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder.forPort(port).sslContext(tls.serverContext())
    // health checks are always on; reflection is opt-in because it publishes the whole schema to anyone who can reach the port
    val health = HealthStatusManager()
    builder.addService(health.healthService)
    val descriptors = if (reflection) ProtoDescriptors(schema.schema) else null
    var served = 0
    for (service in schema.services()) {
        val serviceName = service.type.toString()
        val methods = ArrayList<Pair<MethodDescriptor<Map<String, Any?>, Map<String, Any?>>, ServerCallHandler<Map<String, Any?>, Map<String, Any?>>>>()
        val described = descriptors?.service(service)
        for (rpc in service.rpcs) {
            val b = bound.firstOrNull { h ->
                val s = grpcServiceName(h)
                (s == service.name || s == serviceName) && grpcRpcName(h) == rpc.name
            } ?: run { log.warn("No @GrpcMethod handler for $serviceName/${rpc.name}"); null } ?: continue
            val path = "/$serviceName/${rpc.name}"
            val md = descriptor(schema, serviceName, rpc, described?.let { MethodSchema(it, it.findMethodByName(rpc.name)) })
            fun fail(o: StreamObserver<*>, e: Throwable) {
                if (e !is HttpException && e !is StatusRuntimeException) log.error("$path failed: ${e.message}", e)
                o.onError(statusFor(e).asRuntimeException())
            }
            fun respond(o: StreamObserver<Map<String, Any?>>, result: Any?, streaming: Boolean) {
                if (!streaming) { o.onNext(toMap(result)); o.onCompleted(); return }
                val items = stream(result)
                while (items.hasNext()) { if ((o as? ServerCallStreamObserver<*>)?.isCancelled == true) return; o.onNext(toMap(items.next())) }
                o.onCompleted()
            }
            val handler: ServerCallHandler<Map<String, Any?>, Map<String, Any?>> = when (md.type) {
                MethodDescriptor.MethodType.UNARY -> ServerCalls.asyncUnaryCall { req, o ->
                    val caller = inbound(); inVirtual(caller) { try { respond(o, call(b, path, null, req, caller), false) } catch (e: Throwable) { fail(o, e) } } }
                MethodDescriptor.MethodType.SERVER_STREAMING -> ServerCalls.asyncServerStreamingCall { req, o ->
                    val caller = inbound(); inVirtual(caller) { try { respond(o, call(b, path, null, req, caller), true) } catch (e: Throwable) { fail(o, e) } } }
                MethodDescriptor.MethodType.CLIENT_STREAMING -> ServerCalls.asyncClientStreamingCall { o ->
                    val caller = inbound(); val inbox = Inbox()
                    inVirtual(caller) { try { respond(o, call(b, path, inbox, null, caller), false) } catch (e: Throwable) { fail(o, e) } }
                    inbox.observer }
                else -> ServerCalls.asyncBidiStreamingCall { o ->
                    val caller = inbound(); val inbox = Inbox()
                    inVirtual(caller) { try { respond(o, call(b, path, inbox, null, caller), true) } catch (e: Throwable) { fail(o, e) } }
                    inbox.observer }
            }
            methods += md to handler; served++
        }
        // with reflection on, the service carries its descriptors; without, it is the plain name, as before
        val def = if (described == null) ServerServiceDefinition.builder(serviceName) else {
            val sd = ServiceDescriptor.newBuilder(serviceName).setSchemaDescriptor(ServiceSchema(described))
            methods.forEach { sd.addMethod(it.first) }
            ServerServiceDefinition.builder(sd.build())
        }
        for ((md, handler) in methods) def.addMethod(md, handler)
        builder.addService(ServerInterceptors.intercept(def.build(), interceptor))
        health.setStatus(serviceName, HealthCheckResponse.ServingStatus.SERVING)
    }
    // v1 for current clients (grpcurl tries it first), v1alpha for the older ones
    if (reflection) { builder.addService(ProtoReflectionServiceV1.newInstance()); builder.addService(ProtoReflectionService.newInstance()) }
    val server = builder.build().start()
    log.log("gRPC server on port ${server.port} serving $served method(s)")
    return RunningGrpc(server, health)
}

/**
 * TLS for a gRPC server: PEM files for the certificate chain and the private key (PKCS#8). Set [trustCerts] and [requireClientCert] to demand a client certificate (mutual TLS).
 * `app.grpc(8443, schema, GrpcTls(File("server.crt"), File("server.key")))`; clients then use [GrpcClientTls] or any gRPC client that trusts the certificate.
 */
class GrpcTls @JvmOverloads constructor(val certChain: java.io.File, val privateKey: java.io.File, val trustCerts: java.io.File? = null, val requireClientCert: Boolean = false) {
    internal fun serverContext(): io.grpc.netty.shaded.io.netty.handler.ssl.SslContext {
        val b = io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts.forServer(certChain, privateKey)
        if (trustCerts != null) b.trustManager(trustCerts)
        if (requireClientCert) { require(trustCerts != null) { "requireClientCert needs trustCerts: the CA that signs the client certificates" }; b.clientAuth(io.grpc.netty.shaded.io.netty.handler.ssl.ClientAuth.REQUIRE) }
        return b.build()
    }
}

/** What a client needs to talk to a TLS server: the CA that signed its certificate ([trustCerts]; null uses the JDK's trusted roots), and for mutual TLS its own certificate and key. */
class GrpcClientTls @JvmOverloads constructor(val trustCerts: java.io.File? = null, val clientCert: java.io.File? = null, val clientKey: java.io.File? = null, val authority: String? = null) {
    internal fun channel(host: String, port: Int): ManagedChannel = secure(io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder.forAddress(host, port))

    /** A `kest:///name` or `dns:///host:port` target, spread over its hosts with round-robin. */
    internal fun channelFor(target: String): ManagedChannel =
        secure(io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder.forTarget(target).defaultLoadBalancingPolicy("round_robin"))

    private fun secure(c: io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder): ManagedChannel {
        val b = io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts.forClient()
        if (trustCerts != null) b.trustManager(trustCerts)
        if (clientCert != null && clientKey != null) b.keyManager(clientCert, clientKey)
        c.sslContext(b.build())
        if (authority != null) c.overrideAuthority(authority)
        return c.build()
    }
}

/** A gRPC client for a `.proto` schema. Messages are your own classes, converted through the application's JSON codec. */
class GrpcClient(private val channel: ManagedChannel, private val schema: ProtoSchema, private val codec: () -> Codec) : AutoCloseable {
    constructor(host: String, port: Int, schema: ProtoSchema, codec: () -> Codec) : this(ManagedChannelBuilder.forAddress(host, port).usePlaintext().build(), schema, codec)
    /** Over TLS (and mutual TLS when [tls] carries a client certificate). */
    constructor(host: String, port: Int, schema: ProtoSchema, tls: GrpcClientTls, codec: () -> Codec) : this(tls.channel(host, port), schema, codec)

    /** Sent with every call as metadata, e.g. `client.headers["authorization"] = "Bearer ..."`. */
    val headers: MutableMap<String, String> = java.util.concurrent.ConcurrentHashMap()

    private fun rpc(service: String, method: String): Pair<String, Rpc> {
        for (s in schema.services()) if (s.name == service || s.type.toString() == service) s.rpcs.firstOrNull { it.name == method }?.let { return s.type.toString() to it }
        throw IllegalArgumentException("No rpc $service/$method in the loaded .proto files")
    }

    private fun channelFor(extra: Map<String, String>): Channel {
        val all = headers + extra
        if (all.isEmpty()) return channel
        val md = Metadata().also { m -> all.forEach { (k, v) -> m.put(Metadata.Key.of(k.lowercase(), Metadata.ASCII_STRING_MARSHALLER), v) } }
        return ClientInterceptors.intercept(channel, MetadataUtils.newAttachHeadersInterceptor(md))
    }

    private fun toMap(value: Any?): Map<String, Any?> = Json.parseObject(String(codec().encode(value ?: emptyMap<String, Any?>(), null)))
    @Suppress("UNCHECKED_CAST") private fun <T> fromMap(m: Map<String, Any?>, type: KType): T = codec().decode(Json.stringify(m).toByteArray(), type) as T
    private fun wrap(e: StatusRuntimeException): RpcException = RpcException(e.status.description ?: e.status.code.name, httpStatusFor(e.status.code))

    private fun callOptions(timeout: Duration) = CallOptions.DEFAULT.withDeadlineAfter(timeout.toMillis(), TimeUnit.MILLISECONDS)

    /** One request, one response. Throws [RpcException] (with an HTTP-like status) when the server returns an error status. */
    fun <T> unary(service: String, method: String, request: Any?, type: KType, timeout: Duration = Duration.ofSeconds(10), headers: Map<String, String> = emptyMap()): T {
        val (full, r) = rpc(service, method)
        return try { fromMap(ClientCalls.blockingUnaryCall(channelFor(headers), descriptor(schema, full, r), callOptions(timeout), toMap(request)), type) } catch (e: StatusRuntimeException) { throw wrap(e) }
    }
    inline fun <reified T> unary(service: String, method: String, request: Any? = null, timeout: Duration = Duration.ofSeconds(10), headers: Map<String, String> = emptyMap()): T =
        unary(service, method, request, typeOf<T>(), timeout, headers)

    /** One request, a stream of responses (lazy: each `next()` waits for the server). */
    fun <T> serverStream(service: String, method: String, request: Any?, elementType: KType, timeout: Duration = Duration.ofSeconds(30)): Iterator<T> {
        val (full, r) = rpc(service, method)
        val it = ClientCalls.blockingServerStreamingCall(channelFor(emptyMap()), descriptor(schema, full, r), callOptions(timeout), toMap(request))
        return object : Iterator<T> {
            override fun hasNext() = try { it.hasNext() } catch (e: StatusRuntimeException) { throw wrap(e) }
            override fun next(): T = try { fromMap(it.next(), elementType) } catch (e: StatusRuntimeException) { throw wrap(e) }
        }
    }
    inline fun <reified T> serverStream(service: String, method: String, request: Any? = null): Iterator<T> = serverStream(service, method, request, typeOf<T>())

    /** A stream of requests, one response, sent when [requests] ends. */
    fun <T> clientStream(service: String, method: String, requests: Iterable<Any?>, type: KType, timeout: Duration = Duration.ofSeconds(30)): T {
        val (full, r) = rpc(service, method)
        val result = CompletableFuture<Map<String, Any?>>()
        val call = channelFor(emptyMap()).newCall(descriptor(schema, full, r), callOptions(timeout))
        val out = ClientCalls.asyncClientStreamingCall(call, object : StreamObserver<Map<String, Any?>> {
            override fun onNext(v: Map<String, Any?>) { result.complete(v) }
            override fun onError(t: Throwable) { result.completeExceptionally(t) }
            override fun onCompleted() { if (!result.isDone) result.complete(emptyMap()) }
        })
        for (m in requests) out.onNext(toMap(m)); out.onCompleted()
        return try { fromMap(result.get(timeout.toMillis(), TimeUnit.MILLISECONDS), type) } catch (e: java.util.concurrent.ExecutionException) { throw (e.cause as? StatusRuntimeException)?.let(::wrap) ?: e }
    }
    inline fun <reified T> clientStream(service: String, method: String, requests: Iterable<Any?>): T = clientStream(service, method, requests, typeOf<T>())

    /** Both sides stream. [send] gets a function that sends one message; call [Bidi.finish] when done sending. Responses arrive on [Bidi.responses]. */
    inner class Bidi<T> internal constructor(private val out: StreamObserver<Map<String, Any?>>, val responses: LinkedBlockingQueue<Any>, private val elementType: KType) {
        fun send(message: Any?) = out.onNext(toMap(message))
        fun finish() = out.onCompleted()
        /** Waits for the next response; null when the server has finished. */
        fun receive(timeout: Duration = Duration.ofSeconds(10)): T? = when (val m = responses.poll(timeout.toMillis(), TimeUnit.MILLISECONDS) ?: throw RpcException("No response within ${timeout.toMillis()} ms", 408)) {
            END -> null
            is StatusRuntimeException -> throw wrap(m)
            else -> { @Suppress("UNCHECKED_CAST") val msg = m as Map<String, Any?>; fromMap(msg, elementType) }
        }
    }

    fun <T> bidi(service: String, method: String, elementType: KType, timeout: Duration = Duration.ofSeconds(30)): Bidi<T> {
        val (full, r) = rpc(service, method)
        val inbox = LinkedBlockingQueue<Any>()
        val call = channelFor(emptyMap()).newCall(descriptor(schema, full, r), callOptions(timeout))
        val out = ClientCalls.asyncBidiStreamingCall(call, object : StreamObserver<Map<String, Any?>> {
            override fun onNext(v: Map<String, Any?>) { inbox.put(v) }
            override fun onError(t: Throwable) { inbox.put(t) }
            override fun onCompleted() { inbox.put(END) }
        })
        return Bidi(out, inbox, elementType)
    }
    inline fun <reified T> bidi(service: String, method: String): Bidi<T> = bidi(service, method, typeOf<T>())

    override fun close() { channel.shutdown(); channel.awaitTermination(2, TimeUnit.SECONDS) }

    companion object {
        /**
         * A client for a gRPC target. `kest:///name` is a name registered with [GrpcNames]: the calls are spread over its hosts with
         * round-robin, and the hosts can change while the client runs. Any other target grpc resolves itself, such as `dns:///api.internal:9090`.
         * Plain text, or TLS when [tls] is given.
         */
        @JvmStatic
        fun forTarget(target: String, schema: ProtoSchema, codec: () -> Codec, tls: GrpcClientTls? = null): GrpcClient {
            GrpcNames.install()
            val channel = tls?.channelFor(target)
                ?: ManagedChannelBuilder.forTarget(target).defaultLoadBalancingPolicy("round_robin").usePlaintext().build()
            return GrpcClient(channel, schema, codec)
        }
    }
}

/**
 * A typed stub for a service: [S] is a Kotlin interface whose methods are the service's RPCs, found by name (`sayHello` calls `SayHello`).
 * A method returning a `Sequence` is a server stream, one taking an `Iterable` is a client stream, and any other is a unary call. The
 * types come from the interface, so the calls are checked by the compiler and need no generated code.
 *
 * ```
 * interface Greeter { fun sayHello(request: HelloRequest): HelloReply; fun count(request: CountRequest): Sequence<Num> }
 * val greeter = client.stub<Greeter>("Greeter")
 * greeter.sayHello(HelloRequest("Ann", 1, emptyList(), Level.LOW)).message
 * ```
 */
inline fun <reified S : Any> GrpcClient.stub(service: String): S = stub(S::class, service)

fun <S : Any> GrpcClient.stub(type: KClass<S>, service: String): S {
    val functions = type.memberFunctions.associateBy { it.name }
    return Proxy.newProxyInstance(type.java.classLoader, arrayOf(type.java)) { proxy, method, args ->
        when (method.name) {
            "toString" -> return@newProxyInstance "gRPC stub for $service"
            "hashCode" -> return@newProxyInstance System.identityHashCode(proxy)
            "equals" -> return@newProxyInstance (proxy === args?.get(0))
        }
        val fn: KFunction<*> = functions[method.name] ?: error("${type.simpleName}.${method.name} is not a method of the stub")
        val rpc = method.name.replaceFirstChar { it.uppercase() }
        val request = args?.getOrNull(0)
        val returns = fn.returnType
        val takesList = fn.parameters.getOrNull(1)?.type?.classifier.let { it == Iterable::class || it == List::class }
        when {
            returns.classifier == Sequence::class -> {
                val element = returns.arguments.single().type ?: error("${type.simpleName}.${method.name} needs a typed element")
                serverStream<Any?>(service, rpc, request, element).asSequence()
            }
            takesList -> clientStream<Any?>(service, rpc, (request as Iterable<Any?>), returns)
            else -> unary<Any?>(service, rpc, request, returns)
        }
    } as S
}
