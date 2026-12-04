package io.kest.opentelemetry

import io.kest.microservices.MessagePropagator
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.context.Context
import io.opentelemetry.context.propagation.TextMapGetter
import io.opentelemetry.context.propagation.TextMapSetter

/**
 * Carries the W3C trace context through message brokers: a `traceparent` header goes out with every request and event, and the
 * receiving side runs each handler in a consumer span that is a child of the sender's span, so one trace covers both services.
 *
 * `ClientsModule.register { propagate(TracingMessagePropagator(tracing)) }` on the sending side; `microservice(transport, propagators = listOf(...))` on the receiving side.
 */
class TracingMessagePropagator(private val tracing: Tracing) : MessagePropagator {
    private val propagator get() = tracing.openTelemetry.propagators.textMapPropagator

    override fun inject(headers: MutableMap<String, String>) {
        propagator.inject(Context.current(), headers, TextMapSetter { carrier, key, value -> carrier!![key] = value })
    }

    override fun <T> wrap(headers: Map<String, String>, block: () -> T): T {
        val parent = propagator.extract(Context.current(), headers, MapGetter)
        val span = tracing.tracer.spanBuilder("message receive").setParent(parent).setSpanKind(SpanKind.CONSUMER).startSpan()
        val scope = span.makeCurrent()
        try {
            return block()
        } catch (e: Throwable) {
            span.recordException(e); span.setStatus(StatusCode.ERROR, e.message ?: e.javaClass.simpleName); throw e
        } finally {
            scope.close(); span.end()
        }
    }

    private object MapGetter : TextMapGetter<Map<String, String>> {
        override fun keys(carrier: Map<String, String>): Iterable<String> = carrier.keys
        override fun get(carrier: Map<String, String>?, key: String): String? = carrier?.get(key)
    }
}
