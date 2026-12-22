package io.kest.http

import kotlin.test.*

class LogSafeTest {
    @Test fun `ordinary request text is logged as it is`() {
        assertEquals("/orders/42?sort=asc", logSafe("/orders/42?sort=asc"))
    }

    @Test fun `line breaks and control characters cannot start a new log entry`() {
        assertEquals("/a\\nFAKE LOG", logSafe("/a\nFAKE LOG"))
        assertEquals("/a\\rb\\tc\\u001b[31m", logSafe("/a\rb\tc\u001b[31m"))
        assertEquals("/x\\u007f", logSafe("/x\u007f"))
        assertEquals("/a\\u0085b\\u2028c\\u2029d", logSafe("/a\u0085b\u2028c\u2029d"))
        assertEquals("/x\\u009fy", logSafe("/x\u009fy"))
    }
}
