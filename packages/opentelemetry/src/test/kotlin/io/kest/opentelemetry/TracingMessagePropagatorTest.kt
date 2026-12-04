package io.kest.opentelemetry

import io.kest.microservices.MessagePropagator
import kotlin.test.*

class TracingMessagePropagatorTest {
    @Test fun `the sender puts the trace id in the message headers`() {
        val tracing = Tracing.create { serviceName = "orders-test" }
        try {
            val propagator: MessagePropagator = TracingMessagePropagator(tracing)
            val headers = mutableMapOf<String, String>()
            var traceId: String? = null
            tracing.span("send") {
                traceId = tracing.currentTraceId()
                propagator.inject(headers)
            }
            val traceparent = headers["traceparent"]
            assertNotNull(traceparent, "a traceparent header is added")
            assertTrue(traceparent.contains(traceId!!), "the header carries the sender's trace id: $traceparent")
        } finally {
            tracing.close()
        }
    }

    @Test fun `the receiver runs the handler in the sender's trace`() {
        val sender = Tracing.create { serviceName = "orders-test" }
        val receiver = Tracing.create { serviceName = "billing-test" }
        try {
            val headers = mutableMapOf<String, String>()
            var senderTrace: String? = null
            sender.span("send") {
                senderTrace = sender.currentTraceId()
                TracingMessagePropagator(sender).inject(headers)
            }
            var handlerTrace: String? = null
            val result = TracingMessagePropagator(receiver).wrap(headers) {
                handlerTrace = receiver.currentTraceId()
                "handled"
            }
            assertEquals("handled", result, "wrap gives back what the handler returns")
            assertEquals(senderTrace, handlerTrace, "the handler is in the trace the message came from")
        } finally {
            sender.close(); receiver.close()
        }
    }

    @Test fun `a message without a trace starts a new one`() {
        val receiver = Tracing.create { serviceName = "billing-test" }
        try {
            var handlerTrace: String? = null
            TracingMessagePropagator(receiver).wrap(emptyMap()) { handlerTrace = receiver.currentTraceId() }
            assertNotNull(handlerTrace, "the handler still runs in a trace of its own")
        } finally {
            receiver.close()
        }
    }
}
