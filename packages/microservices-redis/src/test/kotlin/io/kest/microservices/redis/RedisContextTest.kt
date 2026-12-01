package io.kest.microservices.redis

import kotlin.test.*

class RedisContextTest {
    @Test fun `the context names the channel and the reply channel of the message`() {
        val context = RedisContext("orders", "reply-42")
        assertEquals("orders", context.channel)
        assertEquals("reply-42", context.replyTo)
        assertNull(RedisContext("orders", null).replyTo, "an event has no reply channel")
    }
}
