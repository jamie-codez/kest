package io.kest.events

import kotlin.test.*

class EventEmitterTest {
    @Test fun `* matches one segment and ** matches any number of them`() {
        val emitter = EventEmitter(null)
        val seen = mutableListOf<String>()
        emitter.on("order.*") { seen += "one:$it" }
        emitter.on("order.**") { seen += "many:$it" }
        emitter.emit("order.paid", "p")
        emitter.emit("order.item.added", "i")
        assertEquals(listOf("one:p", "many:p", "many:i"), seen)
    }

    @Test fun `emit reports whether any listener matched`() {
        val emitter = EventEmitter(null)
        assertFalse(emitter.emit("nobody.home"))
        emitter.on("nobody.home") {}
        assertTrue(emitter.emit("nobody.home"))
        assertEquals(1, emitter.listenerCount("nobody.home"))
    }
}
