package io.kest.opentelemetry

import kotlin.test.*

class TracingTest {
    @Test fun `a span gives back what its block returns, and runs inside a trace`() {
        val tracing = Tracing.create { serviceName = "orders-test" }
        try {
            var traceId: String? = null
            val result = tracing.span("charge") {
                traceId = tracing.currentTraceId()
                42
            }
            assertEquals(42, result)
            assertNotNull(traceId)
            assertEquals(32, traceId!!.length, "a trace id is 32 hex characters")
        } finally {
            tracing.close()
        }
    }

    @Test fun `there is no trace outside a span`() {
        val tracing = Tracing.create { serviceName = "orders-test" }
        try {
            assertNull(tracing.currentTraceId())
        } finally {
            tracing.close()
        }
    }
}
