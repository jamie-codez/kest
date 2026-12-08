package io.kest.microservices

import io.kest.core.*
import io.kest.http.*
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.typeOf

// ---------------------------------------------------------------- handlers

/**
 * Request/response handler: `@MessagePattern("sum") fun sum(numbers: List<Int>): Int`. The caller waits for the return value.
 * A pattern may also be an object, written as JSON: `@MessagePattern("""{"cmd":"sum"}""")`, matched by content, as NestJS does.
 */
@Discoverable
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class MessagePattern(vararg val value: String)

/** Fire-and-forget handler: `@EventPattern("user.created") fun onUser(e: UserCreated)`. Nobody waits and nothing is returned. */
@Discoverable
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class EventPattern(vararg val value: String)

/** Binds a parameter to the message payload, or to one property of it: `fun f(@Payload("total") total: Int)`. Without a name, the whole payload. */
@Discoverable
@Target(AnnotationTarget.VALUE_PARAMETER) @Retention(AnnotationRetention.RUNTIME)
annotation class Payload(val value: String = "")

/** Binds a parameter to the transport context of the message: `fun f(@Ctx ctx: KafkaContext)`. Any parameter of a context type gets it too. */
@Discoverable
@Target(AnnotationTarget.VALUE_PARAMETER) @Retention(AnnotationRetention.RUNTIME)
annotation class Ctx

/** The same as [Ctx], under NestJS's name: `fun f(@Context ctx: RmqContext)`. */
@Discoverable
@Target(AnnotationTarget.VALUE_PARAMETER) @Retention(AnnotationRetention.RUNTIME)
annotation class Context

/**
 * A class that handles messages and events, as a controller handles HTTP requests: `@Handler class OrderHandler(...) { @MessagePattern("order.get") fun get(...) }`.
 * Guards, interceptors, filters, pipes and pre-request hooks apply to its handlers as they do to controllers. [MessagePattern], [EventPattern],
 * [Ctx] and [Context] are allowed in a class that is `@Injectable` (`@Handler` is one), or `@Controller`; the build reports any other place.
 */
@Injectable
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class Handler

/** Add a parameter of this type to a handler to learn where the message came from. */
class MessageContext(val pattern: String, val transport: String, val context: Any? = null)

/**
 * Thrown by a handler (or a client) to fail with a status and, optionally, an error object sent back as is, as NestJS's `RpcException` does.
 * [error] may be a string, a map or any value the codec can write.
 */
class RpcException(message: String, val status: Int? = null, val error: Any? = null) : RuntimeException(message)

// ---------------------------------------------------------------- patterns

/** Patterns are strings, or JSON objects that are matched by content: `{"b":1,"a":2}` and `{"a":2,"b":1}` are the same pattern. */
object Patterns {
    fun normalize(pattern: String): String = if (pattern.trimStart().startsWith("{")) canonical(Json.parseObject(pattern)) else pattern
    fun of(pattern: Map<String, Any?>): String = canonical(pattern)
    private fun canonical(value: Any?): String = Json.stringify(sorted(value))
    private fun sorted(value: Any?): Any? = when (value) {
        is Map<*, *> -> java.util.TreeMap<String, Any?>().also { m -> value.forEach { (k, v) -> m[k.toString()] = sorted(v) } }
        is List<*> -> value.map { sorted(it) }
        else -> value
    }
}

// ---------------------------------------------------------------- wire format

/**
 * The message envelope, the same JSON shape NestJS uses: `{"pattern":"sum","data":[1,2],"id":"..."}` for requests and
 * `{"id":"...","response":3,"isDisposed":true}` / `{"id":"...","err":{...},"isDisposed":true}` for answers.
 * Transports only move these strings; [replyTo] is added by transports that need a reply address (Redis, MQTT, Kafka).
 */
object Envelope {
    class Parsed(val pattern: String?, val id: String?, val dataJson: String, val replyTo: String?, val responseJson: String?, val error: Map<String, Any?>?, val isResponse: Boolean, val headers: Map<String, String> = emptyMap(), val disposed: Boolean = true)

    @JvmStatic @JvmOverloads
    fun request(pattern: String, id: String?, dataJson: String, replyTo: String? = null, headers: Map<String, String> = emptyMap()): String = buildString {
        // an object pattern goes on the wire as an object, as NestJS sends it
        append("{\"pattern\":").append(if (pattern.startsWith("{")) pattern else Json.stringify(pattern))
        append(",\"data\":").append(dataJson)
        if (id != null) append(",\"id\":").append(Json.stringify(id))
        if (replyTo != null) append(",\"replyTo\":").append(Json.stringify(replyTo))
        if (headers.isNotEmpty()) append(",\"headers\":").append(Json.stringify(headers))
        append('}')
    }

    @JvmStatic fun response(id: String?, responseJson: String): String = "{\"id\":${Json.stringify(id)},\"response\":$responseJson,\"isDisposed\":true}"

    /** One item of a streamed answer: more follow until [end] or an error. */
    @JvmStatic fun chunk(id: String?, responseJson: String): String = "{\"id\":${Json.stringify(id)},\"response\":$responseJson,\"isDisposed\":false}"

    /** The last envelope of a streamed answer, sent after the final item. */
    @JvmStatic fun end(id: String?): String = "{\"id\":${Json.stringify(id)},\"isDisposed\":true}"

    @JvmStatic @JvmOverloads
    fun error(id: String?, message: String, status: Int?, error: Any? = null): String {
        val err = linkedMapOf<String, Any?>("message" to message, "status" to status)
        if (error != null) err["error"] = error
        return "{\"id\":${Json.stringify(id)},\"err\":${Json.stringify(err)},\"isDisposed\":true}"
    }

    @JvmStatic fun parse(text: String): Parsed {
        val m = Json.parseObject(text)
        val pattern = when (val p = m["pattern"]) { null -> null; is String -> p; else -> Patterns.of(p as Map<String, Any?>) }
        @Suppress("UNCHECKED_CAST")
        return Parsed(pattern, m["id"]?.toString(), Json.stringify(m["data"]), m["replyTo"] as? String,
            if (m.containsKey("response")) Json.stringify(m["response"]) else null, m["err"] as? Map<String, Any?>, m.containsKey("response") || m.containsKey("err"),
            (m["headers"] as? Map<String, Any?>)?.mapValues { it.value.toString() } ?: emptyMap(), m["isDisposed"] != false)
    }
}

// ---------------------------------------------------------------- transports

/**
 * What a transport knows about one message: the transport-specific context (a `KafkaContext`, an `RmqContext`...) and how the message is
 * settled once the router has handled it. The router sets [succeeded]; the transport calls [settle] after it has published any reply,
 * so an acknowledgement never gets ahead of the answer.
 */
class MessageMeta(val transport: String, val context: Any? = null, private val settler: ((Boolean) -> Unit)? = null) {
    /** False when the handler failed for good; a broker then rejects the message (dead-letter, or a dead-letter topic) instead of acknowledging it. */
    @Volatile var succeeded: Boolean = true
        internal set

    fun settle() { settler?.invoke(succeeded) }

    companion object {
        /** For transports and tests without a broker: nothing to acknowledge. */
        @JvmField val NONE = MessageMeta("none")
    }
}

/**
 * Carries request-scoped values (trace context, for one) across a message. The sending side [inject]s them into the message headers;
 * the receiving side [wrap]s the handler, so the handler runs with them in effect. Tracing in the opentelemetry package is one such propagator.
 */
interface MessagePropagator {
    fun inject(headers: MutableMap<String, String>)
    fun <T> wrap(headers: Map<String, String>, block: () -> T): T
}

/** The receiving side of a transport: moves envelope strings from the wire to [handler] and the answers back. */
interface MicroserviceTransport : AutoCloseable {
    val name: String
    /**
     * Starts receiving. [handler] returns the answer envelopes for requests (one, or several for a streamed reply, sent in order), null for events. [patterns] are every pattern the app handles.
     * A transport calls `meta.settle()` after it has published the answer (or decided not to).
     */
    fun listen(patterns: Set<String>, handler: (String, MessageMeta) -> Sequence<String>?)
    /**
     * Blocks until the work this transport still has after [close] has finished. A transport whose close gave up at its deadline keeps its
     * batches in flight, and the container must not be destroyed under them. A transport that finishes inside [close] has nothing to wait for.
     */
    fun awaitDrained() {}
}

/** The calling side of a transport. */
interface ClientTransport : AutoCloseable {
    val name: String
    fun connect()
    /** Sends a request and waits for its answer envelope; throws [TimeoutException] when none arrives. */
    fun request(pattern: String, id: String, dataJson: String, timeout: Duration, headers: Map<String, String> = emptyMap()): String
    /**
     * Sends a request whose answer may come in several chunks (a streamed reply), returning them as they arrive. Transports that can
     * stream override this; the default returns the one answer that [request] gives.
     */
    fun requestStream(pattern: String, id: String, dataJson: String, timeout: Duration, headers: Map<String, String> = emptyMap()): Sequence<String> =
        sequenceOf(request(pattern, id, dataJson, timeout, headers))
    fun publish(pattern: String, dataJson: String, headers: Map<String, String> = emptyMap())
}

/** Retries for event handlers: [attempts] tries in all, [delay] apart. Request handlers are never retried: the caller is waiting for the answer. */
class HandlerRetry @JvmOverloads constructor(val attempts: Int = 1, val delay: Duration = Duration.ZERO) {
    companion object { @JvmField val NONE = HandlerRetry() }
}

// ---------------------------------------------------------------- server side

/** Finds the handlers on a container and answers envelopes. Transports call [handle] for every message they receive. */
class MessageRouter(
    container: Container,
    private val codec: Codec,
    private val transportName: String = "",
    private val pipeline: HandlerPipeline? = null,
    private val eventRetry: HandlerRetry = HandlerRetry.NONE,
    private val propagators: List<MessagePropagator> = emptyList(),
) {
    private val log = Logger("Microservice")
    private val requests = HashMap<String, BoundMethod<MessagePattern>>()
    private val events = HashMap<String, MutableList<BoundMethod<EventPattern>>>()

    init {
        for (b in container.methodsWith<MessagePattern>()) for (p in b.annotation.value) {
            require(requests.put(Patterns.normalize(p), b) == null) { "Two @MessagePattern handlers for '$p'" }
        }
        for (b in container.methodsWith<EventPattern>()) for (p in b.annotation.value) events.getOrPut(Patterns.normalize(p)) { ArrayList() } += b
    }

    val patterns: Set<String> get() = requests.keys + events.keys

    /** Handles one message. Returns the answer for a request, null for an event, and sets [meta]'s outcome. Never throws. */
    fun handle(text: String, meta: MessageMeta = MessageMeta.NONE): Sequence<String>? {
        val msg = try { Envelope.parse(text) } catch (e: Exception) { log.warn("Dropping an unreadable message: ${e.message}"); meta.succeeded = false; return null }
        val pattern = msg.pattern ?: run { meta.succeeded = false; return null }
        val ctx = MessageContext(pattern, transportName, meta.context)
        if (msg.id != null) {       // request/response: always answered, so the message is settled as handled
            val b = requests[pattern] ?: return sequenceOf(Envelope.error(msg.id, "No handler for pattern '$pattern'", 404))
            return try {
                val result = guarded(b, msg, pattern, meta) { pipeCtx -> call(b.method, msg.dataJson, ctx, meta, pipeCtx) { args -> b.invoke(*args) } }
                if (result is Sequence<*>) streamed(msg.id, result, meta)
                else sequenceOf(Envelope.response(msg.id, if (result == null || result == Unit) "null" else String(codec.encode(result, b.method.returnType))))
            } catch (e: HttpException) { sequenceOf(Envelope.error(msg.id, e.message ?: "error", e.status))
            } catch (e: RpcException) { sequenceOf(Envelope.error(msg.id, e.message ?: "error", e.status, e.error))
            } catch (e: Throwable) { log.error("Handler for '$pattern' failed: ${e.message}", e); io.kest.core.ErrorHooks.report(e, "microservice", mapOf("pattern" to pattern)); sequenceOf(Envelope.error(msg.id, "Internal server error", 500)) }
        }
        // events: every handler runs; a failing one is retried, then the message is marked failed
        for (b in events[pattern].orEmpty()) {
            var attempt = 0
            while (true) {
                attempt++
                try {
                    guarded(b, msg, pattern, meta) { pipeCtx -> call(b.method, msg.dataJson, ctx, meta, pipeCtx) { args -> b.invoke(*args) } }
                    break
                } catch (e: Throwable) {
                    if (attempt < eventRetry.attempts) {
                        log.warn("Event handler for '$pattern' failed (try $attempt of ${eventRetry.attempts}): ${e.message}; trying again")
                        if (!eventRetry.delay.isZero) Thread.sleep(eventRetry.delay.toMillis())
                        continue
                    }
                    log.error("Event handler for '$pattern' failed: ${e.message}", e); io.kest.core.ErrorHooks.report(e, "microservice", mapOf("pattern" to pattern))
                    meta.succeeded = false
                    break
                }
            }
        }
        return null
    }

    /**
     * A streamed answer: each item goes out as it is produced, then the end envelope. A failure part way ends the stream with an error
     * envelope, and the message is marked failed so a broker does not acknowledge it as handled.
     */
    private fun streamed(id: String, items: Sequence<*>, meta: MessageMeta): Sequence<String> = sequence {
        try {
            for (item in items) yield(Envelope.chunk(id, if (item == null) "null" else String(codec.encode(item, null))))
            yield(Envelope.end(id))
        } catch (e: Throwable) {
            log.error("Streamed answer failed: ${e.message}", e); io.kest.core.ErrorHooks.report(e, "microservice", mapOf("id" to id))
            meta.succeeded = false
            yield(Envelope.error(id, "Streamed answer failed", 500))
        }
    }

    /** Runs [body] inside the guards / interceptors / filters / pipes pipeline (if any); message headers play the role of request headers. */
    private fun guarded(b: BoundMethod<*>, msg: Envelope.Parsed, pattern: String, meta: MessageMeta, body: suspend (HttpContext?) -> Any?): Any? =
        propagated(msg.headers) { guardedBody(b, msg, pattern, meta, body) }

    /** Runs [block] inside every propagator, the first one outermost. */
    private fun propagated(headers: Map<String, String>, block: () -> Any?): Any? {
        var run: () -> Any? = block
        for (propagator in propagators.asReversed()) { val inner = run; run = { propagator.wrap(headers) { inner() } } }
        return run()
    }

    private fun guardedBody(b: BoundMethod<*>, msg: Envelope.Parsed, pattern: String, meta: MessageMeta, body: suspend (HttpContext?) -> Any?): Any? {
        val p = pipeline ?: return runSuspend { body(null) }
        val request = HttpRequest(HttpMethod.POST, "/$pattern", headers = msg.headers.entries.associate { it.key.lowercase() to listOf(it.value) })
        return runSuspend { p.run(b, request, codec, type = "rpc", data = msg.dataJson, transportContext = meta.context) { ctx -> body(ctx) } }
    }

    private fun call(m: MethodRef, dataJson: String, ctx: MessageContext, meta: MessageMeta, pipeCtx: HttpContext?, invoke: suspend (Array<Any?>) -> Any?): Any? {
        var payloadUsed = false
        val args = arrayOfNulls<Any?>(m.params.size)
        m.params.forEachIndexed { i, p ->
            val kind = p.type.classifier as? KClass<*>
            args[i] = when {
                kind == MessageContext::class -> ctx
                p.annotations.any { it is Ctx || it is Context } -> meta.context ?: ctx
                meta.context != null && kind != null && kind.isInstance(meta.context) -> meta.context
                p.annotations.any { it is Payload } -> {
                    val name = (p.annotations.first { it is Payload } as Payload).value
                    // the whole payload may be any JSON value (a list, a number, an object); only a named field needs it to be an object
                    val part = if (name.isEmpty()) dataJson else {
                        val whole = if (dataJson == "null") null else Json.parseObject(dataJson)
                        Json.stringify(whole?.get(name))
                    }
                    decodeArg(part, p, pipeCtx)
                }
                !payloadUsed -> { payloadUsed = true; decodeArg(dataJson, p, pipeCtx) }
                else -> null
            }
        }
        return runSuspend { invoke(args) }
    }

    private fun decodeArg(json: String, p: ParamRef, pipeCtx: HttpContext?): Any? {
        val decoded = if (json == "null" && p.type.isMarkedNullable) null else codec.decode(json.toByteArray(), p.type)
        return pipeCtx?.piped(decoded, ParamKind.BODY, p.name, p.type) ?: decoded      // pipes such as ValidationPipe see the payload
    }
}

class RunningMicroservice(private val transport: MicroserviceTransport, val patterns: Set<String>) : AutoCloseable {
    val name: String get() = transport.name
    override fun close() = transport.close()
    fun awaitDrained() = transport.awaitDrained()
}

/**
 * Starts listening for messages on [transport], like `app.connectMicroservice(...)` + `app.startAllMicroservices()`. The same container can
 * also serve HTTP (a hybrid application): call `container.http(...)` as well. [retry] applies to event handlers.
 */
fun Container.microservice(transport: MicroserviceTransport, retry: HandlerRetry = HandlerRetry.NONE, propagators: List<MessagePropagator> = emptyList(), codec: Codec? = null, configure: PipelineConfig.() -> Unit = {}): RunningMicroservice {
    val router = MessageRouter(this, codec ?: get(Codec::class), transport.name, HandlerPipeline(this, PipelineConfig().apply(configure)), retry, propagators)
    transport.listen(router.patterns) { text, meta -> router.handle(text, meta) }
    Logger("Microservice").log("${transport.name} microservice listening for ${router.patterns.sorted()}")
    return RunningMicroservice(transport, router.patterns)
}

object Microservices {
    /** Java: `Microservices.start(container, new TcpServer(4000))`. */
    @JvmStatic fun start(container: Container, transport: MicroserviceTransport): RunningMicroservice = container.microservice(transport)
}

// ---------------------------------------------------------------- client side

/** NestJS `ClientProxy`: send requests and events to another service over a transport. */
@Provided
class ClientProxy @JvmOverloads constructor(
    private val transport: ClientTransport,
    private val codec: () -> Codec,
    private val defaultTimeout: Duration = Duration.ofSeconds(10),
    private val propagators: List<MessagePropagator> = emptyList(),
    /** How many events are kept while the broker is down, sent by the next send, emit or [flush]. 0 keeps none: an event sent while the broker is down is lost. */
    private val emitBuffer: Int = 0,
) : AutoCloseable {
    private var connected = false
    private class Unsent(val pattern: String, val data: String, val headers: Map<String, String>)
    private val unsent = java.util.concurrent.ConcurrentLinkedQueue<Unsent>()

    /** The headers of one outgoing message: the proxy's own, the call's, and what the propagators add (trace context). */
    private fun outgoing(extra: Map<String, String>): Map<String, String> {
        val all = LinkedHashMap<String, String>(headers)
        all.putAll(extra)
        propagators.forEach { it.inject(all) }
        return all
    }

    /** Sent with every request and event, e.g. `proxy.headers["authorization"] = "Bearer ..."`; guards on the receiving side see them as request headers. */
    val headers: MutableMap<String, String> = ConcurrentHashMap()

    @Synchronized fun connect(): ClientProxy { if (!connected) { transport.connect(); connected = true }; return this }

    /** Sends a request and decodes the answer as [type]. Throws [RpcException] if the handler failed or the call timed out. */
    @JvmOverloads
    fun <T> send(pattern: String, data: Any?, type: KType?, timeout: Duration = defaultTimeout, extraHeaders: Map<String, String> = emptyMap()): T? {
        if (emitBuffer > 0) flush()
        connect()
        val id = UUID.randomUUID().toString()
        val reply = try { transport.request(Patterns.normalize(pattern), id, encode(data), timeout, outgoing(extraHeaders)) } catch (e: TimeoutException) { throw RpcException("No answer for '$pattern' within ${timeout.toMillis()} ms", 408) }
        val msg = Envelope.parse(reply)
        msg.error?.let { throw RpcException(it["message"]?.toString() ?: "remote error", (it["status"] as? Number)?.toInt(), it["error"]) }
        val json = msg.responseJson ?: return null
        @Suppress("UNCHECKED_CAST")
        return if (type == null || json == "null") null else codec().decode(json.toByteArray(), type) as T?
    }

    /**
     * A streamed reply: the handler returns a `Sequence` and each item arrives as it is produced, so the caller can start on the first one.
     * Throws [RpcException] when the handler fails, including part way through the stream.
     */
    @JvmOverloads
    fun <T> stream(pattern: String, data: Any?, type: KType?, timeout: Duration = defaultTimeout, extraHeaders: Map<String, String> = emptyMap()): Sequence<T?> {
        if (emitBuffer > 0) flush()
        connect()
        val id = UUID.randomUUID().toString()
        val replies = transport.requestStream(Patterns.normalize(pattern), id, encode(data), timeout, outgoing(extraHeaders))
        return sequence {
            for (reply in replies) {
                val msg = Envelope.parse(reply)
                msg.error?.let { throw RpcException(it["message"]?.toString() ?: "remote error", (it["status"] as? Number)?.toInt(), it["error"]) }
                val json = msg.responseJson ?: continue
                @Suppress("UNCHECKED_CAST")
                yield(if (type == null || json == "null") null else codec().decode(json.toByteArray(), type) as T?)
            }
        }
    }

    inline fun <reified T> stream(pattern: String, data: Any? = null, timeout: Duration? = null, headers: Map<String, String> = emptyMap()): Sequence<T?> =
        stream(pattern, data, typeOf<T>(), timeout ?: defaultTimeoutValue(), headers)

    /** A request with an object pattern: `proxy.send(mapOf("cmd" to "sum"), listOf(1, 2))`. */
    @JvmOverloads
    fun <T> send(pattern: Map<String, Any?>, data: Any?, type: KType?, timeout: Duration = defaultTimeout, extraHeaders: Map<String, String> = emptyMap()): T? =
        send(Patterns.of(pattern), data, type, timeout, extraHeaders)

    inline fun <reified T> send(pattern: String, data: Any? = null, timeout: Duration? = null, headers: Map<String, String> = emptyMap()): T? =
        send(pattern, data, typeOf<T>(), timeout ?: defaultTimeoutValue(), headers)

    inline fun <reified T> send(pattern: Map<String, Any?>, data: Any? = null, timeout: Duration? = null, headers: Map<String, String> = emptyMap()): T? =
        send(pattern, data, typeOf<T>(), timeout ?: defaultTimeoutValue(), headers)

    /** The coroutine version of [send]: suspends the caller while the answer is on its way, so the thread is free meanwhile. */
    suspend inline fun <reified T> ask(pattern: String, data: Any? = null, timeout: Duration? = null, headers: Map<String, String> = emptyMap()): T? =
        kotlinx.coroutines.suspendCancellableCoroutine { c ->
            val future = sendAsync<T>(pattern, data, timeout, headers)
            c.invokeOnCancellation { future.cancel(true) }
            future.whenComplete { v, e -> if (e != null) c.resumeWith(Result.failure(e.cause ?: e)) else c.resumeWith(Result.success(v)) }
        }

    /** Sends a request without waiting. The future fails with [RpcException] like [send] does. */
    inline fun <reified T> sendAsync(pattern: String, data: Any? = null, timeout: Duration? = null, headers: Map<String, String> = emptyMap()): CompletableFuture<T?> =
        CompletableFuture.supplyAsync({ send<T>(pattern, data, timeout, headers) }, Threads.executor())

    @PublishedApi internal fun defaultTimeoutValue(): Duration = defaultTimeout

    /** Java: `proxy.send("sum", List.of(1, 2), Integer.class)`. */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> send(pattern: String, data: Any?, type: Class<T>): T? {
        connect()
        val id = UUID.randomUUID().toString()
        val reply = try { transport.request(Patterns.normalize(pattern), id, encode(data), defaultTimeout, outgoing(emptyMap())) } catch (e: TimeoutException) { throw RpcException("No answer for '$pattern' within ${defaultTimeout.toMillis()} ms", 408) }
        val msg = Envelope.parse(reply)
        msg.error?.let { throw RpcException(it["message"]?.toString() ?: "remote error", (it["status"] as? Number)?.toInt(), it["error"]) }
        val json = msg.responseJson ?: return null
        return if (json == "null") null else codec().decode(json.toByteArray(), type) as T?
    }

    /** Fire and forget: handlers annotated `@EventPattern` run; nothing comes back. */
    fun emit(pattern: String, data: Any? = null) {
        val msg = Unsent(Patterns.normalize(pattern), encode(data), outgoing(emptyMap()))
        if (emitBuffer == 0) { connect(); transport.publish(msg.pattern, msg.data, msg.headers); return }
        flush()
        if (!trySend(msg)) {
            if (unsent.size >= emitBuffer) throw RpcException("Could not send '$pattern': the broker is down and the buffer of $emitBuffer events is full", 503)
            unsent += msg
        }
    }

    private fun trySend(m: Unsent): Boolean = try { connect(); transport.publish(m.pattern, m.data, m.headers); true } catch (e: Exception) { false }

    /** Sends the events kept while the broker was down, in the order they were emitted. Returns how many were sent; stops at the first failure. */
    fun flush(): Int {
        var sent = 0
        while (true) {
            val next = unsent.peek() ?: break
            if (!trySend(next)) break
            unsent.poll(); sent++
        }
        return sent
    }
    fun emit(pattern: Map<String, Any?>, data: Any? = null) = emit(Patterns.of(pattern), data)

    private fun encode(data: Any?): String = if (data == null) "null" else String(codec().encode(data, null))
    override fun close() = transport.close()
}

/** Named client proxies, like NestJS `ClientsModule.register([{ name: 'USERS', transport: Transport.TCP, ... }])`. */
@Provided
class Clients(private val proxies: Map<String, ClientProxy>) : OnApplicationShutdown {
    operator fun get(name: String): ClientProxy = proxies[name] ?: throw KestException("No client named '$name'. Registered: ${proxies.keys}")
    override fun onApplicationShutdown(signal: String?) { proxies.values.forEach { runCatching { it.close() } } }
}

class ClientsOptions {
    internal val clients = LinkedHashMap<String, ClientTransport>()
    internal val propagators = mutableListOf<MessagePropagator>()
    var timeout: Duration = Duration.ofSeconds(10)
    /** Events kept while a broker is down and sent once it is back (see [ClientProxy]). 0, the default, keeps none. */
    var emitBuffer: Int = 0
    /** Adds a [MessagePropagator] to every client: trace context, for example, goes into each message's headers. */
    fun propagate(propagator: MessagePropagator) { propagators += propagator }
    internal val serializers = HashMap<String, Codec>()
    fun client(name: String, transport: ClientTransport) { clients[name] = transport }
    /**
     * A client whose payloads use [serializer] instead of the container's [Codec]. The serializer is the payload's codec: it must write
     * JSON, since the message envelope carries the payload as JSON. The receiving side must read the same format (see `microservice(codec)`).
     */
    fun client(name: String, transport: ClientTransport, serializer: Codec) { clients[name] = transport; serializers[name] = serializer }
    /** The client for a transport options object: `client("USERS", TcpOptions(4000))`. */
    fun client(name: String, options: MicroserviceOptions) { clients[name] = options.createClient() }
}

@Module(global = true)
class ClientsModule {
    companion object {
        @JvmStatic fun forRoot(configure: ClientsOptions.() -> Unit = {}): DynamicModule = register(configure)
        @JvmStatic fun forRoot(configure: java.util.function.Consumer<ClientsOptions>): DynamicModule = forRoot { configure.accept(this) }
        @JvmStatic fun forRootAsync(configure: (io.kest.core.Resolver) -> ClientsOptions): DynamicModule = registerAsync(configure)
        @JvmStatic fun register(configure: ClientsOptions.() -> Unit): DynamicModule = registerAsync { ClientsOptions().apply(configure) }

        /** NestJS `ClientsModule.registerAsync`: the clients are configured from the container, e.g. from a `ConfigService`. */
        @JvmStatic fun registerAsync(configure: (Resolver) -> ClientsOptions): DynamicModule =
            DynamicModule(ClientsModule::class, listOf(ProviderDef(type = Clients::class, factory = { r ->
                val o = configure(r)
                Clients(o.clients.mapValues { (name, t) -> val own = o.serializers[name]; ClientProxy(t, { own ?: r.get(Codec::class) }, o.timeout, o.propagators.toList(), o.emitBuffer) })
            })))

        @JvmStatic fun register(configure: java.util.function.Consumer<ClientsOptions>): DynamicModule = register { configure.accept(this) }
    }
}

/** Helper for transports that correlate answers by id. */
class PendingRequests {
    private val pending = ConcurrentHashMap<String, CompletableFuture<String>>()
    private val streams = ConcurrentHashMap<String, java.util.concurrent.LinkedBlockingQueue<String>>()
    fun expect(id: String): CompletableFuture<String> = CompletableFuture<String>().also { pending[id] = it }

    /**
     * Registers [id] for a streamed answer and returns its items as they arrive, until an envelope marked disposed. Register before the
     * request is sent, so no chunk can arrive first. A silent gap longer than [timeout] throws [TimeoutException].
     */
    fun expectStream(id: String, timeout: Duration): Sequence<String> {
        val queue = java.util.concurrent.LinkedBlockingQueue<String>()
        streams[id] = queue
        return sequence {
            try {
                while (true) {
                    val chunk = queue.poll(timeout.toMillis(), TimeUnit.MILLISECONDS) ?: throw TimeoutException()
                    yield(chunk)
                    if (Envelope.parse(chunk).disposed) break
                }
            } finally { streams.remove(id) }
        }
    }

    fun complete(id: String?, envelope: String) {
        if (id == null) return
        streams[id]?.let { it.put(envelope); return }
        pending.remove(id)?.complete(envelope)
    }
    fun await(id: String, f: CompletableFuture<String>, timeout: Duration): String =
        try { f.get(timeout.toMillis(), TimeUnit.MILLISECONDS) } catch (e: java.util.concurrent.TimeoutException) { throw TimeoutException() } finally { pending.remove(id) }
    fun failAll(e: Throwable) {
        pending.values.forEach { it.completeExceptionally(e) }; pending.clear()
        streams.values.forEach { it.put(Envelope.error(null, e.message ?: "connection closed", 503)) }; streams.clear()
    }
}

/** Runs [action], retrying a failure [attempts] times in all, [delay] apart: how a transport waits for its broker to come up. */
fun <T> withRetries(what: String, attempts: Int, delay: Duration, action: () -> T): T {
    var failures = 0
    while (true) {
        try { return action() } catch (e: Exception) {
            failures++
            if (failures > attempts) throw e
            Logger("Microservice").warn("$what failed (${e.message ?: e::class.simpleName}); trying again in ${delay.toMillis()} ms ($failures of $attempts)")
            Thread.sleep(delay.toMillis())
        }
    }
}

@Module
class MicroservicesModule
