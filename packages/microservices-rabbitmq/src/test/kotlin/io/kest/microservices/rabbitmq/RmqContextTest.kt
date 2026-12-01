package io.kest.microservices.rabbitmq

import kotlin.test.*

class RmqContextTest {
    @Test fun `the context names the queue, delivery tag, redelivery flag and message id`() {
        val context = RmqContext("invoices", 9L, redelivered = true, messageId = "m-1")
        assertEquals("invoices", context.queue)
        assertEquals(9L, context.deliveryTag)
        assertTrue(context.redelivered)
        assertEquals("m-1", context.messageId)
    }
}
