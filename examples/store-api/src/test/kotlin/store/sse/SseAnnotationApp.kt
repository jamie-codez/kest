package store.sse

import io.kest.core.*
import io.kest.http.*
import io.kest.json.jackson.JacksonJsonModule
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import java.util.concurrent.atomic.AtomicInteger

// The `@Sse` decorator, the Kest equivalent of NestJS `@Sse()`. Each route below is one of the examples in
// website/content/http/server-sent-events.mdx, and the test suite runs them: SseAnnotationTest.kt.

data class Price(val symbol: String, val price: Double)
data class Quote(val symbol: String, val price: Double)

/** A live price feed. Streams subscribe to [ticks]; a publish reaches only the streams open at that moment. */
@Injectable
class MarketFeed {
    val ticks = MutableSharedFlow<Price>(extraBufferCapacity = 64)

    /** How often a keep-alive event is sent. The examples use 15 seconds; the tests set it shorter. */
    @Volatile var pingEvery: Long = 15_000

    /** How many live streams have been cancelled, for the tests. */
    val cancelled = AtomicInteger()
}

@Controller("/sse")
class SseExamplesController(private val market: MarketFeed) {

    /** The smallest stream: three ticks, then the response ends because the flow completes. */
    @Sse("/ticks")
    fun ticks(): Flow<ServerSentEvent> = flow {
        for (i in 1..3) {
            emit(ServerSentEvent("tick $i", event = "tick"))
            delay(20)
        }
    }

    /** Each element is sent as JSON in the event's data. A data class needs no conversion. */
    @Sse("/prices")
    fun prices(): Flow<Price> = flowOf(Price("KEST", 1.5), Price("JVM", 2.25))

    /** A String element is the data of the event, as it is. */
    @Sse("/greetings")
    fun greetings(): Flow<String> = flowOf("hello", "world")

    /** Named events with an id and a reconnect delay, when you need more than data. */
    @Sse("/named")
    fun named(): Flow<ServerSentEvent> = flowOf(
        ServerSentEvent("first", event = "order", id = "1", retry = 5000),
        ServerSentEvent("second", event = "order", id = "2"),
    )

    /** A payload with line breaks is one event, with one `data:` line for each line. */
    @Sse("/multiline")
    fun multiline(): Flow<String> = flowOf("line one\nline two")

    /** A handler that returns one value sends it as a single event, and then the response ends. */
    @Sse("/once")
    fun once(): String = "only one"

    /** Path parameters bind as on any route. The stream stays open until the client goes away. */
    @Sse("/symbols/{symbol}/events")
    fun symbolEvents(@PathParam symbol: String): Flow<ServerSentEvent> = market.ticks
        .filter { it.symbol == symbol }
        .map { ServerSentEvent("${it.symbol} ${it.price}", event = "price", id = it.price.toString()) }
        .onCompletion { market.cancelled.incrementAndGet() }

    /**
     * A keep-alive: a named `ping` event at the interval, so an idle proxy keeps the stream open. A flow that waits for
     * events only notices a disconnect when it next writes, and the ping makes that write happen.
     */
    @Sse("/feed")
    fun feed(): Flow<ServerSentEvent> = merge(
        market.ticks.map { ServerSentEvent("${it.symbol} ${it.price}", event = "price") },
        flow { while (true) { delay(market.pingEvery); emit(ServerSentEvent("", event = "ping")) } },
    ).onCompletion { market.cancelled.incrementAndGet() }

    /** Reconnecting: the browser sends `Last-Event-ID`, and the stream carries on from the event after it. */
    @Sse("/resume")
    fun resume(@Header("last-event-id", defaultValue = "0") lastId: Long): Flow<ServerSentEvent> =
        (1L..5L).filter { it > lastId }.asFlow().map { ServerSentEvent("event $it", id = it.toString()) }

    /** A typed stream: the element type is what the JSON is written from, so a Quote needs no event wrapper. */
    @Sse("/quotes")
    fun quotes(): Flow<Quote> = flowOf(Quote("KEST", 3.0))

    /** Publishes a price to every open stream of that symbol. */
    @Post("/publish") fun publish(@Body price: Price): Price { market.ticks.tryEmit(price); return price }

    /** For comparison: the same kind of flow on a plain `@Get` is NDJSON, one JSON value per line, not SSE. */
    @Get("/ndjson") fun ndjson(): Flow<Price> = flowOf(Price("KEST", 1.5))
}

// Request-scoped: a new one per request, closed when that request is over. The @Sse flow below reads it after the handler returned.
@Injectable(scope = Scope.REQUEST)
class RequestProbe : AutoCloseable {
    @Volatile var closed = false
    override fun close() { closed = true }
}

@Controller("/sse-scoped")
class ScopedSseController(private val probe: RequestProbe) {
    @Sse("/state") fun state(): Flow<String> = flow { emit(if (probe.closed) "closed" else "open") }
}

// @NonBlocking runs ordinary routes on the I/O thread. An @Sse stream must not: it stays open, so it runs on a virtual thread.
@NonBlocking
@Controller("/sse-blocking")
class NonBlockingSseController {
    @Sse("/thread") fun thread(): Flow<String> = flowOf(Thread.currentThread().name)   // a Netty I/O thread is named "...EventLoop..."
}

@Module(
    imports = [JacksonJsonModule::class],
    controllers = [SseExamplesController::class, ScopedSseController::class, NonBlockingSseController::class],
    providers = [MarketFeed::class, RequestProbe::class],
)
class SseExamplesModule
