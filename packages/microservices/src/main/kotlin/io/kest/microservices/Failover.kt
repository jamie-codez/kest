package io.kest.microservices

import java.io.IOException
import java.time.Duration
import java.util.concurrent.TimeoutException

/**
 * A cluster of servers for one service: each call goes to the endpoint that answered last. An endpoint that cannot be connected to is
 * skipped and the next one is tried, in order, round the cluster. When none can be reached the last failure is thrown.
 *
 * Failover is decided before a request is sent (the connection is opened first), so it covers a server that is down or restarting;
 * a request already in flight on a server that dies is answered with that server's failure, and retrying it is the caller's decision.
 *
 * ```
 * ClientsModule.register { client("orders", FailoverClientTransport(listOf(TcpClient("a", 3001), TcpClient("b", 3001)))) }
 * ```
 */
class FailoverClientTransport(private val endpoints: List<ClientTransport>) : ClientTransport {
    init { require(endpoints.isNotEmpty()) { "a cluster needs at least one endpoint" } }

    override val name: String get() = "failover(" + endpoints.joinToString(",") { it.name } + ")"
    @Volatile private var current = 0

    override fun connect() = attempt { it.connect() }

    override fun request(pattern: String, id: String, dataJson: String, timeout: Duration, headers: Map<String, String>): String =
        attempt { it.connect(); it.request(pattern, id, dataJson, timeout, headers) }

    override fun requestStream(pattern: String, id: String, dataJson: String, timeout: Duration, headers: Map<String, String>): Sequence<String> =
        attempt { it.connect(); it.requestStream(pattern, id, dataJson, timeout, headers) }

    override fun publish(pattern: String, dataJson: String, headers: Map<String, String>) = attempt { it.connect(); it.publish(pattern, dataJson, headers) }

    override fun close() { endpoints.forEach { runCatching { it.close() } } }

    private fun <T> attempt(action: (ClientTransport) -> T): T {
        var last: Throwable? = null
        for (offset in endpoints.indices) {
            val index = (current + offset) % endpoints.size
            try {
                val result = action(endpoints[index])
                current = index
                return result
            } catch (e: IOException) {
                last = e
            } catch (e: RuntimeException) {
                // a transport that cannot reach its broker reports it this way (a broker client's connect failure, for one)
                if (e is RpcException || e is TimeoutException) throw e
                last = e
            }
        }
        throw last ?: IllegalStateException("no endpoint answered")
    }
}
