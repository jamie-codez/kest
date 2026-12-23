package io.kest.core

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap

enum class LogLevel { VERBOSE, DEBUG, LOG, WARN, ERROR, FATAL }

/** Where log lines go. Replace [Logging.sink] to ship logs elsewhere (a file, a collector...). The default is [ConsoleLogger]. */
fun interface LogSink { fun write(level: LogLevel, context: String, message: String, error: Throwable?) }

/**
 * Logging settings, like the options of NestJS `new ConsoleLogger({ ... })` and `app.useLogger(...)`:
 * ```
 * Logging.configure { level = LogLevel.DEBUG; prefix = "Shop"; json = false }
 * Logging.sink = MyFileSink()                     // or Logging.sink = ConsoleLogger(json = true)
 * ```
 */
object Logging {
    /** The lowest level shown. `LogLevel.LOG` is the default, as in NestJS; `ERROR` shows only errors and fatals. */
    @Volatile var level: LogLevel = LogLevel.LOG
    @Volatile var sink: LogSink = ConsoleLogger()

    /** Changes the console logger in place: `Logging.configure { colors = false; json = true }`. Replaces [sink] with a new [ConsoleLogger] built from these settings. */
    fun configure(block: ConsoleLogger.Settings.() -> Unit) {
        val s = ConsoleLogger.Settings().apply(block)
        s.level?.let { level = it }
        sink = ConsoleLogger(s.prefix, s.colors, s.json, s.timestamp, s.pid, s.timeDiff)
    }
}

/**
 * The console output, in the layout NestJS prints:
 *
 * ```
 * [Kest] 12345  - 11/12/2026, 10:15:30 AM     LOG [RouterExplorer] Mapped {/users, GET} route +2ms
 * [Kest] 12345  - 11/12/2026, 10:15:31 AM    WARN [UserService] Cache is cold +1203ms
 * [Kest] 12345  - 11/12/2026, 10:15:32 AM   ERROR [OrderService] Payment failed
 * java.lang.IllegalStateException: ...
 * ```
 *
 * Colours follow the level, as in NestJS: LOG green, WARN yellow, ERROR red, FATAL bold red, DEBUG magenta, VERBOSE cyan; the `[Kest]` prefix and pid are green, the context is yellow,
 * and the `+Nms` since the previous message of the same context is yellow. They switch on when a terminal is attached or `TERM` names one (see [colorsFrom]);
 * `NO_COLOR` and `TERM=dumb` switch them off. Force them with `FORCE_COLOR=1` or `-Dkest.log.colors=true`, and force them off with `-Dkest.log.colors=false`.
 * With `json = true` every message is one JSON object per line, for log collectors.
 */
class ConsoleLogger @JvmOverloads constructor(
    private val prefix: String = "Kest",
    colors: Boolean? = null,
    private val json: Boolean = false,
    private val timestamp: Boolean = true,
    private val pid: Boolean = true,
    private val timeDiff: Boolean = true,
) : LogSink {
    class Settings {
        var prefix = "Kest"
        /** null decides from the environment, see [ConsoleLogger]. */
        var colors: Boolean? = null
        var json = false
        var timestamp = true
        var pid = true
        var timeDiff = true
        var level: LogLevel? = null
    }

    private val color: Boolean = colors ?: autoColors()
    private val time = DateTimeFormatter.ofPattern("MM/dd/yyyy, hh:mm:ss a")
    private val last = ConcurrentHashMap<String, Long>()
    private val processId = ProcessHandle.current().pid()

    private fun paint(code: String, text: String) = if (color) "\u001B[${code}m$text\u001B[39m" else text
    private fun bold(text: String) = if (color) "\u001B[1m$text\u001B[22m" else text

    private fun levelColor(level: LogLevel) = when (level) {
        LogLevel.LOG -> "32"; LogLevel.WARN -> "33"; LogLevel.ERROR -> "31"; LogLevel.FATAL -> "31"; LogLevel.DEBUG -> "35"; LogLevel.VERBOSE -> "36"
    }

    override fun write(level: LogLevel, context: String, message: String, error: Throwable?) {
        val out = if (level >= LogLevel.WARN) System.err else System.out
        if (json) { out.println(jsonLine(level, context, message, error)); return }
        val now = System.currentTimeMillis()
        val diff = if (timeDiff) last.put(context, now)?.let { " " + paint("33", "+${now - it}ms") } ?: "" else ""
        val label = level.name.padStart(7)
        val colored = paint(levelColor(level), label)
        val text = paint(levelColor(level), message).let { if (level == LogLevel.FATAL) bold(it) else it }
        val line = buildString {
            append(paint("32", "[$prefix]"))
            if (pid) append(' ').append(paint("32", processId.toString())).append("  -")
            if (timestamp) append(' ').append(LocalDateTime.now().format(time))
            append(' ').append(colored).append(' ').append(if (context.isEmpty()) "" else paint("33", "[$context] ")).append(text).append(diff)
        }
        out.println(line)
        error?.let { e -> val trace = java.io.StringWriter().also { e.printStackTrace(java.io.PrintWriter(it)) }.toString().trimEnd(); out.println(if (color) paint("31", trace) else trace) }
    }

    private fun jsonLine(level: LogLevel, context: String, message: String, error: Throwable?): String =
        Json.stringify(linkedMapOf<String, Any?>("level" to level.name.lowercase(), "pid" to processId, "timestamp" to System.currentTimeMillis(), "message" to message,
            "context" to context.ifEmpty { null }, "error" to error?.let { mapOf("type" to it.javaClass.name, "message" to it.message, "stack" to it.stackTraceToString()) }).filterValues { it != null })

    companion object {
        private fun autoColors(): Boolean = colorsFrom(
            property = System.getProperty("kest.log.colors"),
            noColor = System.getenv("NO_COLOR") != null,
            forceColor = System.getenv("FORCE_COLOR")?.let { it.isNotEmpty() && it != "0" } == true,
            term = System.getenv("TERM"),
            hasConsole = consoleAttached(),
        )

        /**
         * The colour decision, in this order: `-Dkest.log.colors`, then `NO_COLOR`, then `FORCE_COLOR`. Otherwise colours are on when a
         * terminal is attached, or when `TERM` names one. `TERM` matters because build tools (Gradle `run`, IDE run windows) pipe the
         * application's output, so Java reports no console even in a terminal; the terminal that started the build still sets `TERM`.
         * `TERM=dumb` turns colours off.
         */
        internal fun colorsFrom(property: String?, noColor: Boolean, forceColor: Boolean, term: String?, hasConsole: Boolean): Boolean {
            property?.let { return it.equals("true", true) }
            if (noColor) return false
            if (forceColor) return true
            if (term == "dumb") return false
            return !term.isNullOrEmpty() || hasConsole
        }

        /** True when stdin and stdout are a terminal. From Java 22 `System.console()` is non-null even when piped, so `isTerminal()` decides there. */
        private fun consoleAttached(): Boolean {
            val console = System.console() ?: return false
            return try { console.javaClass.getMethod("isTerminal").invoke(console) as Boolean } catch (e: ReflectiveOperationException) { true }
        }
    }
}

/**
 * NestJS `Logger`. One per class, named after it:
 * ```
 * @Injectable class UserService { private val log = Logger(UserService::class.java) ... log.log("created $id"); log.error("failed", e) }
 * ```
 * Java: `Logger.of(UserService.class)`.
 */
class Logger @JvmOverloads constructor(private val context: String = "") {
    constructor(type: Class<*>) : this(type.simpleName)
    constructor(type: kotlin.reflect.KClass<*>) : this(type.simpleName ?: "")

    fun verbose(message: String) = emit(LogLevel.VERBOSE, message, null)
    fun debug(message: String) = emit(LogLevel.DEBUG, message, null)
    fun log(message: String) = emit(LogLevel.LOG, message, null)
    fun warn(message: String) = emit(LogLevel.WARN, message, null)
    @JvmOverloads fun error(message: String, error: Throwable? = null) = emit(LogLevel.ERROR, message, error)
    /** An error the application cannot recover from. */
    @JvmOverloads fun fatal(message: String, error: Throwable? = null) = emit(LogLevel.FATAL, message, error)

    private fun emit(level: LogLevel, message: String, error: Throwable?) {
        if (level >= Logging.level) Logging.sink.write(level, context, message, error)
    }

    companion object {
        @JvmStatic fun of(type: Class<*>) = Logger(type)

        /** NestJS `Logger.overrideLogger` / `app.useLogger(...)`: send every message to [sink] (or turn logging off with `Logging.level`... or a no-op sink). */
        @JvmStatic fun overrideLogger(sink: LogSink) { Logging.sink = sink }
    }
}
