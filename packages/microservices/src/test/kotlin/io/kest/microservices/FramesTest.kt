package io.kest.microservices

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.test.*

class FramesTest {
    @Test fun `messages are written and read back in order, including non-ASCII text`() {
        val buffer = ByteArrayOutputStream()
        Frames.write(buffer, "first")
        Frames.write(buffer, "second ünïcode")
        val input = BufferedInputStream(ByteArrayInputStream(buffer.toByteArray()))
        assertEquals("first", Frames.read(input))
        assertEquals("second ünïcode", Frames.read(input))
        assertNull(Frames.read(input), "the end of the stream is null")
    }

    @Test fun `an error reply carries its message and status`() {
        val text = Envelope.error("7", "no such pattern", 404)
        assertTrue("404" in text && "no such pattern" in text, text)
    }
}
