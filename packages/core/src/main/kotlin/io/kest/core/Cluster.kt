package io.kest.core

import java.lang.management.ManagementFactory
import java.nio.file.Paths
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Several processes of one application on one machine: a supervisor starts [count] copies of the program, restarts any that crash,
 * and stops them all when it is stopped or the supervisor is told to stop.
 *
 * ```
 * fun main(args: Array<String>) = Kest.run<AppModule>(args)     // java -jar app.jar --processes=4
 * ```
 * `Kest.run` turns into the supervisor when [processesFrom] finds more than one process, and each worker runs the application as usual.
 * The HTTP server (Netty) lets the workers share one port, so the operating system spreads connections between them.
 *
 * Every worker is a full instance: each runs its own schedules, queue consumers and event listeners, as with several servers. Use
 * `@Locked` or a repeatable queue job for work that must run once for the whole machine.
 *
 * Workers find out who they are from [workerId] (env `KEST_WORKER_ID`) and [workers] (env `KEST_WORKERS`).
 */
object Cluster {
    /** The index of this process among its siblings (0 to N-1), or null when no supervisor started it. */
    val workerId: Int? = System.getenv("KEST_WORKER_ID")?.toIntOrNull()

    /** How many worker processes the supervisor runs next to this one. */
    val workers: Int = System.getenv("KEST_WORKERS")?.toIntOrNull() ?: 1

    /** True in a process a supervisor started. Such a process runs the application itself and never supervises. */
    val isWorker: Boolean get() = workerId != null

    /** `--processes=N` on the command line, else env `KEST_PROCESSES`, else 1. */
    fun processesFrom(args: Array<String>): Int =
        args.firstOrNull { it.startsWith("--processes=") }?.substringAfter('=')?.toIntOrNull()
            ?: System.getenv("KEST_PROCESSES")?.toIntOrNull()
            ?: 1

    /**
     * Runs as the supervisor for [processes] workers, started with the same command line as this program, and returns the exit code
     * once every worker has stopped. Stops them on SIGTERM or Ctrl-C.
     */
    fun supervise(processes: Int, args: Array<String>): Int {
        val supervisor = start(processes, currentCommand(args))
        Runtime.getRuntime().addShutdownHook(Thread { supervisor.stop() })
        return supervisor.await()
    }

    /**
     * Starts [count] workers, each running [command] with `KEST_WORKER_ID` and `KEST_WORKERS` set, and returns at once.
     * Workers that exit are started again after a wait that doubles on every quick failure (1 s, 2 s, ... up to 30 s).
     * A worker that fails [maxQuickFailures] times in a row, each within a minute of starting, is given up.
     */
    fun start(count: Int, command: List<String>, env: Map<String, String> = emptyMap(), maxQuickFailures: Int = 10): Supervisor {
        require(count >= 1) { "a cluster needs at least one process" }
        require(command.isNotEmpty()) { "no command to run" }
        return Supervisor(count, command, env, maxQuickFailures).also { it.startAll() }
    }

    /** The command that starts this program again: the same JVM, JVM options, class path and main class, with [args] minus `--processes`. */
    fun currentCommand(args: Array<String>): List<String> {
        val java = ProcessHandle.current().info().command().orElse(Paths.get(System.getProperty("java.home"), "bin", "java").toString())
        val jvmOptions = ManagementFactory.getRuntimeMXBean().inputArguments
        val main = System.getProperty("sun.java.command")?.trim()?.split(' ', limit = 2)?.first()
            ?: error("cannot tell which program to run again; start the supervisor with Cluster.start(count, command) instead")
        val target = if (main.endsWith(".jar")) listOf("-jar", main) else listOf("-cp", System.getProperty("java.class.path"), main)
        return listOf(java) + jvmOptions + target + args.filterNot { it.startsWith("--processes") }
    }

    class Supervisor internal constructor(
        private val count: Int, private val command: List<String>, private val env: Map<String, String>, private val maxQuickFailures: Int,
    ) {
        private val log = Logger("Cluster")
        private val stopping = AtomicBoolean(false)
        private val slots = (0 until count).map { Slot(it) }
        private val done = java.util.concurrent.CountDownLatch(count)

        /** The current process of each worker (a worker that was restarted has a new one), in index order. */
        fun processes(): List<Process?> = slots.map { it.process }

        /** The process IDs of the running workers. */
        fun pids(): List<Long> = slots.mapNotNull { it.process?.pid() }

        internal fun startAll() = slots.forEach { it.launch() }

        /** Blocks until every worker has stopped for good, and returns 0 when all were stopped on request, 1 when some gave up. */
        fun await(): Int {
            done.await()
            return if (slots.any { it.gaveUp } && !stopping.get()) 1 else 0
        }

        /** Stops every worker (SIGTERM, then SIGKILL after 30 seconds) and returns when they have all exited. */
        fun stop() {
            if (!stopping.compareAndSet(false, true)) return
            log.log("Stopping ${slots.size} worker(s)")
            slots.forEach { it.process?.destroy() }
            slots.forEach { s ->
                val p = s.process ?: return@forEach
                if (!p.waitFor(30, TimeUnit.SECONDS)) p.destroyForcibly()
            }
            done.await(60, TimeUnit.SECONDS)
        }

        private inner class Slot(val index: Int) {
            @Volatile var process: Process? = null
            @Volatile var gaveUp = false
            private var quickFailures = 0

            fun launch() {
                val builder = ProcessBuilder(command).inheritIO()
                builder.environment().putAll(env)
                builder.environment()["KEST_WORKER_ID"] = index.toString()
                builder.environment()["KEST_WORKERS"] = count.toString()
                val started = System.nanoTime()
                val p = try { builder.start() } catch (e: Exception) {
                    log.error("Worker $index could not start: ${e.message}", e)
                    giveUp(); return
                }
                process = p
                log.log("Worker $index started (pid ${p.pid()})")
                Thread.ofVirtual().name("kest-worker-$index").start {
                    val code = p.waitFor()
                    if (stopping.get()) { done.countDown(); return@start }
                    val lived = (System.nanoTime() - started) / 1_000_000_000
                    quickFailures = if (lived >= 60) 1 else quickFailures + 1
                    if (quickFailures >= maxQuickFailures) {
                        log.error("Worker $index keeps exiting (last exit code $code); giving up on it")
                        giveUp(); return@start
                    }
                    val wait = minOf(30_000L, 1_000L shl (quickFailures - 1).coerceAtMost(5))
                    log.warn("Worker $index exited with code $code after ${lived}s; restarting in $wait ms")
                    Thread.sleep(wait)
                    if (stopping.get()) { done.countDown(); return@start }
                    launch()
                }
            }

            private fun giveUp() { gaveUp = true; done.countDown() }
        }
    }
}
