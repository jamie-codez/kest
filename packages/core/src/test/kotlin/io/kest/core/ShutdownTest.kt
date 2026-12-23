package io.kest.core

import kotlin.test.*

class ShutdownTest {
    @Test fun `a signal exits with 128 plus its number, and says whether it was an interrupt or a terminate`() {
        val interrupt = StopReason.Signal("SIGINT", 2)
        assertEquals(130, interrupt.exitCode)
        assertEquals("interrupted by SIGINT (Ctrl+C)", interrupt.describe())

        val terminate = StopReason.Signal("SIGTERM", 15)
        assertEquals(143, terminate.exitCode)
        assertEquals("terminated by SIGTERM", terminate.describe())
    }

    @Test fun `a failure of the main thread exits with 1 and names the exception`() {
        val failure = StopReason.Failure("main", IllegalStateException("database is down"))
        assertEquals(1, failure.exitCode)
        assertEquals("failed: uncaught exception in thread 'main': java.lang.IllegalStateException: database is down", failure.describe())
    }

    @Test fun `the shutdown deadline is in seconds, and only a finite time of at least 1 ms is used`() {
        assertEquals(2000L, Shutdown.timeoutMillis("2"))
        // zero, negative, NaN, sub-millisecond, not a number, and unset all fall back to 8 seconds
        assertEquals(8000L, Shutdown.timeoutMillis("0"))
        assertEquals(8000L, Shutdown.timeoutMillis("-1"))
        assertEquals(8000L, Shutdown.timeoutMillis("NaN"))
        assertEquals(8000L, Shutdown.timeoutMillis("0.0001"))
        assertEquals(8000L, Shutdown.timeoutMillis("abc"))
        assertEquals(8000L, Shutdown.timeoutMillis(null))
    }

    @Test fun `a normal stop does not claim an exit code the JVM does not report`() {
        assertNull(StopReason.Normal.exitCode)
        assertTrue(StopReason.Normal.describe().contains("System.exit"))
    }

    @Test fun `colours follow the explicit switches first, then the terminal`() {
        fun colors(property: String? = null, noColor: Boolean = false, force: Boolean = false, term: String? = null, console: Boolean = false) =
            ConsoleLogger.colorsFrom(property, noColor, force, term, console)

        // the -D property wins over everything
        assertFalse(colors(property = "false", force = true, term = "xterm"))
        assertTrue(colors(property = "TRUE", noColor = true))

        // NO_COLOR beats FORCE_COLOR and a terminal
        assertFalse(colors(noColor = true, force = true, term = "xterm-256color", console = true))

        // FORCE_COLOR turns colours on for a pipe, as a build tool gives
        assertTrue(colors(force = true))

        // a terminal type is enough: Gradle `run` and IDE run windows pipe the output, so there is no Java console
        assertTrue(colors(term = "xterm-256color", console = false))

        // a real console with no TERM still gets colours
        assertTrue(colors(term = null, console = true))

        // a dumb terminal or a plain pipe gets none
        assertFalse(colors(term = "dumb", console = true))
        assertFalse(colors(term = null, console = false))
        assertFalse(colors(term = "", console = false))
    }
}
