package io.kest.queue.redis

import io.kest.queue.JobRecord
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import kotlin.test.*

/** Runs against a Redis on localhost:6379 and skips itself when none is listening. */
class RedisQueueStoreTest {
    private fun reachable(port: Int) = try { Socket().use { it.connect(InetSocketAddress("localhost", port), 300) }; true } catch (_: Exception) { false }

    @Test fun `a job goes in and comes out of its queue`() {
        assumeTrue(reachable(6379), "Redis is not running on localhost:6379")
        val store = RedisQueueStore("localhost", 6379, prefix = "test:${UUID.randomUUID()}")
        try {
            store.enqueue(JobRecord(id = "job-1", queue = "emails", name = "welcome", dataJson = "{}", attempts = 1, backoffMs = 0, exponential = false, priority = 0, runAt = 0))
            assertEquals("job-1", store.take("emails", 1_000)?.id)
            assertNull(store.take("emails", 100), "nothing else is waiting")
        } finally {
            store.flush()
        }
    }
}
