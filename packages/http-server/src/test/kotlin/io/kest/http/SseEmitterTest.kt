package io.kest.http

import java.io.ByteArrayOutputStream
import kotlin.test.*

class SseEmitterTest {
    private fun wire(event: ServerSentEvent): String {
        val out = ByteArrayOutputStream()
        SseEmitter(object : StreamSink {
            override fun write(bytes: ByteArray) { out.write(bytes) }
            override fun flush() {}
        }).send(event)
        return out.toString(Charsets.UTF_8.name())
    }

    @Test fun `a line of data ends at a newline, a carriage return or a CRLF`() {
        assertEquals("data: a\ndata: b\ndata: c\ndata: d\n\n", wire(ServerSentEvent("a\nb\rc\r\nd")))
    }

    @Test fun `text with a carriage return cannot start a new event`() {
        // the browser reads a bare CR as a line break: the text must stay inside one data field
        assertEquals("data: hi\ndata: id: 99\n\n", wire(ServerSentEvent("hi\rid: 99")))
    }
}
