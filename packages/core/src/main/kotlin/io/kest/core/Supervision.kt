package io.kest.core

import java.util.ArrayDeque
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Supervision in the style of Erlang/OTP: a process is allowed to crash, and a supervisor decides what happens next.
 *
 * * A [Supervisor] owns a list of children (blocking bodies that run on virtual threads) and restarts them when they fail.
 * * [Strategy] decides who else is restarted: only the failed child ([Strategy.ONE_FOR_ONE]), every child ([Strategy.ONE_FOR_ALL]),
 *   or the failed child and the ones started after it ([Strategy.REST_FOR_ONE]).
 * * [Restart] decides whether a child is restarted at all: [Restart.PERMANENT] always, [Restart.TRANSIENT] only after a crash,
 *   [Restart.TEMPORARY] never.
 * * Restart intensity: more than [maxRestarts] restarts within [withinSeconds] means the problem is not transient. The supervisor stops its
 *   children and fails itself, so its own supervisor (a parent, see [ChildSpec.supervisor]) decides what to do next, up to the top.
 * * A child that stops reporting [ProcessContext.heartbeat] for [heartbeatTimeoutMillis] is treated as crashed: a hung loop is restarted
 *   like one that threw.
 * * Restarts wait with exponential backoff, so a child that fails at once does not spin the CPU.
 *
 * ```
 * val queue = Supervisor("queue", Strategy.ONE_FOR_ONE, maxRestarts = 5, withinSeconds = 30)
 *     .add(ChildSpec("emails") { ctx -> while (true) { ctx.heartbeat(); handleNext() } })
 * Threads.start { queue.run() }                     // blocks until stopped or escalated
 * ```
 */
enum class Strategy { ONE_FOR_ONE, ONE_FOR_ALL, REST_FOR_ONE }

enum class Restart { PERMANENT, TRANSIENT, TEMPORARY }

/** Handed to a child's body: it reports that it is alive, and learns when it should return. */
class ProcessContext internal constructor(val name: String) {
    @Volatile internal var lastBeat: Long = System.nanoTime()
    /** True once the supervisor has decided to stop this child. A body should return soon after it sees this. */
    @Volatile var stopping: Boolean = false
        internal set

    /** Call from long loops, so the watchdog knows the child is alive. */
    fun heartbeat() { lastBeat = System.nanoTime() }
}

/** A child to supervise: [body] runs on a virtual thread; returning normally or throwing both count as its exit. */
class ChildSpec(val name: String, val restart: Restart = Restart.PERMANENT, val body: (ProcessContext) -> Unit) {
    companion object {
        /** A whole supervisor as one child: when it escalates, this child crashes and its parent restarts it. */
        @JvmStatic fun supervisor(sub: Supervisor, restart: Restart = Restart.PERMANENT) = ChildSpec(sub.name, restart) { _ -> sub.run() }
    }
}

/** The state of one child, as [Supervisor.children] reports it. */
class ChildStatus(val name: String, val running: Boolean, val restarts: Int, val lastCrash: String?)

/** Thrown into the supervisor's accounting when a child stops heartbeating. */
class StuckProcessException(val child: String, val idleMillis: Long) : RuntimeException("process '$child' has not reported for $idleMillis ms")

/** Thrown from [Supervisor.run] when the restart intensity is exceeded. The cause is the last crash. */
class SupervisorEscalation(val supervisor: String, cause: Throwable) : RuntimeException("supervisor '$supervisor' gave up after too many restarts: ${cause.message}", cause)

class Supervisor(
    val name: String,
    val strategy: Strategy = Strategy.ONE_FOR_ONE,
    val maxRestarts: Int = 5,
    val withinSeconds: Long = 60,
    val heartbeatTimeoutMillis: Long = 0,
    val maxBackoffMillis: Long = 10_000,
    val baseBackoffMillis: Long = 50,
) {
    private val log = Logger("Supervisor[$name]")
    private val specs = ArrayList<ChildSpec>()
    private val running = AtomicBoolean(false)
    @Volatile private var controlQueue: LinkedBlockingQueue<Event>? = null
    @Volatile private var runner: Thread? = null
    @Volatile private var statuses: List<ChildStatus> = emptyList()

    // Everything below is decided by the loop in run(), one event at a time; the children and watchdog only post events.
    private sealed interface Event
    private class Exited(val child: Child, val generation: Int, val exit: Throwable?) : Event
    private class Start(val child: Child, val generation: Int) : Event
    private class Add(val spec: ChildSpec) : Event
    private object Stop : Event

    private inner class Child(val spec: ChildSpec) {
        val ctx = ProcessContext(spec.name)
        @Volatile var thread: Thread? = null
        @Volatile var generation = 0
        @Volatile var alive = false
        var restarts = 0
        var lastCrash: String? = null
    }

    /** Adds a child. Children start in the order they were added, and restart in that order too. */
    fun add(spec: ChildSpec): Supervisor = apply {
        synchronized(specs) { specs += spec }
        controlQueue?.let { if (running.get()) it.put(Add(spec)) }
    }

    /** Starts [run] on its own thread and returns at once. */
    fun start(): Supervisor = apply {
        Threads.start("kest-supervisor-$name") {
            try { run() } catch (e: SupervisorEscalation) { log.error(e.message ?: "escalated") }
        }
    }

    /** Runs the supervisor on the calling thread until [stop] is called (returns normally) or it escalates (throws [SupervisorEscalation]). */
    fun run() {
        check(running.compareAndSet(false, true)) { "supervisor '$name' is already running" }
        val queue = LinkedBlockingQueue<Event>()
        controlQueue = queue
        runner = Thread.currentThread()
        val children = ArrayList<Child>()
        synchronized(specs) { specs.forEach { children += Child(it) } }
        val restartTimes = ArrayDeque<Long>()
        var escalation: Throwable? = null
        val watchdog = if (heartbeatTimeoutMillis > 0) Threads.start("kest-watchdog-$name") {
            val period = maxOf(10L, heartbeatTimeoutMillis / 4)
            try {
                while (running.get()) {
                    Thread.sleep(period)
                    for (c in children.toList()) {
                        if (!c.alive || c.ctx.stopping) continue
                        val idle = (System.nanoTime() - c.ctx.lastBeat) / 1_000_000
                        if (idle > heartbeatTimeoutMillis) queue.put(Exited(c, c.generation, StuckProcessException(c.spec.name, idle)))
                    }
                }
            } catch (e: InterruptedException) { /* the supervisor has stopped */ }
        } else null
        try {
            children.forEach { launch(it, queue) }
            publish(children)
            loop@ while (true) {
                when (val event = try { queue.take() } catch (e: InterruptedException) { Stop }) {
                    Stop -> break@loop
                    is Add -> { val c = Child(event.spec); children += c; launch(c, queue) }
                    is Start -> if (event.generation == event.child.generation) launch(event.child, queue)
                    is Exited -> {
                        val c = event.child
                        if (event.generation != c.generation || c.ctx.stopping) continue@loop   // stale: from before a restart
                        c.alive = false
                        val crash = event.exit
                        if (crash is StuckProcessException) stopChild(c)                          // a hung thread: interrupt it, then treat as a crash
                        if (crash != null) { c.lastCrash = "${crash::class.simpleName}: ${crash.message}"; log.error("Child '${c.spec.name}' crashed: ${crash.message}") }
                        val restart = if (crash == null) c.spec.restart == Restart.PERMANENT else c.spec.restart != Restart.TEMPORARY
                        if (!restart) { publish(children); continue@loop }
                        val now = System.currentTimeMillis()
                        restartTimes.removeIf { now - it > withinSeconds * 1000 }
                        if (restartTimes.size >= maxRestarts) {
                            escalation = crash ?: IllegalStateException("child '${c.spec.name}' exited")
                            log.error("Restart intensity exceeded ($maxRestarts in ${withinSeconds}s); giving up")
                            break@loop
                        }
                        restartTimes.addLast(now)
                        c.restarts++
                        val wait = minOf(maxBackoffMillis, baseBackoffMillis shl minOf(restartTimes.size - 1, 20))
                        when (strategy) {
                            Strategy.ONE_FOR_ONE -> restartLater(c, wait, queue)
                            Strategy.ONE_FOR_ALL -> { children.filter { it !== c }.forEach { stopChild(it) }; children.forEach { restartLater(it, wait, queue) } }
                            Strategy.REST_FOR_ONE -> { val i = children.indexOf(c); children.drop(i + 1).forEach { stopChild(it) }; children.drop(i).forEach { restartLater(it, wait, queue) } }
                        }
                        log.warn("Restarting '${c.spec.name}' in $wait ms (restart ${restartTimes.size} of $maxRestarts in ${withinSeconds}s)")
                    }
                }
                publish(children)
            }
        } finally {
            children.forEach { stopChild(it) }
            children.forEach { c -> c.thread?.join(2_000) }
            watchdog?.interrupt()
            publish(children)
            runner = null
            controlQueue = null
            running.set(false)
        }
        escalation?.let { throw SupervisorEscalation(name, it) }
    }

    /** Stops every child and returns once [run] has returned. Safe to call more than once. */
    fun stop() {
        controlQueue?.put(Stop)
        runner?.let { r -> if (r !== Thread.currentThread()) r.join(5_000) }
    }

    /** Child states, as of the last change. */
    fun children(): List<ChildStatus> = statuses

    private fun publish(children: List<Child>) {
        statuses = children.map { ChildStatus(it.spec.name, it.alive, it.restarts, it.lastCrash) }
    }

    private fun launch(c: Child, queue: LinkedBlockingQueue<Event>) {
        if (c.alive) return
        val gen = ++c.generation
        c.ctx.stopping = false
        c.ctx.heartbeat()
        c.alive = true
        val t = Threads.unstarted("kest-$name-${c.spec.name}") {
            var crash: Throwable? = null
            try { c.spec.body(c.ctx) } catch (e: InterruptedException) { /* stopped */ } catch (e: Throwable) { crash = e }
            queue.put(Exited(c, gen, crash))
        }
        c.thread = t
        t.start()
    }

    private fun stopChild(c: Child) {
        c.ctx.stopping = true
        c.generation++
        c.alive = false
        c.thread?.interrupt()
    }

    private fun restartLater(c: Child, waitMillis: Long, queue: LinkedBlockingQueue<Event>) {
        stopChild(c)
        val gen = c.generation
        Threads.start { Thread.sleep(waitMillis); queue.put(Start(c, gen)) }
    }
}

/** Runs [body] under a supervisor of its own: restarted when it fails, with the same backoff and intensity limits. Replaces a bare `Thread.start` loop. */
fun supervisedThread(name: String, maxRestarts: Int = 20, withinSeconds: Long = 60, heartbeatTimeoutMillis: Long = 0, body: (ProcessContext) -> Unit): Supervisor =
    Supervisor(name, maxRestarts = maxRestarts, withinSeconds = withinSeconds, heartbeatTimeoutMillis = heartbeatTimeoutMillis)
        .add(ChildSpec(name, Restart.PERMANENT, body)).also { it.start() }

/** The mailbox of an [Actor]. It outlives restarts of the actor, so messages sent while it was crashing are not lost. */
class ActorRef<M> internal constructor(val name: String, private val mailbox: ArrayBlockingQueue<M>) {
    /** Queues [message]. False when the mailbox is full (the caller decides whether to drop, wait or fail). */
    fun tell(message: M): Boolean = mailbox.offer(message)

    /** Sends a message that carries a reply future, and waits for the reply. Throws [java.util.concurrent.TimeoutException] when none comes. */
    fun <R> ask(timeoutMillis: Long, message: (java.util.concurrent.CompletableFuture<R>) -> M): R {
        val reply = java.util.concurrent.CompletableFuture<R>()
        if (!tell(message(reply))) throw IllegalStateException("mailbox of '$name' is full")
        return reply.get(timeoutMillis, TimeUnit.MILLISECONDS)
    }

    val pending: Int get() = mailbox.size
}

/**
 * An actor: a state and a function that handles one message at a time, run under [this] supervisor. If [handle] throws, the actor crashes
 * and is restarted with a fresh state from [init] (let it crash); its mailbox and the messages in it are kept.
 * ```
 * val counter = supervisor.actor<Int, String>("counter", init = { 0 }, handle = { n, msg -> if (msg == "boom") error("crash") else n + 1 })
 * counter.tell("hit")
 * ```
 */
fun <S, M> Supervisor.actor(
    name: String,
    mailboxCapacity: Int = 1024,
    restart: Restart = Restart.PERMANENT,
    init: () -> S,
    handle: (S, M) -> S,
): ActorRef<M> {
    val mailbox = ArrayBlockingQueue<M>(mailboxCapacity)
    add(ChildSpec(name, restart) { ctx ->
        var state = init()
        try {
            while (true) {
                ctx.heartbeat()
                val message = mailbox.take()
                state = handle(state, message)
            }
        } catch (e: InterruptedException) { /* stopped by the supervisor */ }
    })
    return ActorRef(name, mailbox)
}

/**
 * Process-wide safety net, installed by `Kest.run`: an exception that escapes a thread is logged and reported instead of disappearing.
 * An out-of-memory error in a worker started by a [Cluster] supervisor ends that process, so the supervisor replaces it with a clean one.
 */
object ProcessSafety {
    private val installed = AtomicBoolean(false)
    fun install() {
        if (!installed.compareAndSet(false, true)) return
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            Logger("Process").error("Uncaught exception in thread '${thread.name}': $e", e)
            Shutdown.failed(thread, e)                    // the shutdown listener logs it as the reason the process stopped
            runCatching { ErrorHooks.report(e, "uncaught", mapOf("thread" to thread.name)) }
            if (e is OutOfMemoryError && Cluster.isWorker) {
                Logger("Process").error("Out of memory in a supervised worker: exiting so the cluster supervisor starts a clean one")
                Runtime.getRuntime().halt(70)
            }
            previous?.uncaughtException(thread, e)
            // An exception that ends the main thread ends the application, after it has been reported. Exiting here runs the shutdown listener, which
            // closes what did start. Without it, a non-daemon thread still running (a server's event loop, say) would keep the JVM alive, and the
            // process would hang with no listener to stop it. Exceptions on other threads stay nonfatal.
            if (thread.name == "main") kotlin.system.exitProcess(1)
        }
    }
}
