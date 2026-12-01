package io.kest.websocket

import kotlin.test.*

class SocketIoOptionsTest {
    @Test fun `the defaults match the Socket IO server the clients expect`() {
        val options = SocketIoOptions()
        assertEquals("/socket.io", options.path)
        assertEquals(25_000L, options.pingIntervalMs)
        assertEquals(20_000L, options.pingTimeoutMs)
    }

    @Test fun `the path and the heartbeat can be changed`() {
        val options = SocketIoOptions().apply { path = "/realtime"; pingIntervalMs = 5_000L }
        assertEquals("/realtime", options.path)
        assertEquals(5_000L, options.pingIntervalMs)
    }
}
