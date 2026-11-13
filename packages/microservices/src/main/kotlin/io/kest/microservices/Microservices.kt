package io.kest.microservices

import io.kest.core.*
import io.kest.http.*
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.reflect.KType
import kotlin.reflect.typeOf

// ---------------------------------------------------------------- handlers

/** Request/response handler: `@MessagePattern("sum") fun sum(numbers: List<Int>): Int`. The caller waits for the return value. */
@Discoverable
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class MessagePattern(vararg val value: String)

/** Fire-and-forget handler: `@EventPattern("user.created") fun onUser(e: UserCreated)`. Nobody waits and nothing is returned. */
@Discoverable
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class EventPattern(vararg val value: String)

/** Add a parameter of this type to a handler to learn where the message came from. The first other parameter is the payload. */
class MessageContext(val pattern: String, val transport: String)

/** Thrown by [ClientProxy.send] when the remote handler failed or did not answer in time. */
class RpcException(message: String, val status: Int? = null) : RuntimeException(message)

// ---------------------------------------------------------------- wire format

/**
 * The message envelope, the same JSON shape NestJS uses: `{"pattern":"sum","data":[1,2],"id":"..."}` for requests and
 * `{"id":"...","response":3,"isDisposed":true}` / `{"id":"...","err":{...},"isDisposed":true}` for answers.
 * Transports only move these strings; [replyTo] is added by transports that need a reply address (Redis, MQTT, Kafka).
 */
object Envelope {
    class Parsed(val pattern: String?, val id: String?, val dataJson: String, val replyTo: String?, val responseJson: String?, val error: Map<String, Any?>?, val isResponse: Boolean, val headers: Map<String, String> = emptyMap())

    @JvmStatic @JvmOverloads
    fun request(pattern: String, id: String?, dataJson: String, replyTo: String? = null, headers: Map<String, String> = emptyMap()): String = buildString {
        append("{\"pattern\":").append(Json.stringify(pattern))
        append(",\"data\":").append(dataJson)
        if (id != null) append(",\"id\":").append(Json.stringify(id))
        if (replyTo != null) append(",\"replyTo\":").append(Json.stringify(replyTo))
        if (headers.isNotEmpty()) append(",\"headers\":").append(Json.stringify(headers))
        append('}')
    }

    @JvmStatic fun response(id: String?, responseJson: String): String = "{\"id\":${Json.stringify(id)},\"response\":$responseJson,\"isDisposed\":true}"
    @JvmStatic fun error(id: String?, message: String, status: Int?): String =
        "{\"id\":${Json.stringify(id)},\"err\":${Json.stringify(linkedMapOf("message" to message, "status" to status))},\"isDisposed\":true}"

    @JvmStatic fun parse(text: String): Parsed {
        val m = Json.parseObject(text)
        @Suppress("UNCHECKED_CAST")
        return Parsed(m["pattern"] as? String, m["id"]?.toString(), Json.stringify(m["data"]), m["replyTo"] as? String,
            if (m.containsKey("response")) Json.stringify(m["response"]) else null, m["err"] as? Map<String, Any?>, m.containsKey("response") || m.containsKey("err"),
            (m["headers"] as? Map<String, Any?>)?.mapValues { it.value.toString() } ?: emptyMap())
    }
}

// ---------------------------------------------------------------- transports

/** The receiving side of a transport: moves envelope strings from the wire to [handler] and the answers back. */
interface MicroserviceTransport : AutoCloseable {
    val name: String
    /** Starts receiving. [handler] returns the answer envelope for requests, null for events. [patterns] are every pattern the app handles. */
    fun listen(patterns: Set<String>, handler: (String) -> String?)
}

/** The calling side of a transport. */
interface ClientTransport : AutoCloseable {
    val name: String
    fun connect()
    /** Sends a request and waits for its answer envelope; throws [TimeoutException] when none arrives. */
    fun request(pattern: String, id: String, dataJson: String, timeout: Duration, headers: Map<String, String> = emptyMap()): String
    fun publish(pattern: String, dataJson: String, headers: Map<String, String> = emptyMap())
}

// ---------------------------------------------------------------- server side

/** Finds the handlers on a container and answers envelopes. Transports call [handle] for every message they receive. */
class MessageRouter(container: Container, private val codec: Codec, private val transportName: String = "", private val pipeline: HandlerPipeline? = null) {
    private val log = Logger("Microservice")
    private val requests = HashMap<String, BoundMethod<MessagePattern>>()
    private val events = HashMap<String, MutableList<BoundMethod<EventPattern>>>()

    init {
        for (b in container.methodsWith<MessagePattern>()) for (p in b.annotation.value) {
            require(requests.put(p, b) == null) { "Two @MessagePattern handlers for '$p'" }
        }
        for (b in container.methodsWith<EventPattern>()) for (p in b.annotation.value) events.getOrPut(p) { ArrayList() } += b
    }

    val patterns: Set<String> get() = requests.keys + events.keys

    fun handle(text: String): String? {
        val msg = try { Envelope.parse(text) } catch (e: Exception) { log.warn("Dropping an unreadable message: ${e.message}"); return null }
        val pattern = msg.pattern ?: return null
        val ctx = MessageContext(pattern, transportName)
        if (msg.id != null) {       // request/response
            val b = requests[pattern] ?: return Envelope.error(msg.id, "No handler for pattern '$pattern'", 404)
            return try {
                val result = guarded(b, msg, pattern) { pipeCtx -> call(b.method, msg.dataJson, ctx, pipeCtx) { args -> b.invoke(*args) } }
                Envelope.response(msg.id, if (result == null || result == Unit) "null" else String(codec.encode(result, b.method.returnType)))
            } catch (e: HttpException) { Envelope.error(msg.id, e.message ?: "error", e.status)
            } catch (e: RpcException) { Envelope.error(msg.id, e.message ?: "error", e.status)
            } catch (e: Throwable) { log.error("Handler for '$pattern' failed: ${e.message}", e); io.kest.core.ErrorHooks.report(e, "microservice", mapOf("pattern" to pattern)); Envelope.error(msg.id, "Internal server error", 500) }
        }
        for (b in events[pattern].orEmpty()) {
            try { guarded(b, msg, pattern) { pipeCtx -> call(b.method, msg.dataJson, ctx, pipeCtx) { args -> b.invoke(*args) } } } catch (e: Throwable) { log.error("Event handler for '$pattern' failed: ${e.message}", e); io.kest.core.ErrorHooks.report(e, "microservice", mapOf("pattern" to pattern)) }
        }
        return null
    }

    /** Runs [body] inside the guards / interceptors / filters / pipes pipeline (if any); message headers play the role of request headers. */
    private fun guarded(b: BoundMethod<*>, msg: Envelope.Parsed, pattern: String, body: suspend (HttpContext?) -> Any?): Any? {
        val p = pipeline ?: return runSuspend { body(null) }
        val request = HttpRequest(HttpMethod.POST, "/$pattern", headers = msg.headers.entries.associate { it.key.lowercase() to listOf(it.value) })
        return runSuspend { p.run(b, request, codec) { ctx -> body(ctx) } }
    }

    private fun call(m: MethodRef, dataJson: String, ctx: MessageContext, pipeCtx: HttpContext?, invoke: suspend (Array<Any?>) -> Any?): Any? {
        var payloadUsed = false
        val args = arrayOfNulls<Any?>(m.params.size)
        m.params.forEachIndexed { i, p ->
            args[i] = when {
                p.type.classifier == MessageContext::class -> ctx
                !payloadUsed -> {
                    payloadUsed = true
                    val decoded = if (dataJson == "null" && p.type.isMarkedNullable) null else codec.decode(dataJson.toByteArray(), p.type)
                    pipeCtx?.piped(decoded, ParamKind.BODY, p.name, p.type) ?: decoded      // pipes such as ValidationPipe see the payload
                }
                else -> null
            }
        }
        return runSuspend { invoke(args) }
    }
}

class RunningMicroservice(private val transport: MicroserviceTransport, val patterns: Set<String>) : AutoCloseable {
    override fun close() = transport.close()
}

/**
 * Starts listening for messages on [transport], like `app.connectMicroservice(...)` + `app.startAllMicroservices()`. The same container can
 * also serve HTTP (a hybrid application): call `container.http(...)` as well.
 */
fun Container.microservice(transport: MicroserviceTransport, configure: PipelineConfig.() -> Unit = {}): RunningMicroservice {
    val router = MessageRouter(this, get(Codec::class), transport.name, HandlerPipeline(this, PipelineConfig().apply(configure)))
    transport.listen(router.patterns) { router.handle(it) }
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
class ClientProxy(private val transport: ClientTransport, private val codec: () -> Codec, private val defaultTimeout: Duration = Duration.ofSeconds(10)) : AutoCloseable {
    private var connected = false

    /** Sent with every request and event, e.g. `proxy.headers["authorization"] = "Bearer ..."`; guards on the receiving side see them as request headers. */
    val headers: MutableMap<String, String> = java.util.concurrent.ConcurrentHashMap()

    @Synchronized fun connect(): ClientProxy { if (!connected) { transport.connect(); connected = true }; return this }

    /** Sends a request and decodes the answer as [type]. Throws [RpcException] if the handler failed or the call timed out. */
    @JvmOverloads
    fun <T> send(pattern: String, data: Any?, type: KType?, timeout: Duration = defaultTimeout, extraHeaders: Map<String, String> = emptyMap()): T? {
        connect()
        val id = UUID.randomUUID().toString()
        val reply = try { transport.request(pattern, id, encode(data), timeout, headers + extraHeaders) } catch (e: TimeoutException) { throw RpcException("No answer for '$pattern' within ${timeout.toMillis()} ms", 408) }
        val msg = Envelope.parse(reply)
        msg.error?.let { throw RpcException(it["message"]?.toString() ?: "remote error", (it["status"] as? Number)?.toInt()) }
        val json = msg.responseJson ?: return null
        @Suppress("UNCHECKED_CAST")
        return if (type == null || json == "null") null else codec().decode(json.toByteArray(), type) as T?
    }

    inline fun <reified T> send(pattern: String, data: Any? = null, timeout: Duration? = null, headers: Map<String, String> = emptyMap()): T? =
        send(pattern, data, typeOf<T>(), timeout ?: defaultTimeoutValue(), headers)

    @PublishedApi internal fun defaultTimeoutValue(): Duration = defaultTimeout

    /** Java: `proxy.send("sum", List.of(1, 2), Integer.class)`. */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> send(pattern: String, data: Any?, type: Class<T>): T? {
        connect()
        val id = UUID.randomUUID().toString()
        val reply = try { transport.request(pattern, id, encode(data), defaultTimeout, headers) } catch (e: TimeoutException) { throw RpcException("No answer for '$pattern' within ${defaultTimeout.toMillis()} ms", 408) }
        val msg = Envelope.parse(reply)
        msg.error?.let { throw RpcException(it["message"]?.toString() ?: "remote error", (it["status"] as? Number)?.toInt()) }
        val json = msg.responseJson ?: return null
        return if (json == "null") null else codec().decode(json.toByteArray(), type) as T?
    }

    /** Fire and forget: handlers annotated `@EventPattern` run; nothing comes back. */
    fun emit(pattern: String, data: Any? = null) { connect(); transport.publish(pattern, encode(data), headers.toMap()) }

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
    var timeout: Duration = Duration.ofSeconds(10)
    fun client(name: String, transport: ClientTransport) { clients[name] = transport }
}

@Module(global = true)
class ClientsModule {
    companion object {
        @JvmStatic fun register(configure: ClientsOptions.() -> Unit): DynamicModule {
            val o = ClientsOptions().apply(configure)
            return DynamicModule(ClientsModule::class, listOf(ProviderDef(type = Clients::class, factory = { r ->
                Clients(o.clients.mapValues { (_, t) -> ClientProxy(t, { r.get(Codec::class) }, o.timeout) })
            })))
        }
        @JvmStatic fun register(configure: java.util.function.Consumer<ClientsOptions>): DynamicModule = register { configure.accept(this) }
    }
}

/** Helper for transports that correlate answers by id. */
class PendingRequests {
    private val pending = ConcurrentHashMap<String, CompletableFuture<String>>()
    fun expect(id: String): CompletableFuture<String> = CompletableFuture<String>().also { pending[id] = it }
    fun complete(id: String?, envelope: String) { if (id != null) pending.remove(id)?.complete(envelope) }
    fun await(id: String, f: CompletableFuture<String>, timeout: Duration): String =
        try { f.get(timeout.toMillis(), TimeUnit.MILLISECONDS) } catch (e: java.util.concurrent.TimeoutException) { throw TimeoutException() } finally { pending.remove(id) }
    fun failAll(e: Throwable) { pending.values.forEach { it.completeExceptionally(e) }; pending.clear() }
}

@Module
class MicroservicesModule
