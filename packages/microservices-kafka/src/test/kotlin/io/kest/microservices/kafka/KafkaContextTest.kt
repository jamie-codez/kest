package io.kest.microservices.kafka

import kotlin.test.*

class KafkaContextTest {
    @Test fun `the context names the topic, partition, offset, key and headers of the message`() {
        val context = KafkaContext("orders", 2, 40L, "order-7", mapOf("trace" to "abc"))
        assertEquals("orders", context.topic)
        assertEquals(2, context.partition)
        assertEquals(40L, context.offset)
        assertEquals("order-7", context.key)
        assertEquals("abc", context.headers["trace"])
    }
}
