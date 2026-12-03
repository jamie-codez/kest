package plat.docs

import io.kest.config.ConfigModule
import io.kest.config.ConfigService
import io.kest.core.Injectable
import io.kest.core.Module
import io.kest.json.jackson.JacksonJsonModule
import io.kest.queue.*
import io.kest.queue.redis.RedisQueueStore
import io.kest.testing.Testing
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.Socket
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

// The examples in website/content/messaging/queues.mdx, run as tests.

data class WelcomeJob(val to: String = "", val name: String = "")

@Injectable
@Processor("emails", concurrency = 2, limitMax = 50, limitPerMillis = 1000)     // 2 at a time, at most 50 starts per second
class EmailWorker {
    companion object {
        val sent: MutableList<String> = CopyOnWriteArrayList()
        val flakyTries = AtomicInteger()
    }
    @Process("welcome") fun welcome(job: WelcomeJob) { sent += job.to }
    @Process("flaky") fun flaky(job: WelcomeJob) { if (flakyTries.incrementAndGet() < 3) error("SMTP timeout"); sent += "flaky ${job.to}" }
    @Process("*") fun other(data: Map<String, Any?>, record: JobRecord) { sent += "other ${record.name}" }
}

@Injectable
class Signup(private val queues: QueueService) {
    fun welcome(email: String, name: String): String = queues.queue("emails").add("welcome", WelcomeJob(email, name))

    fun welcomeLater(email: String): String = queues.queue("emails").add("welcome", WelcomeJob(email, ""),
        JobOptions(delay = Duration.ofMinutes(10), attempts = 3, backoff = Duration.ofSeconds(5), exponentialBackoff = true, priority = 5))

    fun flaky(email: String): String = queues.queue("emails").add("flaky", WelcomeJob(email, ""), JobOptions(attempts = 3, backoff = Duration.ofMillis(10)))

    fun cleanupEvery(interval: Duration): String = queues.queue("maintenance").add("cleanup", null, JobOptions(repeat = Repeat.every(interval)))
}

@Injectable
@Processor("maintenance")
class MaintenanceWorker {
    companion object { val cleanups = AtomicInteger() }
    @Process("cleanup") fun cleanup() { cleanups.incrementAndGet() }
}

@Module(imports = [JacksonJsonModule::class], providers = [EmailWorker::class, MaintenanceWorker::class, Signup::class]) class QueueDocsModule

/** A custom store is a [QueueStore]: this one delegates everything and records the names of the jobs it is given. */
class AuditedStore(private val inner: QueueStore) : QueueStore by inner {
    val audited: MutableList<String> = CopyOnWriteArrayList()
    override fun enqueue(job: JobRecord) { audited += job.name; inner.enqueue(job) }
}

class QueueDocsTest {
    private fun waitFor(timeoutMs: Long = 8000, cond: () -> Boolean) { val end = System.currentTimeMillis() + timeoutMs; while (!cond() && System.currentTimeMillis() < end) Thread.sleep(20) }

    @Test fun `jobs run in memory by default, through the processor for their name`() {
        EmailWorker.sent.clear()
        Testing.createModule<QueueDocsModule> { import(QueueModule.forRoot()) }.use { m ->
            m.get<Signup>().welcome("ann@example.com", "Ann")
            waitFor { "ann@example.com" in EmailWorker.sent }
            assertEquals(listOf("ann@example.com"), EmailWorker.sent.toList())
        }
    }

    @Test fun `a failing job is retried with backoff, and the events and counts show it`() {
        EmailWorker.sent.clear(); EmailWorker.flakyTries.set(0)
        Testing.createModule<QueueDocsModule> { import(QueueModule.forRoot()) }.use { m ->
            val queue = m.get<QueueService>().queue("emails")
            val retries = CopyOnWriteArrayList<String>()
            queue.on("retrying") { job, _ -> retries += job.name }
            m.get<Signup>().flaky("bo@example.com")
            waitFor { "flaky bo@example.com" in EmailWorker.sent }
            assertEquals(3, EmailWorker.flakyTries.get(), "failed twice, succeeded on the third try")
            assertEquals(2, retries.size, "two retries were announced")
            assertTrue(queue.counts().failed == 0L, "the job completed, so nothing failed for good")
        }
    }

    @Test fun `a delayed job with a priority waits in the delayed set`() {
        Testing.createModule<QueueDocsModule> { import(QueueModule.forRoot()) }.use { m ->
            val queue = m.get<QueueService>().queue("emails")
            m.get<Signup>().welcomeLater("cy@example.com")
            assertEquals(1L, queue.counts().delayed, "not due for ten minutes")
        }
    }

    @Test fun `a repeatable job returns the key that stops it`() {
        MaintenanceWorker.cleanups.set(0)
        Testing.createModule<QueueDocsModule> { import(QueueModule.forRoot()) }.use { m ->
            val key = m.get<Signup>().cleanupEvery(Duration.ofMillis(50))
            assertNotNull(key)
            waitFor { MaintenanceWorker.cleanups.get() >= 2 }
            assertTrue(MaintenanceWorker.cleanups.get() >= 2, "it runs again and again")
            m.get<QueueService>().queue("maintenance").removeRepeatable(key)
        }
    }

    @Test fun `a custom store wraps another store`() {
        EmailWorker.sent.clear()
        val audited = AuditedStore(InMemoryQueueStore())
        Testing.createModule<QueueDocsModule> { import(QueueModule.forRoot { store = audited }) }.use { m ->
            m.get<Signup>().welcome("di@example.com", "Di")
            waitFor { "di@example.com" in EmailWorker.sent }
        }
        assertEquals(listOf("welcome"), audited.audited.toList())
    }

    private fun up(port: Int) = try { Socket().use { it.connect(InetSocketAddress("localhost", port), 400); true } } catch (e: Exception) { false }

    @Test fun `the Redis store shares jobs between instances`() {
        val port = 56379
        assumeTrue(up(port), "Redis is not running on $port (tools/test-infra.sh up)")
        val prefix = "docs-queue-${System.nanoTime()}"
        EmailWorker.sent.clear()
        val store = RedisQueueStore("localhost", port, prefix)
        try {
            Testing.createModule<QueueDocsModule> { import(QueueModule.forRoot { this.store = store }) }.use { m ->
                m.get<Signup>().welcome("red@example.com", "Red")
                waitFor { "red@example.com" in EmailWorker.sent }
                assertEquals(listOf("red@example.com"), EmailWorker.sent.toList())
            }
        } finally {
            // the module closed the store already: the cleanup must not fail on a closed pool
            runCatching { store.flush() }; runCatching { store.close() }
        }
    }

    @Test fun `the configured Redis store from the docs compiles`() {
        // the forRootAsync form from the docs: the values come from configuration
        assertNotNull(ConfigModule.forRoot())
        val module = QueueModule.forRootAsync<ConfigService> { config ->
            store = RedisQueueStore(config.getOrThrow<String>("REDIS_HOST"), config.getOrThrow<Int>("REDIS_PORT"), "shop:queue")
        }
        assertNotNull(module)
    }
}
