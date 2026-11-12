package parity

import io.kest.core.*
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import kotlin.test.*

class LoggerTest {
    private fun capture(block: () -> Unit): Pair<String, String> {
        val o = System.out; val e = System.err; val out = ByteArrayOutputStream(); val err = ByteArrayOutputStream()
        System.setOut(PrintStream(out, true)); System.setErr(PrintStream(err, true))
        try { block() } finally { System.setOut(o); System.setErr(e) }
        return out.toString() to err.toString()
    }

    @Test fun `the console logger prints the NestJS layout with a colour per level`() {
        val before = Logging.sink; val level = Logging.level
        try {
            Logging.sink = ConsoleLogger(colors = true); Logging.level = LogLevel.VERBOSE
            val log = Logger("UserService")
            val (out, err) = capture { log.log("created"); log.debug("detail"); log.verbose("chatty"); log.warn("cold"); log.error("failed", IllegalStateException("boom")); log.fatal("down") }
            assertTrue(Regex("\u001B\\[32m\\[Kest]\u001B\\[39m \u001B\\[32m\\d+\u001B\\[39m  - \\d\\d/\\d\\d/\\d{4}, \\d\\d:\\d\\d:\\d\\d [AP]M ").containsMatchIn(out), "green [Kest] prefix and pid, then the timestamp: $out")
            assertTrue("\u001B[32m    LOG\u001B[39m \u001B[33m[UserService] \u001B[39m\u001B[32mcreated\u001B[39m" in out, "LOG is green, the context yellow: $out")
            assertTrue("\u001B[35m  DEBUG\u001B[39m" in out && "\u001B[36mVERBOSE\u001B[39m" in out, "DEBUG magenta, VERBOSE cyan")
            assertTrue("\u001B[33m   WARN\u001B[39m" in err && "\u001B[31m  ERROR\u001B[39m" in err && "\u001B[31m  FATAL\u001B[39m" in err, "WARN yellow, ERROR and FATAL red, on stderr: $err")
            assertTrue("IllegalStateException: boom" in err, "the stack trace follows an error")
            assertTrue(Regex("\u001B\\[33m\\+\\d+ms\u001B\\[39m").containsMatchIn(out), "the time since the previous message of the same context, in yellow")
        } finally { Logging.sink = before; Logging.level = level }
    }

    @Test fun `plain output without colours, the minimum level, JSON mode, and a custom prefix`() {
        val before = Logging.sink; val level = Logging.level
        try {
            Logging.configure { colors = false; prefix = "Shop"; timeDiff = false }
            val log = Logger(String::class)
            val (plain, _) = capture { log.log("hello") }
            assertFalse('\u001B' in plain); assertTrue(plain.startsWith("[Shop] "), plain); assertTrue("    LOG [String] hello" in plain, plain)
            Logging.level = LogLevel.ERROR
            val (quiet, _) = capture { log.log("hidden"); log.warn("hidden too") }
            assertEquals("", quiet, "below the minimum level nothing is printed")
            Logging.level = LogLevel.LOG
            Logging.sink = ConsoleLogger(json = true)
            val (json, jsonErr) = capture { log.log("as json"); log.error("bad", RuntimeException("x")) }
            val line = Json.parseObject(json.trim()); assertEquals("log", line["level"]); assertEquals("as json", line["message"]); assertEquals("String", line["context"]); assertNotNull(line["pid"]); assertNotNull(line["timestamp"])
            val err = Json.parseObject(jsonErr.trim()); assertEquals("error", err["level"]); assertEquals("x", (err["error"] as Map<*, *>)["message"])
            // a custom sink receives everything, like Logger.overrideLogger
            val seen = ArrayList<String>(); Logger.overrideLogger { l, c, m, _ -> seen += "$l:$c:$m" }
            Logger("A").warn("w"); Logger("B").fatal("f"); assertEquals(listOf("WARN:A:w", "FATAL:B:f"), seen)
        } finally { Logging.sink = before; Logging.level = level }
    }

    @Test fun `starting an application logs the way NestJS does`() {
        val before = Logging.sink
        val lines = ArrayList<String>()
        Logging.sink = LogSink { _, c, m, _ -> lines += "$c|$m" }
        try {
            val app = Kest.run<AsyncModule> { provide<Greeting> { Greeting("x") }; provide<Clock2> { Clock2("c") } }
            app.close()
        } finally { Logging.sink = before }
        assertEquals("KestFactory|Starting Kest application...", lines.first())
        assertTrue(lines.any { it == "InstanceLoader|AsyncModule dependencies initialized" }, lines.toString())
        assertTrue(lines.last().startsWith("KestApplication|AsyncModule started"), lines.toString())
    }
}
