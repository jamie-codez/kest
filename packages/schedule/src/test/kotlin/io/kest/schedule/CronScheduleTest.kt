package io.kest.schedule

import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlin.test.*

class CronScheduleTest {
    private fun at(day: Int, hour: Int, minute: Int) = ZonedDateTime.of(2026, 12, day, hour, minute, 0, 0, ZoneOffset.UTC)

    @Test fun `a weekday schedule skips the weekend`() {
        // 4 December 2026 is a Friday and 7 December a Monday.
        val next = CronSchedule("0 0 9 * * MON-FRI").next(at(4, 10, 0))
        assertEquals(at(7, 9, 0).toInstant(), next?.toInstant())
    }

    @Test fun `a step expression fires on the next multiple`() {
        val next = CronSchedule("0 */5 * * * *").next(at(4, 10, 1))
        assertEquals(at(4, 10, 5).toInstant(), next?.toInstant())
    }

    @Test fun `a built-in expression parses`() {
        assertNotNull(CronSchedule(CronExpression.EVERY_HOUR).next(at(4, 10, 30)))
    }

    @Test fun `text that is not a cron expression is refused`() {
        assertFails { CronSchedule("every tuesday") }
    }
}
