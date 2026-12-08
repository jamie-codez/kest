package io.kest.microservices

import io.kest.core.*
import io.kest.http.PipelineConfig
import java.time.Duration
import java.util.WeakHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * NestJS `MicroserviceOptions`: one transport, how this service listens on it ([createServer]) and how other services reach it ([createClient]).
 * Every transport module has an options class: [TcpOptions] here, and `KafkaOptions`, `RmqOptions`, `NatsOptions`, `MqttOptions`,
 * `RedisOptions` in their packages.
 */
interface MicroserviceOptions {
    fun createServer(): MicroserviceTransport
    fun createClient(): ClientTransport
    /** Retries for event handlers on this transport. Request handlers are never retried. */
    val handlerRetry: HandlerRetry get() = HandlerRetry.NONE
}

/** NestJS `Transport.TCP`: `{ host, port, retryAttempts, retryDelay }`. */
class TcpOptions @JvmOverloads constructor(
    val port: Int,
    val host: String = "0.0.0.0",
    val retryAttempts: Int = 0,
    val retryDelay: Duration = Duration.ofSeconds(1),
    override val handlerRetry: HandlerRetry = HandlerRetry.NONE,
) : MicroserviceOptions {
    override fun createServer(): MicroserviceTransport = TcpServer(port, host, retryAttempts, retryDelay)
    override fun createClient(): ClientTransport = TcpClient(if (host == "0.0.0.0") "localhost" else host, port, retryAttempts, retryDelay)
}

/**
 * A service made of a container and the transports it listens on. NestJS `INestMicroservice`, plus the hybrid-application calls.
 * ```
 * val service = createMicroservice<AppModule>(TcpOptions(port = 4000))
 * service.listen()          // blocks in await() when run from main
 * ```
 */
class KestMicroservice internal constructor(val container: Container) : AutoCloseable {
    private val log = Logger("KestMicroservice")
    private val queued = ArrayList<Pair<MicroserviceOptions, PipelineConfig.() -> Unit>>()
    private val running = CopyOnWriteArrayList<RunningMicroservice>()
    private val listening = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val done = CountDownLatch(1)

    /** NestJS `app.connectMicroservice(options)`: adds a transport. It starts listening with [listen]. */
    fun connect(options: MicroserviceOptions, configure: PipelineConfig.() -> Unit = {}): KestMicroservice = apply {
        synchronized(queued) { check(!listening.get()) { "the transports are already listening; connect before listen()" }; queued += options to configure }
    }

    /** NestJS `app.startAllMicroservices()` (and `listen()` for a service without HTTP): starts every connected transport. */
    fun listen(): KestMicroservice = apply {
        synchronized(queued) {
            if (!listening.compareAndSet(false, true)) return@apply
            if (queued.isEmpty()) log.warn("no transport connected: nothing to listen on")
            queued.forEach { (options, configure) -> running += container.microservice(options.createServer(), options.handlerRetry, configure = configure) }
            queued.clear()
        }
        Runtime.getRuntime().addShutdownHook(Thread { close() })
    }

    /** NestJS `app.startAllMicroservices()`: the same as [listen]. */
    fun startAllMicroservices(): KestMicroservice = listen()

    /** The transports that are listening now. */
    fun transports(): List<RunningMicroservice> = running.toList()

    /** Blocks until [close] is called: what a `main` that only serves messages does. */
    fun await() = done.await()

    /** Stops every transport, then the container (its destroy hooks run). Safe to call more than once. */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        // A transport's close can leave this thread interrupted (Kafka restores the flag after an interrupted drain wait), and the next cleanup
        // step would then fail at its first blocking call: a TCP server would keep its port. Each step runs with the flag cleared, and the flag is
        // restored once every step has run.
        var interrupted = false
        fun step(block: () -> Unit) {
            if (Thread.interrupted()) interrupted = true
            try { block() } finally { if (Thread.interrupted()) interrupted = true }
        }
        try {
            running.forEach { t -> step { runCatching { t.close() } } }
            // a transport whose close gave up at its deadline is still handling messages: its providers stay up until it is done
            running.forEach { t -> step { t.awaitDrained() } }
            step { runCatching { container.close("SIGTERM") } }
        } finally {
            done.countDown()
            if (interrupted) Thread.currentThread().interrupt()
        }
    }
}

/** NestJS `NestFactory.createMicroservice<MicroserviceOptions>(AppModule, options)`: a container without HTTP, listening on [options]. Call `listen()` to start. */
inline fun <reified T : Any> createMicroservice(options: MicroserviceOptions, noinline configure: Overrides.() -> Unit = {}): KestMicroservice =
    createMicroserviceFrom(Kest.create<T>(configure), options)

/** A microservice from an existing container: the way to make a hybrid application (HTTP and messages in one process). */
fun createMicroserviceFrom(container: Container, options: MicroserviceOptions): KestMicroservice {
    ProcessSafety.install()
    return container.microservices().connect(options)
}

private val registry = WeakHashMap<Container, KestMicroservice>()

/** The microservice side of this container, created on first use. */
fun Container.microservices(): KestMicroservice = synchronized(registry) { registry.getOrPut(this) { KestMicroservice(this) } }

/** NestJS `app.connectMicroservice(options)` on a hybrid application. Start them all with [startAllMicroservices]. */
fun Container.connectMicroservice(options: MicroserviceOptions, configure: PipelineConfig.() -> Unit = {}): KestMicroservice = microservices().connect(options, configure)

/** NestJS `app.startAllMicroservices()`. */
fun Container.startAllMicroservices(): KestMicroservice = microservices().listen()
