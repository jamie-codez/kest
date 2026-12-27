package io.kest.core

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Why the process is stopping. The shutdown listener logs it with the exit code, so the log says which of these ended the application:
 *
 * * [Signal]: an interrupt (`SIGINT`, Ctrl+C) or a terminate (`SIGTERM`, from `kill`, Docker or Kubernetes).
 * * [Failure]: an exception that ended the main thread. The JVM exits with code 1.
 * * [Normal]: no signal and no failure. `main` returned, or `System.exit` was called; the JVM does not say which, or with what code.
 */
sealed class StopReason {
    /** The code the process ends with, or null when the JVM does not report it. */
    abstract val exitCode: Int?
    abstract fun describe(): String

    /** `SIGINT` is an interrupt and exits with 130; `SIGTERM` is a terminate and exits with 143. */
    class Signal(val name: String, val number: Int) : StopReason() {
        override val exitCode: Int get() = 128 + number
        override fun describe(): String = when (name) {
            "SIGINT" -> "interrupted by SIGINT (Ctrl+C)"
            "SIGTERM" -> "terminated by SIGTERM"
            else -> "stopped by $name"
        }
    }

    class Failure(val thread: String, val cause: Throwable) : StopReason() {
        override val exitCode: Int get() = 1
        override fun describe(): String = "failed: uncaught exception in thread '$thread': $cause"
    }

    object Normal : StopReason() {
        override val exitCode: Int? = null
        override fun describe(): String = "no signal and no failure (main returned, or System.exit was called)"
    }
}

/**
 * The shutdown listener, installed by `Kest.run`. It records how the process is stopping, and when the JVM runs its shutdown hook it logs the
 * reason and the exit code, then closes the application:
 *
 * * An interrupt or terminate signal is recorded, and the JVM is asked to exit with the signal's code, which runs the hook. A second signal
 *   while the shutdown is running stops the process at once.
 * * An exception that ends the main thread is recorded through [failed] (by [ProcessSafety]); the JVM then exits with code 1.
 * * The application closes on its own thread and gets [timeoutMillis]: `KEST_SHUTDOWN_TIMEOUT` in seconds, or `-Dkest.shutdown.timeout`, default 8.
 *   If it does not finish in time the process halts with its exit code, before an orchestrator's kill timeout (Docker's default is 10 seconds).
 */
internal object Shutdown {
    private val log = Logger("KestApplication")
    private val signal = AtomicReference<StopReason.Signal?>(null)
    private val failure = AtomicReference<StopReason.Failure?>(null)
    private val signalsInstalled = AtomicBoolean(false)

    /** Handles `SIGINT` and `SIGTERM`. Platforms without these signals keep the JVM default. */
    @Synchronized
    fun installSignals() {
        if (!signalsInstalled.compareAndSet(false, true)) return
        for (name in listOf("INT", "TERM")) {
            runCatching { sun.misc.Signal.handle(sun.misc.Signal(name)) { sig -> onSignal(sig.name, sig.number) } }
        }
    }

    private fun onSignal(name: String, number: Int) {
        val reason = StopReason.Signal("SIG$name", number)
        if (!signal.compareAndSet(null, reason)) {
            log.warn("${reason.name} again while shutting down: exiting now")
            Runtime.getRuntime().halt(reason.exitCode)
        }
        kotlin.system.exitProcess(reason.exitCode)   // runs the shutdown listener
    }

    /** Records an exception that ended a thread. Only the main thread decides how the process ends; other threads are logged by [ProcessSafety]. */
    fun failed(thread: Thread, cause: Throwable) {
        if (thread.name == "main") failure.compareAndSet(null, StopReason.Failure(thread.name, cause))
    }

    /** Registers the shutdown listener. [application] gives the container to close, or null while the application is still starting. */
    fun listen(application: () -> Container?) {
        Runtime.getRuntime().addShutdownHook(Thread({ stop(application()) }, "kest-shutdown"))
    }

    private fun stop(application: Container?) {
        val started = System.nanoTime()
        val reason: StopReason = signal.get() ?: failure.get() ?: StopReason.Normal
        val limit = timeoutMillis()
        val finished = CountDownLatch(1)
        // The deadline is armed first, on its own platform thread, so it can halt the process whatever the log sink does: a sink that blocks (a
        // full stdout pipe, say) must not hold the shutdown, nor the timeout message that is meant to end it. A virtual thread would not do:
        // a sink that holds a monitor while it waits pins the carrier, and the deadline could never resume on the virtual-thread scheduler.
        platformThread("kest-shutdown-deadline") {
            if (!finished.await(limit, TimeUnit.MILLISECONDS)) {
                notice { log.error("Shutdown did not finish within ${limit / 1000.0} s; exiting now") }
                Runtime.getRuntime().halt(reason.exitCode ?: 1)
            }
        }
        val code = reason.exitCode?.let { " (exit code $it)" } ?: ""
        notice { if (reason is StopReason.Failure) log.error("Shutting down: ${reason.describe()}$code") else log.log("Shutting down: ${reason.describe()}$code") }

        if (application != null) {
            val closing = Thread({
                try { application.close(signal.get()?.name) } catch (e: Throwable) { notice { log.error("Shutdown failed: $e", e) } }
            }, "kest-close")
            closing.start()
            closing.join()   // the deadline above ends it if the close hangs
        }
        finished.countDown()
        notice { log.log("Stopped in ${(System.nanoTime() - started) / 1_000_000} ms") }
    }

    /**
     * Writes a shutdown notice on its own thread, and waits for it only briefly. The notices are best-effort: a log sink that blocks delays
     * the notice, not the shutdown.
     */
    private fun notice(write: () -> Unit) {
        platformThread("kest-shutdown-notice", write).join(NOTICE_WAIT_MILLIS)
    }

    /**
     * A started daemon platform thread. The shutdown path uses these, not [Threads], so that no part of it waits on the virtual-thread scheduler.
     * A daemon: the JVM is already exiting when this runs, and nothing here may keep it alive.
     */
    private fun platformThread(name: String, block: () -> Unit): Thread = Thread({ block() }, name).apply { isDaemon = true; start() }

    private fun timeoutMillis(): Long = timeoutMillis(System.getProperty("kest.shutdown.timeout") ?: System.getenv("KEST_SHUTDOWN_TIMEOUT"))

    /**
     * The deadline in seconds, as milliseconds. Only a finite value of at least 1 ms is used: `join(0)` would wait forever, NaN converts to 0,
     * and a negative value makes `join` throw. Anything else, including a missing value, falls back to 8 seconds.
     */
    internal fun timeoutMillis(raw: String?): Long {
        val seconds = raw?.toDoubleOrNull() ?: return DEFAULT_TIMEOUT_MILLIS
        val millis = seconds * 1000
        return if (millis.isFinite() && millis >= 1.0) millis.toLong() else DEFAULT_TIMEOUT_MILLIS
    }

    private const val DEFAULT_TIMEOUT_MILLIS = 8_000L

    /** How long a shutdown notice is waited for. A log sink that is slower than this is left to finish on its own. */
    private const val NOTICE_WAIT_MILLIS = 100L
}
