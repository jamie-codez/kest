package io.kest.core

import java.lang.reflect.Method
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Threads for blocking work, so Kest runs on Java 11 and every later version.
 *
 * On Java 21 and later a task runs on a **virtual thread**: cheap, one per task, so blocking calls do not hold a platform thread.
 * On Java 11 to 20 the same work runs on a **daemon platform thread** from a pool. The behaviour a program sees is the same, only the cost differs.
 *
 * Kest is compiled against Java 11, which does not have the virtual-thread API, so that API is looked up once by reflection and called through it.
 */
object Threads {
    private val ofVirtual: Method? = findStatic(Thread::class.java, "ofVirtual")
    private val builderClass: Class<*>? = runCatching { Class.forName("java.lang.Thread\$Builder") }.getOrNull()
    private val builderName: Method? = builderClass?.let { runCatching { it.getMethod("name", String::class.java) }.getOrNull() }
    private val builderStart: Method? = builderClass?.let { runCatching { it.getMethod("start", Runnable::class.java) }.getOrNull() }
    private val builderUnstarted: Method? = builderClass?.let { runCatching { it.getMethod("unstarted", Runnable::class.java) }.getOrNull() }
    private val newVirtualExecutor: Method? = findStatic(Executors::class.java, "newVirtualThreadPerTaskExecutor")
    private val executorClose: Method? = runCatching { ExecutorService::class.java.getMethod("close") }.getOrNull()
    private val isVirtualMethod: Method? = runCatching { Thread::class.java.getMethod("isVirtual") }.getOrNull()

    /** True on a JVM with virtual threads (Java 21 and later). */
    @JvmStatic val virtualThreadsAvailable: Boolean = ofVirtual != null && builderStart != null && newVirtualExecutor != null

    private val counter = AtomicInteger()

    /** Starts [block] on a new thread named [name] (when given), and returns it. */
    @JvmStatic @JvmOverloads fun start(name: String? = null, block: Runnable): Thread = unstarted(name, block).also { it.start() }

    /** Creates a thread for [block] without starting it. Start it with `start()`. */
    @JvmStatic @JvmOverloads fun unstarted(name: String? = null, block: Runnable): Thread {
        if (virtualThreadsAvailable) {
            val builder = builderFor(name)
            return builderUnstarted!!.invoke(builder, block) as Thread
        }
        return Thread(block, name ?: "kest-${counter.incrementAndGet()}").apply { isDaemon = true }
    }

    /** One thread per submitted task: virtual threads on Java 21+, otherwise a cached pool of daemon platform threads. */
    @JvmStatic fun executor(): ExecutorService {
        if (virtualThreadsAvailable) return newVirtualExecutor!!.invoke(null) as ExecutorService
        return Executors.newCachedThreadPool { r -> Thread(r, "kest-${counter.incrementAndGet()}").apply { isDaemon = true } }
    }

    /**
     * Shuts [executor] down and waits for its running tasks, as `ExecutorService.close()` does on Java 19 and later.
     * On older Java it calls `shutdown()` and waits the same way.
     */
    @JvmStatic fun close(executor: ExecutorService) {
        val close = executorClose
        if (close != null) { close.invoke(executor); return }
        executor.shutdown()
        while (!executor.awaitTermination(1, TimeUnit.MINUTES)) { /* wait for the tasks, as close() does */ }
    }

    /** True when [thread] is a virtual thread. Always false before Java 21. */
    @JvmStatic fun isVirtual(thread: Thread): Boolean = isVirtualMethod?.invoke(thread) as? Boolean ?: false

    private fun builderFor(name: String?): Any {
        val builder = ofVirtual!!.invoke(null)
        return if (name == null) builder else builderName!!.invoke(builder, name)
    }

    private fun findStatic(type: Class<*>, method: String): Method? =
        runCatching { type.getMethod(method) }.getOrNull()?.takeIf { java.lang.reflect.Modifier.isStatic(it.modifiers) }
}
