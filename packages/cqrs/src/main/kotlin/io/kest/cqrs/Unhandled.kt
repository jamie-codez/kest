package io.kest.cqrs

import io.kest.core.*

/**
 * A failure no handler dealt with: a saga's command that threw, an event handler that did, or a saga stream that failed.
 * [cause] is the command or event it came from, or null when the failure came from a stream's own operator.
 */
class UnhandledException(val exception: Throwable, val cause: Any?, val source: String)

/**
 * NestJS `UnhandledExceptionBus`: `unhandled.events.subscribe { ... }` sees every failure. Each is also logged and reported to [ErrorHooks].
 * With `rethrowUnhandled` set in `CqrsModule.forRoot { }`, a failure is thrown to whoever published the event or command instead, and is not published here.
 */
@Provided
class UnhandledExceptionBus(private val rethrow: Boolean = false) {
    private val source = Stream.source<UnhandledException>()
    private val log = Logger("Cqrs")

    val events: Stream<UnhandledException> get() = source.first

    fun publish(failure: UnhandledException) {
        if (rethrow) throw failure.exception
        log.error("Unhandled failure in ${failure.source}: ${failure.exception.message}")
        ErrorHooks.report(failure.exception, "cqrs", mapOf("source" to failure.source))
        source.second(failure)
    }
}
