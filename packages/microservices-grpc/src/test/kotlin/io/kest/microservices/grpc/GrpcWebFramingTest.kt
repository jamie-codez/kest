package io.kest.microservices.grpc

import io.grpc.Status
import io.grpc.StatusRuntimeException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertContentEquals

class GrpcWebFramingTest {
    @Test fun `a frame is a flag, the big-endian length, then the payload, and reads back the same`() {
        val payload = "hello".toByteArray()
        val frame = grpcWebFrame(0, payload)
        assertContentEquals(byteArrayOf(0, 0, 0, 0, 5) + payload, frame)
        assertEquals(listOf(payload.toList()), readGrpcWebFrames(frame).map { it.toList() })
        val two = readGrpcWebFrames(grpcWebFrame(0, byteArrayOf(1)) + grpcWebFrame(0, byteArrayOf(2, 3)))
        assertEquals(listOf(listOf<Byte>(1), listOf<Byte>(2, 3)), two.map { it.toList() })
        assertEquals(emptyList(), readGrpcWebFrames(ByteArray(0)), "an empty body is no messages")
    }

    @Test fun `a request frame that is cut short, or is not a data frame, is INVALID_ARGUMENT`() {
        for (bad in listOf(byteArrayOf(0, 0, 0), byteArrayOf(0, 0, 0, 0, 9, 1), grpcWebFrame(0x80, "grpc-status: 0\r\n".toByteArray()))) {
            val e = assertFailsWith<StatusRuntimeException> { readGrpcWebFrames(bad) }
            assertEquals(Status.Code.INVALID_ARGUMENT, e.status.code)
        }
    }

    @Test fun `the trailer carries the status, and a message is percent-encoded outside printable ASCII`() {
        assertEquals("grpc-status: 0\r\n", String(trailer(Status.OK)))
        val text = String(trailer(Status.NOT_FOUND.withDescription("100% café\r\nnext")))
        assertEquals("grpc-status: 5\r\ngrpc-message: 100%25 caf%C3%A9%0D%0Anext\r\n", text)
    }

    @Test fun `grpc-timeout reads its unit, and a malformed one is no deadline`() {
        assertEquals(1_000_000_000L, parseTimeout("1S"))
        assertEquals(300_000_000L, parseTimeout("300m"))
        assertEquals(7_000L, parseTimeout("7u"))
        assertEquals(9L, parseTimeout("9n"))
        assertEquals(120_000_000_000L, parseTimeout("2M"))
        assertEquals(7_200_000_000_000L, parseTimeout("2H"))
        assertNull(parseTimeout("soon"))
        assertNull(parseTimeout("123456789S"), "at most eight digits")
    }
}
