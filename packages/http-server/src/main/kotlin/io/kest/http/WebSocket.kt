package io.kest.http

/** One WebSocket connection, as the engine sees it. */
interface WebSocketSession {
    val id: String
    /** The HTTP request that opened the connection (query string, headers, cookies). */
    val handshake: HttpRequest
    fun send(text: String)
    fun close(code: Int = 1000, reason: String = "")
    val isOpen: Boolean
}

/** Receives a connection's life cycle. The engine calls these one at a time per connection, in order. */
interface WebSocketHandler {
    fun onOpen(session: WebSocketSession) {}
    fun onMessage(session: WebSocketSession, text: String)
    fun onClose(session: WebSocketSession) {}
}
