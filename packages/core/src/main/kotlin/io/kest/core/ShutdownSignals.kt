package io.kest.core

import java.util.concurrent.atomic.AtomicReference

/**
 * Tells the shutdown hooks which operating-system signal stopped the process (`SIGINT` from Ctrl+C, `SIGTERM` from `kill`).
 *
 * The JVM runs its shutdown hooks for these signals, but does not say which one arrived. This listener records the name, logs it, and then
 * calls `exit`, which runs the hooks. The container receives the name through `OnApplicationShutdown.onApplicationShutdown(signal)`.
 * A second signal while the shutdown is already running stops the process at once.
 *
 * Installed by `Kest.run`. Platforms without these signals keep the JVM default.
 */
internal object ShutdownSignals {
    private val log = Logger("KestApplication")
    private val received = AtomicReference<String?>(null)
    private var installed = false

    /** The signal that started the shutdown, as in `"SIGINT"`, or null when the process is not stopping because of a signal. */
    fun received(): String? = received.get()

    @Synchronized
    fun install() {
        if (installed) return
        installed = true
        for (name in listOf("INT", "TERM")) {
            runCatching { sun.misc.Signal.handle(sun.misc.Signal(name)) { sig -> onSignal("SIG${sig.name}", sig.number) } }
        }
    }

    private fun onSignal(name: String, number: Int) {
        if (!received.compareAndSet(null, name)) Runtime.getRuntime().halt(128 + number)   // a second signal: stop now
        log.log("Received $name")
        kotlin.system.exitProcess(128 + number)                                             // runs the shutdown hooks
    }
}
