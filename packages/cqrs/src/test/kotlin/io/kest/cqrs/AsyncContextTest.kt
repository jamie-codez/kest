package io.kest.cqrs

import kotlin.test.*

class AsyncContextTest {
    // a plain class, so two instances with the same contents are still two messages
    class Message(val id: String)

    @Test fun `a context is attached by identity, not by equality`() {
        val context = AsyncContext()
        val first = Message("a")
        val equal = Message("a")
        context.attachTo(first)
        assertSame(context, AsyncContext.of(first))
        assertTrue(AsyncContext.isAttached(first))
        assertNull(AsyncContext.of(equal), "an equal message is a different message")
    }

    @Test fun `merge copies the context of one message onto another`() {
        val context = AsyncContext()
        val event = Message("event")
        val command = Message("command")
        context.attachTo(event)
        AsyncContext.merge(event, command)
        assertSame(context, AsyncContext.of(command))

        val untouched = Message("untouched")
        AsyncContext.merge(Message("no context"), untouched)
        assertNull(AsyncContext.of(untouched))
    }
}
