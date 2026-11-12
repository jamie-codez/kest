package io.kest.http

import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

/** Where a [ResponseStream] writes. Engines implement it; a write fails with an exception once the client has gone. */
interface StreamSink {
    fun write(bytes: ByteArray)
    fun flush()
}

/**
 * A response body produced over time: server-sent events, big files, anything that should not be buffered whole.
 * [writeTo] runs on the request's (virtual) thread and may block between writes. Return normally to end the response.
 */
interface ResponseStream {
    val contentType: String
    val headers: Map<String, String> get() = emptyMap()
    fun writeTo(sink: StreamSink)
}

/** NestJS `StreamableFile`: send bytes or an InputStream as a download or inline file. */
class StreamableFile private constructor(
    private val open: () -> InputStream,
    override val contentType: String,
    private val filename: String?,
    private val inline: Boolean,
    private val length: Long?,
) : ResponseStream {
    constructor(bytes: ByteArray, contentType: String = "application/octet-stream", filename: String? = null, inline: Boolean = false) :
        this({ bytes.inputStream() }, contentType, filename, inline, bytes.size.toLong())
    constructor(stream: InputStream, contentType: String = "application/octet-stream", filename: String? = null, inline: Boolean = false) :
        this({ stream }, contentType, filename, inline, null)

    override val headers: Map<String, String> get() = buildMap {
        if (filename != null) put("content-disposition", (if (inline) "inline" else "attachment") + "; filename=\"" + filename.replace("\"", "") + "\"")
        if (length != null) put("x-kest-content-length", length.toString())
    }

    override fun writeTo(sink: StreamSink) {
        open().use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) { val n = input.read(buf); if (n < 0) break; sink.write(if (n == buf.size) buf else buf.copyOf(n)) }
        }
    }
}

/** One server-sent event. */
class ServerSentEvent(val data: String, val event: String? = null, val id: String? = null, val retry: Long? = null)

/** What an `@Sse` handler's stream calls to emit events. */
class SseEmitter internal constructor(private val sink: StreamSink) {
    fun send(event: ServerSentEvent) {
        val sb = StringBuilder()
        event.id?.let { sb.append("id: ").append(it).append('\n') }
        event.event?.let { sb.append("event: ").append(it).append('\n') }
        event.retry?.let { sb.append("retry: ").append(it).append('\n') }
        event.data.split('\n').forEach { sb.append("data: ").append(it).append('\n') }
        sb.append('\n')
        sink.write(sb.toString().toByteArray()); sink.flush()
    }
    fun send(data: String, event: String? = null) = send(ServerSentEvent(data, event))
    fun comment(text: String) { sink.write(": $text\n\n".toByteArray()); sink.flush() }
}

/**
 * NestJS `@Sse()`: return this from a handler. [block] runs until it returns or the client disconnects
 * (a write then throws, which ends the block). It may block, e.g. waiting for the next event.
 * ```
 * @Get("/ticks") fun ticks() = SseStream { out -> repeat(10) { out.send("tick $it"); Thread.sleep(1000) } }
 * ```
 */
class SseStream(private val block: (SseEmitter) -> Unit) : ResponseStream {
    override val contentType = "text/event-stream; charset=utf-8"
    override val headers = mapOf("cache-control" to "no-cache", "x-accel-buffering" to "no")
    private val used = AtomicBoolean()
    override fun writeTo(sink: StreamSink) {
        check(used.compareAndSet(false, true)) { "an SseStream can be sent once" }
        block(SseEmitter(sink))
    }

    /** Java-friendly constructor: `new SseStream(out -> ...)`. */
    constructor(block: java.util.function.Consumer<SseEmitter>) : this({ e: SseEmitter -> block.accept(e) })
}
