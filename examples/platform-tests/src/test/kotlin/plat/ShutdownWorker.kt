@file:JvmName("ShutdownWorker")

package plat

import io.kest.core.Controller
import io.kest.core.Injectable
import io.kest.core.Kest
import io.kest.core.LogLevel
import io.kest.core.LogSink
import io.kest.core.Logging
import io.kest.core.Module
import io.kest.core.OnApplicationShutdown
import io.kest.http.Get
import io.kest.http.http
import io.kest.http.netty.NettyHttpAdapter

/** Says how the application was stopped, so a test can read it from the output. Its close can be made to hang with env `HANG=1`. */
@Injectable
class ShutdownProbe : OnApplicationShutdown {
    override fun onApplicationShutdown(signal: String?) {
        println("PROBE closing (signal: ${signal ?: "none"})")
        if (System.getenv("HANG") == "1") Thread.sleep(60_000)
    }
}

@Controller("/ping")
class PingController {
    @Get fun ping(): String = "pong"
}

@Module(controllers = [PingController::class], providers = [ShutdownProbe::class])
class ShutdownAppModule

/**
 * Writes like a full stdout pipe: once the shutdown has begun, every log line blocks, and it blocks while holding a monitor, as a locked
 * stream does. On a virtual thread that pins the carrier. Env `BLOCK_LOG=1` installs it. The process must still end by its deadline.
 */
class BlockingSink(private val inner: LogSink) : LogSink {
    @Volatile private var shuttingDown = false
    private val lock = Any()
    override fun write(level: LogLevel, context: String, message: String, error: Throwable?) {
        if (message.startsWith("Shutting down")) shuttingDown = true
        if (shuttingDown) synchronized(lock) { Thread.sleep(600_000) }
        inner.write(level, context, message, error)
    }
}

/**
 * Started by [GracefulShutdownTest] as a child process. Argument `fail` makes the main thread throw before the server starts; `fail-running`
 * makes it throw once the server is bound, while its event loops are still running.
 */
fun main(args: Array<String>) {
    // Says whether this JVM has virtual threads (Java 21 and later), so a test can tell that its one-carrier case is real.
    println("VIRTUAL threads: ${io.kest.core.Threads.virtualThreadsAvailable}")
    if (System.getenv("BLOCK_LOG") == "1") Logging.sink = BlockingSink(Logging.sink)
    val app = Kest.run<ShutdownAppModule>(args)
    if ("fail" in args) error("boom")
    app.http(NettyHttpAdapter(port = System.getenv("PORT")?.toInt() ?: 8080))
    if ("fail-running" in args) error("boom after start")
    Thread.currentThread().join()
}
