package io.kest.microservices.nats

import kotlin.test.*

class NatsContextTest {
    @Test fun `the context names the subject and the queue group the message was delivered through`() {
        val context = NatsContext("orders.created", "billing")
        assertEquals("orders.created", context.subject)
        assertEquals("billing", context.queue)
        assertNull(NatsContext("orders.created", null).queue, "a message with no queue group has none")
    }
}
