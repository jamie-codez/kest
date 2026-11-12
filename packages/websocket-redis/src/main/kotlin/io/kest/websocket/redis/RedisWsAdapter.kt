package io.kest.websocket.redis

import io.kest.core.Logger
import io.kest.websocket.WsAdapter
import redis.clients.jedis.Jedis
import redis.clients.jedis.JedisPool
import redis.clients.jedis.JedisPubSub

/**
 * Shares WebSocket broadcasts between instances through a Redis channel, so a message sent on one instance reaches clients connected to any other:
 * ```
 * app.http(adapter) { useWebSockets() }
 * app.get<WsServer>().useAdapter(RedisWsAdapter("redis.internal", 6379))
 * ```
 * It carries `broadcast` and `to(room).emit`. Sending to one client (`client.send`) stays on the instance that holds the connection, and rooms and client lists are per instance
 * (a client joins a room on the instance it is connected to; `to("room").emit` from any instance reaches the members on every instance).
 * Delivery is at most once: a message published while an instance is disconnected from Redis is lost for it. The subscriber reconnects by itself.
 */
class RedisWsAdapter(private val pool: JedisPool, private val channel: String = "kest:ws") : WsAdapter {
    constructor(host: String = "localhost", port: Int = 6379, channel: String = "kest:ws") : this(JedisPool(host, port), channel)

    private val log = Logger("RedisWsAdapter")
    @Volatile private var running = true
    @Volatile private var pubsub: JedisPubSub? = null
    @Volatile private var conn: Jedis? = null
    private var thread: Thread? = null

    override fun publish(message: String) { try { pool.resource.use { it.publish(channel, message) } } catch (e: Exception) { log.error("Could not publish to Redis: ${e.message}") } }

    override fun subscribe(onMessage: (String) -> Unit) {
        thread = Thread({
            while (running) {
                try {
                    pool.resource.use { jedis ->
                        conn = jedis
                        val ps = object : JedisPubSub() { override fun onMessage(ch: String, message: String) { try { onMessage(message) } catch (e: Exception) { log.error("Handling a message failed: $e") } } }
                        pubsub = ps
                        jedis.subscribe(ps, channel)               // blocks until unsubscribed or the connection drops
                    }
                } catch (e: Exception) { if (running) log.error("Redis subscription lost (${e.message}); retrying") }
                if (running) try { Thread.sleep(1000) } catch (_: InterruptedException) { return@Thread }
            }
        }, "kest-ws-redis").also { it.isDaemon = true; it.start() }
    }

    override fun close() { running = false; try { pubsub?.unsubscribe() } catch (_: Exception) {}; thread?.interrupt(); pool.close() }
}
