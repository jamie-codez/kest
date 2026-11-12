package io.kest.core

import java.util.concurrent.CopyOnWriteArrayList

/**
 * One place where every part of the application reports an error it caught and logged but could not send anywhere else: a failed queue job, a scheduled task that threw,
 * an event listener, a message-broker handler, a GraphQL resolver, a WebSocket handler, an outbox message that gave up, a workflow that failed.
 * An error-monitoring module (Sentry) registers a sink here; with no sink registered, reporting does nothing. The HTTP layer has its own `ErrorReporter` hook with the request.
 * ```
 * ErrorHooks.add { error, source, tags -> myMonitor.capture(error, tags + ("source" to source)) }
 * ```
 * `source` is the component (`queue`, `schedule`, `event`, `microservice`, `websocket`, `graphql`, `outbox`, `workflow`, `cqrs`); `tags` say which one (`queue=emails`, `job=welcome`).
 * A sink must be quick and must not throw; if it does, the exception is ignored.
 */
object ErrorHooks {
    private val sinks = CopyOnWriteArrayList<(Throwable, String, Map<String, String>) -> Unit>()
    @JvmStatic fun add(sink: (Throwable, String, Map<String, String>) -> Unit) { sinks += sink }
    @JvmStatic fun remove(sink: (Throwable, String, Map<String, String>) -> Unit) { sinks -= sink }
    @JvmStatic fun clear() { sinks.clear() }
    @JvmStatic @JvmOverloads fun report(error: Throwable, source: String, tags: Map<String, String> = emptyMap()) {
        for (s in sinks) try { s(error, source, tags) } catch (_: Throwable) { }
    }
}
