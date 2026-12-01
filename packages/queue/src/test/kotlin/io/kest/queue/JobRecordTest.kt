package io.kest.queue

import java.time.Duration
import kotlin.test.*

class JobRecordTest {
    private val job = JobRecord(
        id = "job-1", queue = "emails", name = "welcome", dataJson = """{"to":"ann@example.com"}""",
        attempts = 3, backoffMs = 1_000, exponential = true, priority = 5, runAt = 0,
    )

    @Test fun `a job survives a round trip through its JSON form`() {
        val back = JobRecord.fromJson(job.toJson())
        assertEquals(job.id, back.id)
        assertEquals(job.queue, back.queue)
        assertEquals(job.name, back.name)
        assertEquals(job.dataJson, back.dataJson)
        assertEquals(job.priority, back.priority)
        assertEquals(job.attempts, back.attempts)
    }

    @Test fun `a retry counts the attempt it made`() {
        assertEquals(1, job.retry().attemptsMade)
    }

    @Test fun `a repeat every interval or on a cron schedule keeps what it was given`() {
        assertEquals(30_000L, Repeat.every(Duration.ofSeconds(30)).everyMillis)
        assertEquals("0 0 9 * * MON-FRI", Repeat.cron("0 0 9 * * MON-FRI").cron)
        assertFails { Repeat.every(Duration.ZERO) }
        assertFails { Repeat.cron("not a schedule") }
    }

    @Test fun `the default job options run once with no delay`() {
        val options = JobOptions()
        assertEquals(1, options.attempts)
        assertEquals(Duration.ZERO, options.delay)
        assertNull(options.repeat)
    }
}
